package com.sheetflow.excel;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;

/** Repeatable rows for header detection and ingestion. CSV fields never pass through Excel type inference. */
public final class TabularReader implements Closeable {
    public static final int MAX_BYTES=50*1024*1024, MAX_FILES=64, MAX_BATCH_BYTES=100*1024*1024;
    static final int MAX_CELLS=10_000_000, MAX_ROWS=200_000;
    record Record(int number,Object[] cells) {
        Object get(int col){return col<cells.length?cells[col]:null;}
    }
    record Tab(String name,boolean hidden,Iterable<Record> rows) {}
    final List<Tab> tabs=new ArrayList<>();
    private final Closeable resource;

    public static void validate(String name,long size){
        if(name==null||name.length()>255||!name.matches("(?i).+[.](xlsx?|csv)")||size<=0||size>MAX_BYTES)
            throw new IllegalArgumentException("请选择不超过 50 MB 的非空 .xlsx / .xls / .csv 数据文件");
    }
    TabularReader(FlowEngine.Upload file,boolean preview) throws IOException {
        this(file,preview,false);
    }
    private TabularReader(FlowEngine.Upload file,boolean preview,boolean raw) throws IOException {
        validate(file.name(),file.bytes().length);
        String name=file.name().toLowerCase(Locale.ROOT);
        if(name.endsWith(".csv")){
            resource=null;
            String text=decode(file.bytes());
            String line=text.lines().filter(s->!s.isBlank()).findFirst().orElse("");
            char delimiter=!line.contains(",")&&line.contains("\t")?'\t':',';
            tabs.add(new Tab("Sheet1",false,()->new CsvRows(text,delimiter)));
            return;
        }
        var input=new ByteArrayInputStream(file.bytes());
        try{
            resource=name.endsWith(".xls")?new HSSFWorkbook(input):ExcelWorkbook.openTabular(file.bytes(),tabs);
        }catch(ExcelWorkbook.FormulaSizeException e){throw e;}
        catch(RuntimeException e){throw new IOException("无法读取工作簿，请检查文件格式",e);}
        if(!(resource instanceof Workbook book))return;
        try{
            long count=0;
            for(int i=0;i<book.getNumberOfSheets();i++){
                Sheet sheet=book.getSheetAt(i);
                for(Row row:sheet){
                    if(row.getLastCellNum()>ExcelWorkbook.DATA_MAX_COLS)throw new IOException("工作表最大列数为 "+ExcelWorkbook.DATA_MAX_COLS);
                    if((count+=row.getPhysicalNumberOfCells())>MAX_CELLS)throw new IOException("工作簿单元格超过上限");
                }
                tabs.add(new Tab(sheet.getSheetName(),book.isSheetHidden(i)||book.isSheetVeryHidden(i),
                        ()->rows(sheet)));
            }
            if(tabs.isEmpty())throw new IOException("工作簿没有工作表");
            // Grid inspection must see the original formula type and never its cached result.
            if(raw)return;
            try{FlowFormula.evaluate(book,true);}
            catch(RuntimeException e){
                // During inspection ordinary cells remain usable, but never trust formula caches.
                if(!preview)throw e;
            }
        }catch(IOException|RuntimeException e){close();throw e;}
    }
    public record Grid(List<FlowEngine.PreviewRow> rows,List<String> mergedRegions){}
    public static Grid grid(FlowEngine.Upload file,FlowEngine.Source source,int start,int count,
                            boolean samples,java.util.function.UnaryOperator<String> mask)throws IOException{
        if(start<1||start>50||count<1||count>25)throw new IllegalArgumentException("无效的查看范围");
        int end=Math.min(50,start+count-1);
        try(var book=new TabularReader(file,true,!samples)){
            var tab=source.sheet()==null||source.sheet().isBlank()?book.tabs.get(0):book.tabs.stream()
                    .filter(t->t.name().equalsIgnoreCase(source.sheet())).findFirst().orElseThrow();
            var rows=new ArrayList<FlowEngine.PreviewRow>();
            var formatter=new DataFormatter(Locale.CHINA);
            for(var row:tab.rows()){
                if(row.number()>end)break;
                if(row.number()<start)continue;
                var values=new ArrayList<String>();
                boolean header=row.number()<=source.header();
                for(int i=0;i<Math.min(row.cells().length,24);i++){
                    var raw=row.get(i);
                    String type=placeholder(raw);
                    if((!header&&!samples)||type.isEmpty()||type.equals("[公式]"))values.add(type);
                    else{
                        String text=mask.apply(FlowEngine.previewValue(raw,formatter));
                        values.add(text.substring(0,Math.min(text.length(),samples?60:40)));
                    }
                }
                rows.add(new FlowEngine.PreviewRow(row.number(),values));
            }
            var merged=new ArrayList<String>();
            java.util.function.Consumer<CellRangeAddress> collect=range->{
                if(range.getFirstColumn()<24&&range.getFirstRow()<end&&range.getLastRow()>=start-1)
                    merged.add(range.formatAsString());
            };
            if(book.resource instanceof Workbook wb)wb.getSheet(tab.name()).getMergedRegions().forEach(collect);
            if(book.resource instanceof StreamingXlsx stream)stream.merged(tab.name(),collect);
            return new Grid(rows,merged);
        }
    }
    private static String placeholder(Object raw){
        if(raw==null)return "";
        if(raw instanceof Cell c)return switch(c.getCellType()){
            case BLANK -> "";
            case FORMULA -> "[公式]";
            case NUMERIC -> DateUtil.isCellDateFormatted(c)?"[日期]":"[数值]";
            case STRING -> c.getStringCellValue().isBlank()?"":"[文本]";
            default -> "[文本]";
        };
        if(raw instanceof StreamingXlsx.Scalar scalar)return scalar.placeholder();
        return raw.toString().isBlank()?"":"[文本]";
    }
    private static Iterator<Record> rows(Sheet sheet){
        var rows=sheet.rowIterator();
        return new Iterator<>(){
            public boolean hasNext(){return rows.hasNext();}
            public Record next(){
                var row=rows.next();
                var cells=new Object[Math.max(0,row.getLastCellNum())];
                for(Cell cell:row)cells[cell.getColumnIndex()]=cell;
                return new Record(row.getRowNum()+1,cells);
            }
        };
    }
    public void close()throws IOException{if(resource!=null)resource.close();}

