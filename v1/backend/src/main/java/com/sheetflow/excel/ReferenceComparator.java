package com.sheetflow.excel;

import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.*;
import java.util.zip.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellReference;


/** Raw values and workbook/sheet names stay inside the comparison. Sheets use one-based layout indices. */
public final class ReferenceComparator {
    // Both components stay inside the local comparison, including in logs and JSON.
    public record WorkbookSnapshot(@com.fasterxml.jackson.annotation.JsonIgnore byte[] bytes,
                                   @com.fasterxml.jackson.annotation.JsonIgnore String filename){
        public WorkbookSnapshot(byte[] bytes){this(bytes,null);}
        @Override public String toString(){return "WorkbookSnapshot";}
    }
    public record ReferenceProfile(int matchingFiles,int extraWorkbookCount,List<Object> sheets){}
    public record ComparisonReport(int expectedFileCount,int actualFileCount,int matchedFileCount,List<Object> sheets,boolean overallMatch,
            List<Map<String,Object>> actionableIssues,List<String> advisoryNotes,boolean readyToPropose,
            Map<String,Integer> fileNames,int uncertainPairs){}
    private static final int MB=1024*1024;
    public static List<WorkbookSnapshot> read(String filename,byte[] bytes)throws IOException{
        String name=Objects.toString(filename,"").toLowerCase(Locale.ROOT);
        if(name.endsWith(".xlsx")&&bytes.length>0&&bytes.length<=20*MB)return List.of(new WorkbookSnapshot(bytes));
        if(!name.endsWith(".zip")||bytes.length>50*MB)throw new IOException();
        var books=new ArrayList<WorkbookSnapshot>();
        try(var zip=new ZipInputStream(new ByteArrayInputStream(bytes))){
            int total=0;
            for(ZipEntry e;(e=zip.getNextEntry())!=null;){
                String path=e.getName().replace('\\','/');
                var parts=Arrays.asList(path.split("/"));
                if(path.startsWith("/")||path.matches("^[a-zA-Z]:.*")||parts.contains(".."))throw new IOException();
                boolean include=!e.isDirectory()&&path.toLowerCase(Locale.ROOT).endsWith(".xlsx")&&
                        parts.stream().noneMatch(p->p.startsWith(".")||p.equals("__MACOSX"));
                var out=new ByteArrayOutputStream();
                byte[] buf=new byte[8192];
                int size=0;
                for(int n;(n=zip.read(buf))!=-1;){
                    if((size+=n)>20*MB||(total+=n)>150*MB)throw new IOException();
                    if(include)out.write(buf,0,n);
                }
                if(include){
                    if(books.size()>=200||size==0)throw new IOException();
                    books.add(new WorkbookSnapshot(out.toByteArray(),Normalizer.normalize(parts.get(parts.size()-1),Normalizer.Form.NFC)));
                }
            }
        }
        if(books.isEmpty())throw new IOException();
        return books;
    }
    private record Value(String kind,Double number,String text){
        Value(String kind,Double number){this(kind,number,null);}
    }
    private static String date(String raw){
        String[] parts=raw.split("[-/ T]");
        return "%s-%02d-%02d".formatted(parts[0],Integer.parseInt(parts[1]),Integer.parseInt(parts[2]));
    }
    private record Band(int start,int total){}
    private static class Grid {
        TreeMap<Integer,Map<String,Value>> rows=new TreeMap<>();
        Set<Integer> totals=new TreeSet<>(),subtotals=new TreeSet<>();
        Map<Integer,Set<Integer>> headers=new HashMap<>();
        List<String> formulas=new ArrayList<>(),merges=new ArrayList<>();
        Map<Integer,Map<String,String>> directions=new HashMap<>();
        Map<String,String> labels=new TreeMap<>();
        List<Band> bands(){
            var bands=new ArrayList<Band>();
            for(var entry:rows.entrySet()){
                int r=entry.getKey();
                var cols=headers.getOrDefault(r,Set.of());
                if(cols.size()<2||totals.contains(r)||subtotals.contains(r)||rows.containsKey(r+1))continue;
                if(cols.stream().noneMatch(c->cols.contains(c+1))&&!totals.contains(r+2))continue;
                int next=Objects.requireNonNullElse(rows.higherKey(r),r+2);
                if(totals.contains(next)||rows.higherKey(r)==null||cols.size()>=3)bands.add(new Band(r+1,next));
            }
            return bands;
        }
    }
    public static BigDecimal numericCell(byte[] bytes,int sheet,String address)throws IOException{
        var ref=new CellReference(address);
        try(var book=ExcelWorkbook.openData(bytes)){
            if(sheet<1||sheet>book.getNumberOfSheets())return null;
            var row=book.getSheetAt(sheet-1).getRow(ref.getRow());
            var cell=row==null?null:row.getCell(ref.getCol());
            if(cell==null||DateUtil.isCellDateFormatted(cell))return null;
            if(cell.getCellType()==CellType.NUMERIC)return BigDecimal.valueOf(cell.getNumericCellValue());
            if(cell.getCellType()!=CellType.FORMULA||!FlowLayout.allowed(cell.getCellFormula()))return null;
            var value=book.getCreationHelper().createFormulaEvaluator().evaluate(cell);
            return value!=null&&value.getCellType()==CellType.NUMERIC?BigDecimal.valueOf(value.getNumberValue()):null;
        }
    }

