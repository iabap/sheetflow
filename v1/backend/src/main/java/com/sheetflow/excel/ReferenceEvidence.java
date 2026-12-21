package com.sheetflow.excel;

import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.ReferenceComparator.WorkbookSnapshot;
import java.io.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellAddress;
import org.apache.poi.ss.util.NumberToTextConverter;

/**
 * Compare whole sequences across workbooks, retaining duplicate values and row order.
 * ZIP order, filenames and source row identifiers never establish cell mappings. Only the final
 * candidate columns, modes, coordinates and coverage counts cross the local boundary.
 */
public final class ReferenceEvidence {
    private ReferenceEvidence(){}
    private static final Pattern NUMBER=Pattern.compile("[-+]?(?:\\d+|\\d{1,3}(?:,\\d{3})+)(?:\\.\\d+)?");
    private static final Pattern SUM=Pattern.compile("(?i)SUM\\(\\$?([A-Z]{1,2})\\$?([1-9]\\d{0,5}):\\$?\\1\\$?([1-9]\\d{0,5})\\)");
    private static final JsonNodeFactory JSON=JsonNodeFactory.instance;
    private record Slot(String at,String sheet,CellAddress cell,boolean detail,int band,int last){}
    private record Signature(boolean detail,Map<List<String>,Integer> occurrences){}
    private record Match(String at,String column,String mode,List<List<String>> sequences){}
    private record Alignment(String at,int[] order,int width,boolean prefixed){}
    private static final Pattern NUMBERED=Pattern.compile("^(.*?[^0-9])?([0-9]{1,60})$");
    // A formatted identifier can corroborate other cells without being directly writable
    // from its raw key. Never emit the common prefix or any actual identifier.
    private static Alignment numbered(Set<String> keys,Map<String,List<List<String>>> samples,Map<String,Boolean> targets){
        if(keys.size()<2||keys.stream().anyMatch(k->!k.matches("[0-9]{1,60}")))return null;
        var numbers=keys.stream().map(k->k.replaceFirst("^0+(?!$)","")).toList();
        if(new HashSet<>(numbers).size()!=keys.size())return null;
        Alignment best=null;
        next:for(var e:samples.entrySet()){
            if(Boolean.TRUE.equals(targets.get(e.getKey())))continue;
            String prefix=null;
            int width=0;
            boolean padded=false;
            var index=new HashMap<String,Integer>();
            for(var group:e.getValue()){
                if(group.size()!=1)continue next;
                var m=NUMBERED.matcher(group.get(0));
                if(!m.matches())continue next;
                String head=Objects.toString(m.group(1),"");
                if(prefix!=null&&!prefix.equals(head))continue next;
                prefix=head;
                String digits=m.group(2),raw=digits.replaceFirst("^0+(?!$)","");
                if(index.put(raw,index.size())!=null)continue next;
                if(!raw.equals(digits)){padded=true;width=Math.max(width,digits.length());}
            }
            if(!index.keySet().containsAll(numbers))continue;
            if(padded)for(var group:e.getValue()){
                String digits=group.get(0).substring(prefix.length());
                if(digits.length()!=Math.max(width,digits.replaceFirst("^0+(?!$)","").length()))continue next;
            }
            int[] order=numbers.stream().mapToInt(index::get).toArray();
            if(best!=null&&!Arrays.equals(best.order,order))return null;
            best=new Alignment(e.getKey(),order,width,!prefix.isEmpty());
        }
        return best;
    }
    private static Signature signature(boolean detail,List<List<String>> groups){
        var counts=new HashMap<List<String>,Integer>();
        for(var group:groups)counts.merge(group,1,Integer::sum);
        return new Signature(detail,counts);
    }
    // Recompute only plain vertical totals, without executing workbook expressions.
    // Reject stale caches, nested formulas, links, errors and ranges including the total.
    private static String sum(Cell c){
        var match=SUM.matcher(c.getCellFormula());
        if(!match.matches())return null;
        int col=org.apache.poi.ss.util.CellReference.convertColStringToIndex(match.group(1));
        int from=Integer.parseInt(match.group(2))-1,to=Integer.parseInt(match.group(3))-1;
        if(to<from||to>=c.getRowIndex()||to-from>10_000)return null;
        BigDecimal total=BigDecimal.ZERO;
        boolean seen=false;
        for(int i=from;i<=to;i++){
            var row=c.getSheet().getRow(i);
            var value=row==null?null:row.getCell(col);
            if(value==null||value.getCellType()==CellType.BLANK)continue;
            if(value.getCellType()!=CellType.NUMERIC||DateUtil.isCellDateFormatted(value))return null;
            total=total.add(new BigDecimal(NumberToTextConverter.toText(value.getNumericCellValue())));
            seen=true;
        }
        return seen?FlowEngine.display(total):null;
    }
    private static String read(Cell c,boolean detail){
        if(c==null)return "";
        return switch(c.getCellType()){
            case BLANK -> "";
            case STRING -> c.getStringCellValue().strip();
            case BOOLEAN -> Boolean.toString(c.getBooleanCellValue());
            case NUMERIC -> {
                if(DateUtil.isCellDateFormatted(c))yield c.getLocalDateTimeCellValue().toLocalDate().toString();
                String format=c.getCellStyle().getDataFormatString();
                if(format!=null&&format.matches("0{2,32}"))yield new DataFormatter(Locale.ROOT).formatCellValue(c);
                yield FlowEngine.display(new BigDecimal(NumberToTextConverter.toText(c.getNumericCellValue())));
            }
            case FORMULA -> detail?null:sum(c);
            default -> null;
        };
    }
    private static List<Slot> slots(Workbook blank,Map<String,Boolean> targets,ObjectNode result){
        var slots=new ArrayList<Slot>();
        for(int i=0;i<blank.getNumberOfSheets();i++){
            String prefix="P"+(i+1)+"!";
            var sheet=blank.getSheetAt(i);
            var bands=new TreeSet<Integer>();
            for(var t:targets.entrySet())if(t.getKey().startsWith(prefix)&&t.getValue())
                bands.add(new CellAddress(t.getKey().substring(prefix.length())).getRow());
            for(var t:targets.entrySet()){
                if(!t.getKey().startsWith(prefix))continue;
                var at=new CellAddress(t.getKey().substring(prefix.length()));
                if(bands.size()>1&&at.getRow()>=bands.first()){result.put("partial",true);continue;}
                int band=bands.isEmpty()?-1:bands.first();
                if(slots.size()>=96){result.put("partial",true);return slots;}
                slots.add(new Slot(prefix+at.formatAsString(),sheet.getSheetName(),at,t.getValue(),band,
                        Math.max(sheet.getLastRowNum(),band)));
            }
        }
        return slots;
    }
    // A numbered header may occupy a styled blank with no adjacent label. Use
    // only physical blank cells above the detail band, on sheets with targets.
    // These positions never enter the writable cells, output mappings or report.
    private static Map<String,Slot> blankHeaders(Workbook blank,List<Slot> slots,Map<String,Boolean> targets){
        var headers=new LinkedHashMap<String,Slot>();
        var ends=new LinkedHashMap<String,Integer>();
        for(var slot:slots)ends.merge(slot.sheet,slot.band<0?10:Math.min(10,slot.band),Math::min);
        for(var entry:ends.entrySet()){
            var sheet=blank.getSheet(entry.getKey());
            String prefix="P"+(blank.getSheetIndex(sheet)+1)+"!";
            for(int i=0;i<entry.getValue();i++){
                var row=sheet.getRow(i);
                if(row==null)continue;
                for(var cell:row){
                    if(cell.getColumnIndex()>=64||cell.getCellType()!=CellType.BLANK)continue;
                    var at=prefix+cell.getAddress().formatAsString();
                    if(targets.containsKey(at))continue;
                    if(headers.size()>=128)return Map.of();
                    headers.put(at,new Slot(at,entry.getKey(),cell.getAddress(),false,-1,-1));
                }
            }
        }
        return headers;
    }
    private static void cancelled()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
    }
    private static List<List<String>> values(List<List<Map<String,Object>>> groups,String column,String mode)throws IOException{
        var sequences=new ArrayList<List<String>>();
        for(var group:groups){
            cancelled();
            if(mode.equals("count")){sequences.add(List.of(String.valueOf(group.size())));continue;}
            var series=new ArrayList<String>();
            BigDecimal sum=BigDecimal.ZERO;
            String first=null;
            for(var row:group){
                String value=FlowEngine.display(row.get(column));
                if(mode.equals("rows"))series.add(value);
                else if(mode.equals("sum")){
                    if(value.length()>48||!NUMBER.matcher(value).matches())return null;
                    sum=sum.add(new BigDecimal(value.replace(",","")));
                }else if(first==null)first=value;
                else if(!first.equals(value))return null; // Never infer first-of-many from a mixed group.
            }
            if(mode.equals("sum"))series.add(FlowEngine.display(sum));
            else if(mode.equals("first"))series.add(first);
            sequences.add(series);
        }
        return sequences;
    }
    public static ObjectNode analyze(byte[] layout,List<WorkbookSnapshot> books,Map<String,Boolean> targets,
                                     Plan base,List<List<Upload>> files,SourceProfiler.Profile profile)throws IOException{
        var result=JSON.objectNode().put("partial",false);
        long deadline=System.nanoTime()+5_000_000_000L;
        var names=new LinkedHashSet<String>();
        var sheetFiles=new HashMap<String,Integer>();
        var filenames=new ArrayList<String>();
        List<Slot> slots;
        Map<String,Slot> headers;
        try(var blank=ExcelWorkbook.openData(layout)){
            for(var s:blank)names.add(s.getSheetName());
            slots=slots(blank,targets,result);
            headers=books.size()>1?blankHeaders(blank,slots,targets):Map.of();
        }
        var identifiers=new LinkedHashMap<String,List<List<String>>>();
        headers.keySet().forEach(at->identifiers.put(at,new ArrayList<>()));
        var samples=new LinkedHashMap<String,List<List<String>>>();
        var kinds=new LinkedHashMap<String,String>();
        slots.forEach(t->samples.put(t.at,new ArrayList<>()));
        int matches=0,budget=250_000;
        for(var file:books){
            cancelled();
            if(System.nanoTime()>=deadline)return JSON.objectNode().put("partial",true);
            try(var book=ExcelWorkbook.openData(file.bytes())){
                if(names.stream().noneMatch(name->book.getSheet(name)!=null))continue;
                matches++;
                filenames.add(file.filename());
                for(String name:names)if(book.getSheet(name)!=null)sheetFiles.merge(name,1,Integer::sum);
                for(var it=identifiers.entrySet().iterator();it.hasNext();){
                    var entry=it.next();
                    var header=headers.get(entry.getKey());
                    var sheet=book.getSheet(header.sheet);
                    var row=sheet==null?null:sheet.getRow(header.cell.getRow());
                    var cell=row==null?null:row.getCell(header.cell.getColumn());
                    // Never use formulas or an arbitrary numeric measure as a hidden identifier.
                    String text=cell!=null&&cell.getCellType()==CellType.STRING?cell.getStringCellValue().strip():"";
                    var m=NUMBERED.matcher(text);
                    if(text.length()>100||!m.matches()||m.group(1)==null){it.remove();continue;}
                    entry.getValue().add(List.of(text));
                }
                for(var t:slots){
                    if(!samples.containsKey(t.at))continue;
                    var sheet=book.getSheet(t.sheet);
                    if(sheet==null){samples.remove(t.at);result.put("partial",true);continue;}
                    int delta=t.band<0?0:Math.max(0,sheet.getLastRowNum()-t.last);
                    int start=t.cell.getRow()+(t.band>=0&&t.cell.getRow()>t.band?delta:0);
                    int count=t.detail?1+delta:1;
                    if((budget-=count)<0)return JSON.objectNode().put("partial",true);
                    var seq=new ArrayList<String>();
                    for(int j=0;j<count;j++){
                        if((j&255)==0){
                            cancelled();
                            if(System.nanoTime()>=deadline)return result.put("partial",true);
                        }
                        var row=sheet.getRow(start+j);
                        var cell=row==null?null:row.getCell(t.cell.getColumn());
                        String v=read(cell,t.detail);
                        if(v==null||!v.isBlank()){
                            // A formula we cannot safely reproduce is still a populated target.
                            String kind=v==null?"mixed":FlowEngine.parseDate(v)!=null?"date":
                                    v.length()<=500&&NUMBER.matcher(v).matches()?"number":"text";
                            kinds.merge(t.at,kind,(a,b)->a.equals(b)?a:"mixed");
                        }
                        if(v==null||v.length()>500){samples.remove(t.at);result.put("partial",true);break;}
                        seq.add(v);
                    }
                    if(samples.containsKey(t.at))samples.get(t.at).add(seq);
                }
            }
        }
        result.put("matchingFiles",matches).put("extraWorkbookCount",books.size()-matches);
        if(matches==0)return result;
        var structure=result.putArray("structure");
        for(String sheet:names){
            var local=slots.stream().filter(t->sheet.equals(t.sheet)).toList();
            int ordinal=structure.size()+1;
            var page=structure.addObject().put("sheet",ordinal).put("files",sheetFiles.getOrDefault(sheet,0))
                    .put("targetCells",local.size());
            int filled=0;
            var rowCounts=new int[matches];
            for(var t:local){
                var seq=samples.get(t.at);
                if(kinds.containsKey(t.at))filled++;
                if(seq==null)continue;
                if(t.detail){
                    page.put("detailStart",t.band+1);
                    for(int i=0;i<matches;i++)for(int j=0;j<seq.get(i).size();j++)
                        if(!seq.get(i).get(j).isBlank())rowCounts[i]=Math.max(rowCounts[i],j+1);
                }
            }
            page.put("filledCells",filled);
            if(page.has("detailStart")){
                // An untouched template row is a zero-row band only when every
                // detail target on the sheet was readable and empty in that file.
                if(local.stream().filter(Slot::detail).allMatch(t->samples.containsKey(t.at)))
                    for(var t:local)if(t.detail)for(int i=0;i<matches;i++)
                        if(rowCounts[i]==0)samples.get(t.at).set(i,List.of());
                var counts=Arrays.stream(rowCounts).summaryStatistics();
                page.put("minRows",counts.getMin()).put("maxRows",counts.getMax());
            }
        }
        var naming=new ReferenceNames(filenames);
        identifiers.putAll(samples);
        var process=new ReferenceProcesses(samples,targets,deadline);
        var index=new HashMap<Signature,List<String>>();
        for(var entry:samples.entrySet()){
            var seq=entry.getValue();
            if(seq.stream().anyMatch(a->a.stream().allMatch(String::isBlank)))continue;
            var sig=signature(targets.get(entry.getKey()),seq);
            if(matches>1&&sig.occurrences.size()==1)continue;
            index.computeIfAbsent(sig,k->new ArrayList<>()).add(entry.getKey());
        }
        var groupOut=result.putArray("groupCandidates");
        var mapOut=result.putArray("mappingCandidates");
        var details=new ReferenceDetails(result,process,deadline,samples,targets);
        var engine=new FlowEngine(()->Thread.currentThread().isInterrupted()||System.nanoTime()>=deadline);
        var output=new Output("check",base.sources().get(0).name(),List.of());
        try{
            var preview=engine.run(new Plan(base.sources(),List.of(),List.of(output),null,null),files);
            if(preview.error()!=null)return result.put("partial",true);
        }catch(java.util.concurrent.CancellationException timeout){
            cancelled();
            return result.put("partial",true);
        }
        long comparisons=0;
        for(var source:profile.sources()){
            String id="S"+source.source();
            var rows=engine.profileRows(base.sources().get(source.source()-1).name());
            if(rows.isEmpty())continue;
            var keys=new ArrayList<String>();
            if(matches==1)keys.add(null);
            else for(var c:source.columns())if(c.distinctCount()==matches)keys.add(c.name());
            for(String key:keys){
                cancelled();
                if(groupOut.size()>=16||System.nanoTime()>=deadline)return result.put("partial",true);
                var groups=new LinkedHashMap<String,List<Map<String,Object>>>();
                int blank=0;
                for(var row:rows){
                    String v=key==null?"*":FlowEngine.display(row.get(key));
                    if(v.isBlank()){blank++;continue;}
                    groups.computeIfAbsent(v,k->new ArrayList<>()).add(row);
                }
                if(groups.size()!=matches)continue;
                var buckets=List.copyOf(groups.values());
                var hits=new ArrayList<Match>();
                var modes=new ArrayList<>(List.of("first","rows"));
                if(rows.size()-blank>matches)modes.add("sum");
                if(rows.size()-blank>matches||matches==1)modes.add("count");
                // Try the grouping column first so direct key matches can align the other cells.
                var columns=new LinkedHashSet<String>();
                if(key!=null)columns.add(key);
                for(var c:source.columns())columns.add(c.name());
                for(String column:columns)for(String mode:modes){
                    if(index.isEmpty())break;
                    // Count is a property of the bucket, independent of the selected field.
                    if(mode.equals("count")&&!column.equals(columns.iterator().next()))continue;
                    if(System.nanoTime()>=deadline||(comparisons+=rows.size())>2_000_000L||hits.size()>128)return result.put("partial",true);
                    var seq=values(buckets,column,mode);
                    if(seq==null)continue;
                    var positions=index.get(signature("rows".equals(mode),seq));
                    if(positions!=null)for(String at:positions)hits.add(new Match(at,column,mode,seq));
                }
                var checked=new LinkedHashSet<String>();
                // If a column uniquely identifies each workbook, all remaining matches must
                // agree with that pairing, not merely have identical totals in a different file.
                int[] order=matches==1?new int[]{0}:null;
                for(var hit:hits){
                    var actual=samples.get(hit.at);
                    if(!"sum".equals(hit.mode)&&!"count".equals(hit.mode)&&new HashSet<>(actual).size()==matches){
                        order=new int[matches];
                        for(int i=0;i<matches;i++)order[i]=actual.indexOf(hit.sequences.get(i));
                        break;
                    }
                }
                var anchor=order==null&&key!=null?numbered(groups.keySet(),identifiers,targets):null;
                if(anchor!=null)order=anchor.order;
                naming.check(id,key,columns,buckets,order);
                for(var hit:hits){
                    var actual=samples.get(hit.at);
                    if(matches>1&&order==null)continue;
                    boolean aligned=true;
                    if(order!=null)for(int i=0;i<matches;i++)if(!actual.get(order[i]).equals(hit.sequences.get(i)))aligned=false;
                    if(!aligned)continue;
                    checked.add(hit.at);
                    if(mapOut.size()>=24){result.put("partial",true);continue;}
                    var rule=mapOut.addObject().put("at",hit.at).put("from",id).put("column",hit.column)
                            .put("mode",hit.mode).put("checkedFiles",matches);
                    if(key!=null)rule.put("by",key);
                }
                if(key!=null){
                    var candidate=groupOut.addObject().put("from",id).put("by",key).put("groups",matches)
                            .put("blankRows",blank).put("verifiedCells",checked.size());
                    if(anchor!=null&&targets.containsKey(anchor.at))candidate.putObject("alignment").put("at",anchor.at).put("width",anchor.width)
                            .put("hasPrefix",anchor.prefixed).put("checkedFiles",matches);
                }
                if(order!=null){
                    var aligned=new ArrayList<>(buckets);
                    for(int i=0;i<matches;i++)aligned.set(order[i],buckets.get(i));
                    String by=Objects.toString(key,"");
                    process.check(id,by,source,aligned,checked);
                    details.check(id,by,source,aligned);
                }
            }
        }
        naming.write(result);
        process.write(result);
        var explained=new HashSet<String>();
        for(String field:List.of("mappingCandidates","processCandidates","ambiguousCandidates"))
            for(var rule:result.path(field))explained.add(rule.path("at").asText());
        for(var ledger:result.path("ledgerCandidates"))
            for(String field:List.of("debitAt","creditAt","balanceAt"))explained.add(ledger.path(field).asText());
        var unknown=result.putArray("unexplainedTargets");
        for(var entry:kinds.entrySet()){
            String at=entry.getKey();
            if(explained.contains(at))continue;
            if(unknown.size()>=16){result.put("partial",true);break;}
            unknown.addObject().put("at",at).put("detail",targets.get(at)).put("expectedKind",entry.getValue());
        }
        if(System.nanoTime()>=deadline)result.put("partial",true);
        return result;
    }
}