    private static String decode(byte[] bytes)throws IOException{
        boolean bom=bytes.length>=3&&bytes[0]==(byte)0xef&&bytes[1]==(byte)0xbb&&bytes[2]==(byte)0xbf;
        int start=bom?3:0;
        try{
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes,start,bytes.length-start)).toString();
        }catch(CharacterCodingException e){
            if(bom)throw new IOException("CSV 的 UTF-8 编码无效");
            try{return Charset.forName("GB18030").newDecoder().decode(ByteBuffer.wrap(bytes)).toString();}
            catch(CharacterCodingException invalid){throw new IOException("CSV 请使用 UTF-8 或 GB18030 编码");}
        }
    }

    // Count logical records, including empty ones. Quoted CR/LF belongs to the field.
    private static final class CsvRows implements Iterator<Record>{
        final String text;
        final char delimiter;
        int pos,number,cells;
        CsvRows(String text,char delimiter){this.text=text;this.delimiter=delimiter;}
        public boolean hasNext(){return pos<text.length();}
        public Record next(){
            if(!hasNext())throw new NoSuchElementException();
            if(++number>MAX_ROWS+100)throw new IllegalArgumentException("CSV 行数超过上限");
            var fields=new ArrayList<String>();
            while(true){
                if(fields.size()>=ExcelWorkbook.DATA_MAX_COLS||++cells>MAX_CELLS)throw new IllegalArgumentException("CSV 列数或单元格超过上限");
                var field=new StringBuilder();
                boolean quoted=take('"');
                while(pos<text.length()){
                    char ch=text.charAt(pos);
                    if(!quoted&&(ch==delimiter||ch=='\r'||ch=='\n'))break;
                    pos++;
                    if(ch=='"'){
                        if(!quoted)throw invalid();
                        if(!take('"')){quoted=false;break;}
                    }
                    if(ch==0||field.length()>=32767)throw new IllegalArgumentException("CSV 单元格无效或过长");
                    field.append(ch);
                }
                if(quoted)throw invalid();
                fields.add(field.toString());
                if(take(delimiter))continue;
                if(take('\r'))take('\n');
                else if(!take('\n')&&hasNext())throw invalid();
                return new Record(number,fields.toArray());
            }
        }
        private boolean take(char c){
            if(!hasNext()||text.charAt(pos)!=c)return false;
            pos++;
            return true;
        }
        private IllegalArgumentException invalid(){return new IllegalArgumentException("CSV 第 "+number+" 行引号或分隔符无效");}
    }
}