    private static Map<String,Grid> grid(byte[] bytes)throws IOException{
        var result=new LinkedHashMap<String,Grid>();
        if(bytes==null)return result;
        try(var book=ExcelWorkbook.openData(bytes)){
            var evaluator=book.getCreationHelper().createFormulaEvaluator();
            for(Sheet sheet:book){
                var g=new Grid();
                result.put(sheet.getSheetName(),g);
                for(var range:sheet.getMergedRegions())g.merges.add(range.formatAsString());
                for(Row row:sheet){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    int r=row.getRowNum()+1;
                    for(Cell c:row){
                        String col=CellReference.convertNumToColString(c.getColumnIndex());
                        var type=c.getCellType();
                        boolean formula=type==CellType.FORMULA;
                        CellValue evaluated=null;
                        if(formula){
                            g.formulas.add(col+r);
                            if(FlowLayout.allowed(c.getCellFormula()))try{evaluated=evaluator.evaluate(c);}catch(RuntimeException ignored){}
                            type=evaluated!=null?evaluated.getCellType():c.getCachedFormulaResultType();
                        }
                        if(type==CellType.BLANK||type==CellType.ERROR||type==CellType._NONE)continue;
                        String text=null;
                        if(type==CellType.STRING){
                            String s=(evaluated!=null?evaluated.getStringValue():c.getStringCellValue());
                            s=s==null?"":s.strip();
                            if(s.isEmpty())continue;
                            // CSV decimal amounts may have been written as text. Preserve identifiers with leading zeros.
                            if(s.matches("[-+]?(0|[1-9][0-9]{0,14})[.][0-9]{1,10}")){
                                g.rows.computeIfAbsent(r,k->new TreeMap<>()).put(col,new Value("number",Double.parseDouble(s)));
                                continue;
                            }
                            if(s.matches("[0-9]{4}[-/][0-9]{1,2}[-/][0-9]{1,2}(?:[ T][0-9]{2}:[0-9]{2}(?::[0-9]{2})?)?")){
                                g.rows.computeIfAbsent(r,k->new TreeMap<>()).put(col,new Value("date",null,date(s)));
                                continue;
                            }
                            text=s;
                            if(s.length()<=40&&!s.contains("：")&&!s.contains(":")&&!formula)
                                g.headers.computeIfAbsent(r,k->new HashSet<>()).add(c.getColumnIndex());
                            if(s.matches("(借方|贷方)(发生额|金额)?([（(][^）)]*[）)])?"))
                                g.directions.computeIfAbsent(r,k->new HashMap<>()).put(s.substring(0,2),col);
                            if(s.contains("小计"))g.subtotals.add(r);
                            else if(s.contains("合计")||s.contains("总计"))g.totals.add(r);
                            if(s.matches("合计|总计|小计|日期|编号|客户名称|合同号|金额|余额|数量|单价|备注|序号"))g.labels.put(col+r,s);
                        }
                        if(type==CellType.BOOLEAN)text=Boolean.toString(evaluated!=null?evaluated.getBooleanValue():c.getBooleanCellValue());
                        boolean num=type==CellType.NUMERIC,date=num&&DateUtil.isCellDateFormatted(c);
                        Double val=num&&!date?(evaluated!=null?evaluated.getNumberValue():c.getNumericCellValue()):null;
                        if(date)text=c.getLocalDateTimeCellValue().toLocalDate().toString();
                        g.rows.computeIfAbsent(r,k->new TreeMap<>()).put(col,new Value(date?"date":num?"number":"text",val,text));
                    }
                }
            }
        }catch(RuntimeException e){throw new IOException("INVALID_WORKBOOK");}
        return result;
    }
    public static List<Object> layout(FlowLayout layout)throws IOException{
        var sheets=new ArrayList<Object>();
        for(var g:grid(layout==null?null:layout.clean()).values()){
            // Bands are row ranges, not cell mappings. Guessing a value target immediately
            // right of 合计 incorrectly suggests the debit column on a ledger.
            sheets.add(Map.of("sheet",sheets.size()+1,"detailBands",g.bands(),
                    "formulas",g.formulas,"merges",g.merges,"labels",g.labels));
        }
        return sheets;
    }
    private static class Detail {
        int rows,subtotals;
        Set<String> columns=new TreeSet<>();
        Map<String,Double> sums=new TreeMap<>(),total=new TreeMap<>();
        // Include row positions so blanks, duplicates and reordered rows are distinguishable
        // even when both columns add up to the same total. Never expose these digests.
        Map<String,String> sequences=new TreeMap<>();
        private static MessageDigest digest(){
            try{return MessageDigest.getInstance("SHA-256");}
            catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
        }
        void append(Map<String,MessageDigest> digests,String col,Value v){
            columns.add(col);
            if(v.number!=null)sums.merge(col,v.number,Double::sum);
            String value=v.number!=null?BigDecimal.valueOf(v.number).stripTrailingZeros().toPlainString():v.text;
            String item=rows+"|"+v.kind+"|"+value.length()+"|"+value;
            digests.computeIfAbsent(col,k->digest()).update(item.getBytes(StandardCharsets.UTF_8));
        }
        Value aggregate(String col){
            if(!columns.contains(col))return null;
            return sums.containsKey(col)?new Value("number",sums.get(col)):new Value("text",null);
        }
    }
    private static class Page {
        Map<String,Value> cells=new TreeMap<>();
        Map<Integer,Detail> details=new TreeMap<>();
        Page(Grid g,Grid blank){
            int offset=0;
            var consumed=new HashSet<Integer>();
            var offsets=new TreeMap<Integer,Integer>();
            offsets.put(0,0);
            for(var band:blank.bands()){
                int start=band.start+offset;
                int end=g.totals.stream().filter(r->r>=start).findFirst().orElse(g.rows.isEmpty()?start:Math.max(start,g.rows.lastKey()+1));
                var d=new Detail();
                var digests=new HashMap<String,MessageDigest>();
                details.put(band.start,d);
                for(var entry:g.rows.subMap(start,end).entrySet()){
                    consumed.add(entry.getKey());
                    if(g.subtotals.contains(entry.getKey()))d.subtotals++;
                    else{
                        d.rows++;
                        entry.getValue().forEach((col,v)->d.append(digests,col,v));
                    }
                }
                digests.forEach((col,digest)->d.sequences.put(col,Base64.getEncoder().encodeToString(digest.digest())));
                if(g.totals.contains(end)){
                    consumed.add(end);
                    g.rows.get(end).forEach((col,v)->{
                        if(v.number!=null){d.total.put(col,v.number);cells.put(col+band.total,v);}
                    });
                    offset=end-band.total;
                    offsets.put(end,offset);
                }
            }
            g.rows.forEach((r,row)->{
                if(!consumed.contains(r))row.forEach((col,v)->{
                    int original=r-offsets.floorEntry(r).getValue();
                    if(!blank.rows.getOrDefault(original,Map.of()).containsKey(col))cells.put(col+original,v);
                });
            });
        }
    }
    private record Book(Map<String,Page> pages,List<Object> fingerprint,Map<Long,Integer> nonZeroNumbers,String filename){
        // Two exports with identical cells are distinct files, even without names.
        @Override public boolean equals(Object other){return this==other;}
        @Override public int hashCode(){return System.identityHashCode(this);}
    }
    private static final class Best {
        int score;
        Book book;
        boolean tied;
        void consider(Book candidate,int n){
            if(n>score){score=n;book=candidate;tied=false;}
            else if(n==score&&!candidate.fingerprint.equals(book.fingerprint))tied=true;
        }
    }
    private static List<Book> books(List<WorkbookSnapshot> files,Map<String,Grid> blank,boolean filter)throws IOException{
        var result=new ArrayList<Book>();
        for(var file:files){
            var grids=grid(file.bytes);
            if(filter&&!blank.isEmpty()&&Collections.disjoint(grids.keySet(),blank.keySet()))continue;
            var pages=new LinkedHashMap<String,Page>();
            var fingerprint=new ArrayList<Object>();
            var numbers=new HashMap<Long,Integer>();
            for(var key:blank.isEmpty()?grids.keySet():blank.keySet()){
                if(!grids.containsKey(key))continue;
                var page=new Page(grids.get(key),blank.getOrDefault(key,new Grid()));
                pages.put(key,page);
                fingerprint.add(key);
                fingerprint.add(page.cells);
                page.cells.values().stream().map(Value::number).filter(Objects::nonNull).sorted().forEach(n->{
                    fingerprint.add(n);
                    long cents=Math.round(n*100);
                    if(cents!=0)numbers.merge(cents,1,Integer::sum);
                });
                page.details.values().forEach(d->{
                    fingerprint.add(d.rows);
                    fingerprint.add(d.subtotals);
                    fingerprint.add(d.sequences);
                    d.sums.values().forEach(n->{
                        fingerprint.add(n);
                        long cents=Math.round(n*100);
                        if(cents!=0)numbers.merge(cents,1,Integer::sum);
                    });
                });
            }
            result.add(new Book(pages,fingerprint,numbers,file.filename));
        }
        return result;
    }
    private static int similarity(Book ref,Book actual){
        int score=0;
        for(var e:ref.nonZeroNumbers.entrySet()){
            int a=actual.nonZeroNumbers.getOrDefault(e.getKey(),0);
            if(a>0)score+=10*Math.min(e.getValue(),a);
        }
        for(var e:ref.pages.entrySet()){
            var a=actual.pages.get(e.getKey());
            if(a==null)continue;
            for(var cell:e.getValue().cells.entrySet()){
                var av=a.cells.get(cell.getKey());
                if(av!=null&&av.text!=null&&av.equals(cell.getValue()))score+=8;
                if(av!=null&&av.number!=null&&cell.getValue().number!=null&&equal(av.number,cell.getValue().number)&&Math.abs(cell.getValue().number)>0.01)score+=5;
            }
            for(var d:e.getValue().details.entrySet()){
                var ad=a.details.get(d.getKey());
                if(ad!=null&&ad.rows==d.getValue().rows)score+=2;
                if(ad!=null)for(var col:d.getValue().sequences.entrySet())
                    if(col.getValue().equals(ad.sequences.get(col.getKey())))score+=4;
            }
        }
        return score;
    }
    private static Set<String> keys(List<Book> books){
        var keys=new LinkedHashSet<String>();
        books.forEach(b->keys.addAll(b.pages.keySet()));
        return keys;
    }
    public static ReferenceProfile inspectReference(String filename,byte[] bytes,FlowLayout layout)throws IOException{
        var files=read(filename,bytes);
        var blank=grid(layout==null?null:layout.clean());
        var refs=books(files,blank,true);
        var sheets=new ArrayList<Object>();
        for(String key:keys(refs)){
            var pages=refs.stream().map(b->b.pages.get(key)).filter(Objects::nonNull).toList();
            var counts=new TreeMap<String,Integer>();
            var kinds=new HashMap<String,String>();
            pages.forEach(p->p.cells.forEach((cell,v)->{counts.merge(cell,1,Integer::sum);kinds.put(cell,v.kind);}));
            var filled=new ArrayList<Object>();
            var bands=blank.getOrDefault(key,new Grid()).bands();
            counts.forEach((cell,n)->{
                if(n*5>=refs.size()&&(bands.isEmpty()||new CellReference(cell).getRow()+1<bands.get(0).start))
                    filled.add(Map.of("cell",cell,"filledFiles",n,"totalFiles",refs.size(),"valueKind",kinds.get(cell)));
            });
            var details=new ArrayList<Object>();
            for(var band:bands){
                var rows=new ArrayList<Integer>();
                var columns=new TreeSet<String>();
                var totals=new TreeSet<String>();
                int subtotal=0;
                for(var p:pages){
                    var d=p.details.get(band.start);
                    rows.add(d.rows);columns.addAll(d.columns);totals.addAll(d.total.keySet());
                    if(d.subtotals>0)subtotal++;
                }
                Collections.sort(rows);
                int mid=rows.size()/2;
                details.add(Map.of("startRow",band.start,"totalRow",band.total,"minRows",rows.get(0),"maxRows",rows.get(rows.size()-1),
                        "medianRows",(rows.get(mid)+rows.get((rows.size()-1)/2))/2.0,"zeroRowFiles",Collections.frequency(rows,0),
                        "columns",columns,"totalColumns",totals,"subtotalFiles",subtotal,"subtotalRate",100.0*subtotal/pages.size()));
            }
            sheets.add(Map.of("sheet",blank.isEmpty()?sheets.size()+1:new ArrayList<>(blank.keySet()).indexOf(key)+1,"filledCells",filled,"details",details));
        }
        return new ReferenceProfile(refs.size(),files.size()-refs.size(),sheets);
    }
    private record Shift(String rowKind,String actualCol,String expectedCol){}
    private static boolean equal(double a,double b){return Math.abs(a-b)<=0.010000001;}
    private static void shifts(Set<Shift> found,String kind,Map<String,Double> actual,Map<String,Double> expected){
        actual.forEach((a,x)->expected.forEach((e,y)->{
            if(!a.equals(e)&&equal(x,y)&&!equal(expected.getOrDefault(a,Double.NaN),x)&&!equal(actual.getOrDefault(e,Double.NaN),y))
                found.add(new Shift(kind,a,e));
        }));
    }
    private static class Diff {
        int missing,extra,exact,diff;
        double max;
        String expectedKind,actualKind;
        void add(Value a,Value e){
            if(a==null){missing++;expectedKind=e.kind;}
            else if(e==null){extra++;actualKind=a.kind;}
            else if(!a.kind.equals(e.kind))diff++;
            else if(e.number==null){
                if(Objects.equals(a.text,e.text))exact++;
                else diff++;
            }
            else if(e.number!=null){
                if(equal(a.number,e.number))exact++;
                else{
                    diff++;
                    max=Math.max(max,e.number==0?100:Math.min(1000000,Math.abs((a.number-e.number)/e.number)*100));
                }
            }
        }
    }
    private static boolean reversal(Detail a,Detail e,Map<String,String> directions){
        if(directions.size()!=2||a.rows!=e.rows||!a.total.keySet().equals(e.total.keySet()))return false;
        for(String col:e.total.keySet())if(!equal(a.total.get(col),e.total.get(col)))return false;
        String debit=directions.get("借方"),credit=directions.get("贷方");
        double d=a.sums.getOrDefault(debit,0d)-e.sums.getOrDefault(debit,0d);
        double c=a.sums.getOrDefault(credit,0d)-e.sums.getOrDefault(credit,0d);
        if(equal(d,0)||!equal(d,c))return false;
        var cols=new HashSet<>(a.sums.keySet());
        cols.addAll(e.sums.keySet());
        cols.removeAll(directions.values());
        return cols.stream().allMatch(k->equal(a.sums.getOrDefault(k,Double.NaN),e.sums.getOrDefault(k,Double.NaN)));
    }
    public static ComparisonReport compare(List<WorkbookSnapshot> actual,String filename,byte[] bytes,FlowLayout layout)throws IOException{
        var blank=grid(layout==null?null:layout.clean());
        var refs=books(read(filename,bytes),blank,true);
        var remaining=books(actual,blank,false);
        var pairs=new LinkedHashMap<Book,Book>();
        Map<String,Integer> fileNames=Map.of();
        if(!refs.isEmpty()&&!remaining.isEmpty()&&refs.stream().allMatch(b->b.filename!=null)
                &&remaining.stream().allMatch(b->b.filename!=null)){
            // ZIP order and parent directories carry no semantics. Match only unique base names.
            var refCounts=new HashMap<String,Integer>();
            var actualCounts=new HashMap<String,Integer>();
            refs.forEach(b->refCounts.merge(b.filename,1,Integer::sum));
            remaining.forEach(b->actualCounts.merge(b.filename,1,Integer::sum));
            for(var ref:refs)if(refCounts.get(ref.filename)==1&&actualCounts.getOrDefault(ref.filename,0)==1){
                var match=remaining.stream().filter(b->ref.filename.equals(b.filename)).findFirst().orElseThrow();
                pairs.put(ref,match);
                remaining.remove(match);
            }
            fileNames=Map.of("checked",refs.size(),"matched",pairs.size(),"extra",remaining.size());
        }
        for(var ref:refs){
            if(pairs.containsKey(ref))continue;
            var match=remaining.stream().filter(a->a.fingerprint.equals(ref.fingerprint)).findFirst();
            if(match.isPresent())pairs.put(ref,remaining.remove(remaining.indexOf(match.get())));
        }
        var unmatchedRefs=refs.stream().filter(r->!pairs.containsKey(r)).toList();
        record Candidate(Book ref,Book actual,int score){}
        var scored=new ArrayList<Candidate>();
        for(var ref:unmatchedRefs)for(var act:remaining){
            int s=similarity(ref,act);
            if(s>0)scored.add(new Candidate(ref,act,s));
        }
        // Require a mutual best match. A tied score between different contents is not
        // resolved by ZIP order. Identical contents are interchangeable for comparison.
        var available=new HashSet<>(remaining);
        while(!scored.isEmpty()&&!available.isEmpty()){
            var choices=new HashMap<Book,Best>();
            for(var c:scored)if(!pairs.containsKey(c.ref)&&available.contains(c.actual)){
                choices.computeIfAbsent(c.ref,k->new Best()).consider(c.actual,c.score);
                choices.computeIfAbsent(c.actual,k->new Best()).consider(c.ref,c.score);
            }
            int count=pairs.size();
            for(var ref:unmatchedRefs){
                var selection=choices.get(ref);
                if(selection==null||selection.tied)continue;
                var reverse=choices.get(selection.book);
                if(reverse.tied||reverse.book!=ref)continue;
                pairs.put(ref,selection.book);
                available.remove(selection.book);
            }
            if(pairs.size()==count)break;
        }
        remaining.retainAll(available);
        // Comparing a lone residual pair is deterministic. Multiple unmatched books cannot be
        // paired by archive order without inventing cell-level differences.
        int unknown=Math.min(refs.size()-pairs.size(),remaining.size());
        if(unknown==1&&refs.size()==actual.size()){
            var ref=unmatchedRefs.stream().filter(r->!pairs.containsKey(r)).findFirst().orElseThrow();
            pairs.put(ref,remaining.remove(0));
            unknown=0;
        }
        var issues=new ArrayList<Map<String,Object>>();
        var notes=new LinkedHashSet<String>();
        if(refs.size()!=actual.size())issues.add(Map.of("code","FILE_COUNT_MISMATCH","expected",refs.size(),"actual",actual.size()));
        if(refs.isEmpty())issues.add(Map.of("code","NO_REFERENCE_LAYOUT_MATCH"));
        if(unknown>0)notes.add("有 "+unknown+" 份成品无法逐一对应，已跳过这些文件的单元格比对。");
        boolean ok=!refs.isEmpty()&&refs.size()==actual.size()&&unknown==0
                &&fileNames.getOrDefault("checked",0).equals(fileNames.getOrDefault("matched",0));
        var sheets=new ArrayList<Object>();
        for(String key:keys(refs)){
            int sheet=blank.isEmpty()?sheets.size()+1:new ArrayList<>(blank.keySet()).indexOf(key)+1;
            var template=blank.getOrDefault(key,new Grid());
            var bands=template.bands();
            var numeric=new TreeMap<String,Diff>();
            var emptyNumeric=new TreeMap<String,Diff>();
            var cells=new TreeMap<String,Diff>();
            var shifted=new LinkedHashMap<Shift,Integer>();
            var sequences=new TreeMap<String,Integer>();
            int missingSheets=0,subtotalDiffs=0;
            int exact=0,more=0,fewer=0,zero=0,nonzero=0,nonEmptyRef=0;
            for(var pair:pairs.entrySet()){
                var e=pair.getKey().pages.get(key);
                var a=pair.getValue().pages.get(key);
                if(e==null)continue;
                if(a==null){missingSheets++;ok=false;a=new Page(new Grid(),blank.getOrDefault(key,new Grid()));}
                var union=new TreeSet<>(e.cells.keySet());
                union.addAll(a.cells.keySet());
                for(String cell:union){
                    var expected=e.cells.get(cell);
                    cells.computeIfAbsent(cell,k->new Diff()).add(a.cells.get(cell),expected);
                    if(expected==null||expected.number==null)continue;
                    int row=new CellReference(cell).getRow()+1;
                    boolean emptyTotal=false;
                    for(var band:bands)if(row==band.total&&a.details.get(band.start).rows==0&&e.details.get(band.start).rows>0)emptyTotal=true;
                    (emptyTotal?emptyNumeric:numeric).computeIfAbsent(cell,k->new Diff()).add(a.cells.get(cell),expected);
                }
                var found=new HashSet<Shift>();
                boolean up=false,down=false,empty=false,unexpected=false,refHasRows=false;
                for(var entry:e.details.entrySet()){
                    var x=a.details.get(entry.getKey());
                    var y=entry.getValue();
                    if(y.rows>0)refHasRows=true;
                    up|=x.rows>y.rows;down|=x.rows<y.rows;
                    empty|=x.rows==0&&y.rows>0;unexpected|=x.rows>0&&y.rows==0;
                    shifts(found,"total",x.total,y.total);
                    var directions=template.directions.getOrDefault(entry.getKey()-1,Map.of());
                    boolean reversal=reversal(x,y,directions);
                    if(reversal)notes.add("第"+sheet+"张表部分红冲记录借贷方向不同，对应净额及合计一致。");
                    else shifts(found,"detail",x.sums,y.sums);
                    if(x.subtotals!=y.subtotals){subtotalDiffs++;ok=false;}
                    // Summarize detail columns at their original anchor, independent of expansion.
                    var columns=new TreeSet<>(x.columns);
                    columns.addAll(y.columns);
                    for(String col:columns){
                        if(x.rows==y.rows&&x.columns.contains(col)&&y.columns.contains(col)
                                &&!Objects.equals(x.sequences.get(col),y.sequences.get(col))
                                &&!(reversal&&directions.containsValue(col)))sequences.merge(col+entry.getKey(),1,Integer::sum);
                        if(y.sums.containsKey(col)&&!(reversal&&directions.containsValue(col)))
                            (x.rows==0?emptyNumeric:numeric).computeIfAbsent(col+entry.getKey(),k->new Diff()).add(x.aggregate(col),y.aggregate(col));
                        cells.computeIfAbsent(col+entry.getKey(),k->new Diff()).add(x.aggregate(col),y.aggregate(col));
                    }
                }
                if(refHasRows)nonEmptyRef++;
                if(!up&&!down)exact++;
                if(up)more++;
                if(down)fewer++;
                if(empty)zero++;
                if(unexpected)nonzero++;
                found.forEach(s->shifted.merge(s,1,Integer::sum));
            }
            var missing=new ArrayList<Map<String,Object>>();
            var extra=new ArrayList<Map<String,Object>>();
            var mismatches=new ArrayList<Map<String,Object>>();
            var shifts=new ArrayList<Map<String,Object>>();
            if(missingSheets>0)issues.add(Map.of("code","MISSING_SHEET","sheet",sheet,"affectedFiles",missingSheets));
            cells.forEach((cell,d)->{
                if(d.missing>0)missing.add(Map.of("cell",cell,"missingFiles",d.missing,"expectedKind",d.expectedKind));
                if(d.extra>0)extra.add(Map.of("cell",cell,"extraFiles",d.extra,"actualKind",d.actualKind));
                if(d.diff>0)mismatches.add(Map.of("cell",cell,"exactMatchFiles",d.exact,"diffFiles",d.diff,"maxRelDiffPct",Math.round(d.max*100)/100.0));
            });
            missing.sort(Comparator.comparingInt((Map<String,Object> m)->(Integer)m.get("missingFiles")).reversed());
            extra.sort(Comparator.comparingInt((Map<String,Object> m)->(Integer)m.get("extraFiles")).reversed());
            mismatches.sort(Comparator.comparingInt((Map<String,Object> m)->(Integer)m.get("diffFiles")).reversed());
            shifted.forEach((s,n)->{
                if(n*2>=pairs.size())shifts.add(Map.of("code","COLUMN_SHIFT","rowKind",s.rowKind,"actualCol",s.actualCol,"expectedCol",s.expectedCol,"affectedFiles",n));
            });
            var covered=new HashSet<String>();
            for(var shift:shifts){
                var issue=new LinkedHashMap<>(shift);
                issue.put("sheet",sheet);
                issues.add(issue);
                for(var band:bands)covered.add(shift.get("expectedCol").toString()+("total".equals(shift.get("rowKind"))?band.total:band.start));
            }
            if(zero>0&&nonEmptyRef>0&&zero*2<=nonEmptyRef&&exact>0&&zero==fewer&&more==0)
                notes.add("第"+sheet+"张表有"+zero+"份在参考成品中有明细、本次为空，请核对筛选或关联范围。");
            else{
                if(zero>0&&nonEmptyRef>0&&zero*2>nonEmptyRef)
                    issues.add(Map.of("code","DETAIL_MOSTLY_EMPTY","sheet",sheet,"emptyFiles",zero,"expectedNonEmptyFiles",nonEmptyRef));
                emptyNumeric.forEach((cell,d)->{
                    var target=numeric.computeIfAbsent(cell,k->new Diff());
                    target.missing+=d.missing;
                    target.diff+=d.diff;
                });
            }
            numeric.forEach((cell,d)->{
                if(d.missing>0&&!covered.contains(cell))issues.add(Map.of("code","MISSING_NUMERIC_CELL","sheet",sheet,"cell",cell,"affectedFiles",d.missing));
                if(d.diff>0)issues.add(Map.of("code","NUMERIC_MISMATCH","sheet",sheet,"cell",cell,"affectedFiles",d.diff));
            });
            var textCells=missing.stream().filter(m->"text".equals(m.get("expectedKind"))).map(m->m.get("cell").toString())
                    .filter(c->bands.isEmpty()||new CellReference(c).getRow()+1<bands.get(0).start).limit(8).toList();
            if(!textCells.isEmpty())notes.add("第"+sheet+"张表顶部文本格"+String.join("、",textCells)+"缺失，请核对这些位置是否需要流水号或手工标注。");
            ok&=missing.isEmpty()&&extra.isEmpty()&&mismatches.isEmpty()&&shifts.isEmpty()&&sequences.isEmpty()&&more+fewer==0;
            sheets.add(Map.of("sheet",sheet,
                    "missingSheetFiles",missingSheets,"subtotalDiffFiles",subtotalDiffs,
                    "detailValueDiffs",sequences.entrySet().stream().limit(12)
                        .map(e->Map.of("cell",e.getKey(),"diffFiles",e.getValue())).toList(),
                    "missingCells",missing.size()>20?missing.subList(0,20):missing,
                    "extraCells",extra.size()>20?extra.subList(0,20):extra,
                    "valueMismatches",mismatches.size()>20?mismatches.subList(0,20):mismatches,
                    "columnShifts",shifts,
                    "detailRowDiffs",Map.of("exactMatchFiles",exact,"moreRowsFiles",more,"fewerRowsFiles",fewer,
                    "zeroActualNonZeroRefFiles",zero,"nonZeroActualZeroRefFiles",nonzero)));
        }
        return new ComparisonReport(refs.size(),actual.size(),pairs.size(),sheets,ok,List.copyOf(issues),List.copyOf(notes),
                issues.isEmpty()&&unknown==0,fileNames,unknown);
    }
}
