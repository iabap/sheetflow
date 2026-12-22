package com.sheetflow.excel;

import java.io.*;
import java.math.BigDecimal;
import java.util.*;
import org.apache.poi.ss.formula.*;
import org.apache.poi.ss.formula.ptg.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellAddress;
import org.apache.poi.xssf.usermodel.*;

/** Rebuild the untrusted layout first. Bindings always refer to coordinates before row expansion. */
public final class FlowLayout {
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
    public record Binding(String sheet,String cell,String input,String field,String mode,Integer endRow,Integer subtotalRow,boolean replaceFormula) {
        public Binding(String sheet,String cell,String input,String field,String mode){this(sheet,cell,input,field,mode,null,null,false);}
    }
    public record Inspection(WorkbookView book,List<String> removed) {}
    static boolean allowed(String formula) {return FlowFormula.allowed(formula);}
    private static void check(boolean ok,String message){
        if(!ok)throw new IllegalArgumentException(message);
    }
    public static Inspection inspect(byte[] bytes) throws IOException {
        var removed=new ArrayList<String>();
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(TemplateEditor.layout(bytes,removed)))) {
            return new Inspection(WorkbookView.read(book,true,true),removed);
        }
    }

    private final byte[] layout;
    public FlowLayout(byte[] bytes) throws IOException {
        layout=TemplateEditor.layout(bytes,new ArrayList<>());
    }
    public byte[] clean(){return layout;}
    public WorkbookView structure() throws IOException {
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(layout))){
            return WorkbookView.read(book,true,true);
        }
    }

    private static CellAddress address(Binding binding) {
        check(binding!=null && binding.sheet()!=null && binding.cell()!=null &&
                binding.cell().matches("[A-Z]{1,2}[1-9][0-9]{0,2}") &&
                (binding.field()!=null || "serial".equals(binding.mode())) && binding.mode()!=null,"标注缺少工作表、位置或字段");
        var at=new CellAddress(binding.cell());
        check(at.getRow()<100 && at.getColumn()<64,"标注范围为前 100 行、64 列");
        return at;
    }
    private static Cell cell(XSSFSheet sheet,int row,int col){
        var target=sheet.getRow(row);
        if(target==null)target=sheet.createRow(row);
        return target.getCell(col,Row.MissingCellPolicy.CREATE_NULL_AS_BLANK);
    }

    // Excel ignores text in SUM(range), even when the same text works in B2*2.
    // Detect numeric ranges before expanding rows. Do not infer numeric types for
    // other CSV columns (notably identifiers), quoted text or source data itself.
    private static Set<Binding> numericInputs(XSSFWorkbook book,Map<XSSFSheet,Map<CellAddress,Binding>> grouped){
        var numeric=new HashSet<Binding>();
        var parser=XSSFEvaluationWorkbook.create(book);
        for(var sheet:book)for(var row:sheet)for(var cell:row){
            if(cell.getCellType()!=CellType.FORMULA||!cell.getCellFormula().contains(":"))continue;
            var tokens=FormulaParser.parse(cell.getCellFormula(),parser,FormulaType.CELL,book.getSheetIndex(sheet),row.getRowNum());
            for(int i=1;i<tokens.length;i++){
                if(!(tokens[i-1] instanceof AreaPtgBase area))continue;
                boolean sum=tokens[i] instanceof AttrPtg attr&&attr.isSum();
                if(!sum&&!(tokens[i] instanceof AbstractFunctionPtg fn&&fn.getNumberOfOperands()==1&&
                        Set.of("SUM","AVERAGE","MIN","MAX","COUNT").contains(fn.getName())))continue;
                var target=area instanceof Area3DPxg ref?book.getSheet(ref.getSheetName()):sheet;
                var bindings=grouped.get(target);
                if(bindings==null)continue;
                bindings.forEach((at,b)->{
                    if(area.getFirstRow()<=at.getRow()&&at.getRow()<=area.getLastRow()&&
                            area.getFirstColumn()<=at.getColumn()&&at.getColumn()<=area.getLastColumn())numeric.add(b);
                });
            }
        }
        return numeric;
    }
    private static final java.util.regex.Pattern DECIMAL=java.util.regex.Pattern.compile(
            "[+-]?(?:0|[1-9][0-9]*|[1-9][0-9]{0,2}(?:,[0-9]{3})+)(?:[.][0-9]+)?");
    private static Object numericValue(Object value){
        if(!(value instanceof String s)||s.length()>48||!DECIMAL.matcher(s).matches())return value;
        var number=new BigDecimal(s.replace(",",""));
        return number.precision()<=15?number:value;
    }

    // Collapse whole-band references before POI shifts the footer. A fixed pointer
    // to a subtotal cannot safely follow a different number of groups.
    private static void prepareReferences(XSSFSheet sheet,int first,int last){
        var book=sheet.getWorkbook();
        var parser=XSSFEvaluationWorkbook.create(book);
        for(var tab:book)for(var line:tab){
            if(tab==sheet&&line.getRowNum()>first&&line.getRowNum()<=last)continue;
            for(var cell:line){
                if(cell.getCellType()!=CellType.FORMULA)continue;
                var tokens=FormulaParser.parse(cell.getCellFormula(),parser,FormulaType.CELL,book.getSheetIndex(tab),line.getRowNum());
                boolean changed=false;
                for(var token:tokens){
                    boolean local=token instanceof Pxg ref?sheet.getSheetName().equalsIgnoreCase(ref.getSheetName()):tab==sheet;
                    if(!local)continue;
                    boolean unsafe=false;
                    if(token instanceof AreaPtgBase area){
                        if(area.getFirstRow()==first&&area.getLastRow()==last){
                            area.setLastRow(first);
                            changed=true;
                        }else unsafe=area.getFirstRow()>first&&area.getFirstRow()<=last||area.getLastRow()>first&&area.getLastRow()<=last;
                    }else if(token instanceof RefPtgBase ref)unsafe=ref.getRow()>first&&ref.getRow()<=last;
                    check(!unsafe,tab.getSheetName()+"!"+cell.getAddress()+" 引用了将被替换的占位行，请绑定汇总结果或引用整个明细区域");
                }
                if(changed)cell.setCellFormula(FormulaRenderer.toFormulaString(parser,tokens));
            }
        }
    }

    private static void expand(FlowEngine engine,XSSFSheet sheet,int row,int count,Binding region) throws IOException {
        int last=region==null?row:region.endRow()-1;
        int delta=Math.max(1,count)-(last-row+1);
        check(sheet.getLastRowNum()+delta<100_000,"明细展开后超过 100000 行，请先筛选");
        for(var range:sheet.getMergedRegions()){
            check(range.getFirstRow()>last || range.getLastRow()<row,"明细样板行不支持合并区域，请选用普通行");
        }
        if(region==null&&count<=1)return;
        var styles=new HashMap<Integer,CellStyle>();
        short height=-1;
        if(region!=null){
            if(region.subtotalRow()!=null){
                var sample=sheet.getRow(region.subtotalRow()-1);
                check(sample!=null,"小计样板行不存在");
                height=sample.getHeight();
                for(var c:sample)styles.put(c.getColumnIndex(),c.getCellStyle());
            }
            for(var at:sheet.getCellComments().keySet())check(at.getRow()<=row||at.getRow()>last,"替换区域含批注，请先移出区域");
        }
        int end=sheet.getLastRowNum();
        if(region!=null){
            if(last>row)prepareReferences(sheet,row,last);
            for(int r=last;r>row;r--){
                var line=sheet.getRow(r);
                if(line!=null)sheet.removeRow(line);
            }
        }
        if(delta!=0)FlowDecoration.insert(sheet,last,end,delta);
        var policy=new CellCopyPolicy.Builder().copyHyperlink(false).mergedRegions(false).build();
        for(int i=1;i<count;i++){
            if(i%256==0)engine.checkCancelled();
            sheet.copyRows(row,row,row+i,policy);
        }
        if(height>=0){
            var data=engine.auditTable(region.input()).rows();
            for(int i=0;i<count;i++)if(data.get(i).subtotal()){
                sheet.getRow(row+i).setHeight(height);
                for(var style:styles.entrySet())cell(sheet,row+i,style.getKey()).setCellStyle(style.getValue());
            }
        }
        // Range tokens preserve quoted text, mixed references and references to other tabs.
        var book=sheet.getWorkbook();
        var parser=XSSFEvaluationWorkbook.create(book);
        for(var tab:book)for(var line:tab){
            if(tab==sheet&&line.getRowNum()>=row&&line.getRowNum()<=last+delta)continue;
            for(var cell:line){
                if(cell.getCellType()!=CellType.FORMULA||!cell.getCellFormula().contains(":"))continue;
                var tokens=FormulaParser.parse(cell.getCellFormula(),parser,FormulaType.CELL,book.getSheetIndex(tab),line.getRowNum());
                boolean changed=false;
                for(var token:tokens)if(token instanceof AreaPtgBase range&&range.getLastRow()==row){
                    boolean local=range instanceof Area3DPxg ref
                            ?ref.getLastSheetName()==null&&sheet.getSheetName().equalsIgnoreCase(ref.getSheetName()):tab==sheet;
                    if(local){range.setLastRow(last+delta);changed=true;}
                }
                if(changed)cell.setCellFormula(FormulaRenderer.toFormulaString(parser,tokens));
            }
        }
    }

    // An empty band keeps its original blank row. Each populated band expands only once.
    static int expandedRow(int anchor,SortedMap<Integer,Integer> counts){
        int row=anchor;
        for(int count:counts.headMap(anchor).values())row+=Math.max(0,count-1);
        return row;
    }

    static int placedRow(int anchor,SortedMap<Integer,Integer> counts,Map<Integer,Binding> regions){
        int offset=expandedRow(anchor,counts);
        for(var e:regions.entrySet())if(e.getKey()<anchor)offset-=e.getValue().endRow()-1-e.getKey();
        return offset;
    }

    public byte[] fill(FlowEngine engine,List<Binding> bindings) throws IOException {
        var out=new ByteArrayOutputStream();
        fillTo(engine,bindings,out);
        return out.toByteArray();
    }
    public void fillTo(FlowEngine engine,List<Binding> bindings,OutputStream out)throws IOException{
        check(bindings!=null && !bindings.isEmpty() && bindings.size()<=500,"请选择 1–500 个模板单元格进行标注");
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(layout))){
            var grouped=new LinkedHashMap<XSSFSheet,Map<CellAddress,Binding>>();
            for(var b:bindings){
                var at=address(b);
                var sheet=book.getSheet(b.sheet());
                check(sheet!=null,"找不到模板工作表「"+b.sheet()+"」");
                var row=sheet.getRow(at.getRow());
                var original=row==null?null:row.getCell(at.getColumn());
                check(b.replaceFormula() || original==null || original.getCellType()!=CellType.FORMULA,"请保留模板公式，改选空白格 "+at);
                if(b.replaceFormula()&&original!=null&&original.getCellType()==CellType.FORMULA)original.setBlank();
                check(grouped.computeIfAbsent(sheet,k->new LinkedHashMap<>()).putIfAbsent(at,b)==null,"重复标注 "+at);
                for(var range:sheet.getMergedRegions())if(range.isInRange(at.getRow(),at.getColumn()))
                    check(range.getFirstRow()==at.getRow() && range.getFirstColumn()==at.getColumn(),"合并区域请标注左上角 "+range.formatAsString());
            }
            var numeric=numericInputs(book,grouped);
            long expanded=0;
            for(var entry:grouped.entrySet()){
                var sheet=entry.getKey();
                var sources=new HashMap<Integer,String>();
                var counts=new TreeMap<Integer,Integer>();
                var regions=new TreeMap<Integer,Binding>();
                for(var item:entry.getValue().entrySet()){
                    var at=item.getKey();
                    var b=item.getValue();
                    if(b.endRow()!=null||b.subtotalRow()!=null){
                        int first=at.getRow()+1;
                        check("rows".equals(b.mode())&&b.endRow()!=null&&b.endRow()>=first&&b.endRow()<=sheet.getLastRowNum()+1,
                                "请设置有效的逐行替换结束行");
                        check(b.subtotalRow()==null||b.subtotalRow()>first&&b.subtotalRow()<=b.endRow(),"小计样板须在替换区域内且位于明细行之后");
                        var prior=regions.putIfAbsent(first-1,b);
                        check(prior==null||prior.endRow().equals(b.endRow())&&Objects.equals(prior.subtotalRow(),b.subtotalRow()),"同一行的替换区域不一致");
                    }
                    if(!"rows".equals(b.mode()))continue;
                    int anchor=at.getRow();
                    String old=sources.putIfAbsent(anchor,b.input());
                    check(old==null||Objects.equals(old,b.input()),sheet.getSheetName()+" 第 "+(anchor+1)+" 行的明细必须来自同一张表");
                    counts.computeIfAbsent(anchor,k->engine.values(b).size());
                    cell(sheet,anchor,at.getColumn());
                }
                for(var at:entry.getValue().keySet()){
                    var preceding=regions.lowerEntry(at.getRow());
                    check(preceding==null||preceding.getValue().endRow()<=at.getRow(),"替换区域内部不能另设标注 "+at);
                }
                // Expand from the bottom up so that each anchor still has its original coordinate.
                for(var band:counts.descendingMap().entrySet()){
                    int anchor=band.getKey(),count=band.getValue();
                    expanded+=(long)count*sheet.getRow(anchor).getLastCellNum();
                    check(expanded<=TabularReader.MAX_CELLS,"展开后单元格过多，请减少列数或行数");
                    expand(engine,sheet,anchor,count,regions.get(anchor));
                }
                for(var item:entry.getValue().entrySet()){
                    var at=item.getKey();
                    var b=item.getValue();
                    check("rows".equals(b.mode())||!counts.containsKey(at.getRow()),"同一明细行只能使用逐行填入");
                    int row=placedRow(at.getRow(),counts,regions);
                    engine.checkCancelled();
                    var values=engine.values(b);
                    boolean asNumber=numeric.contains(b);
                    for(int i=0;i<Math.max(1,values.size());i++){
                        var value=values.isEmpty()?null:values.get(i);
                        FlowEngine.writeValue(cell(sheet,row+i,at.getColumn()),asNumber?numericValue(value):value);
                    }
                }
            }
            engine.checkCancelled();
            FlowFormula.evaluate(book,false);
            book.write(out);
        }
    }
    public WorkbookView preview(FlowEngine engine,List<Binding> bindings) throws IOException {
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(fill(engine,bindings)))){
            return WorkbookView.read(book,false);
        }
    }
}
