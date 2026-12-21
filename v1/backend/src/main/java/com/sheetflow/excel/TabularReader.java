package com.sheetflow.excel;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.*;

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
            try{FlowFormula.evaluate(book,true);}
            catch(RuntimeException e){
                // During inspection ordinary cells remain usable, but never trust formula caches.
                if(!preview)throw e;
            }
        }catch(IOException|RuntimeException e){close();throw e;}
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
