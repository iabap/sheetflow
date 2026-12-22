package com.sheetflow.excel;

import java.io.*;
import java.util.*;
import org.apache.poi.ss.usermodel.*;


/** Review the produced XLSX, independently of the processing-stage audit. */
public final class RenderReview {
    private RenderReview(){}
    private static final int LIMIT=100;
    public record Region(String sheet,int firstRow,int endRow,List<Integer> subtotals,int totalRow){}
    public record Issue(String sheet,String cell,String reason){}
    public record Analysis(List<Region> candidates,int formulaCount,int issueCount,List<Issue> issues){}
    public record Difference(String sheet,String cell,String kind,String expected,String actual){}
    public record Comparison(boolean valuesMatch,int differences,List<Difference> examples,boolean truncated){}
    private static String label(Row row){
        for(var c:row)if(c.getCellType()==CellType.STRING){
            var t=c.getStringCellValue().replaceAll("[\\s　：:]","");
            if(t.endsWith("小计"))return "subtotal";
            if(t.equals("合计")||t.equals("总计"))return "total";
        }
        return "";
    }
    public static Analysis analyze(byte[] data)throws IOException{
        try(var book=ExcelWorkbook.openData(data)){
            var bands=new ArrayList<Region>();
            var issues=new ArrayList<Issue>();
            int formulas=0,count=0;
            for(var sheet:book){
                int header=-1,best=2;
                var subs=new ArrayList<Integer>();
                for(var row:sheet){
                    int r=row.getRowNum();
                    int streak=0,longest=0,previous=-2;
                    var kind=label(row);
                    for(var c:row){
                        if(c.getCellType()==CellType.STRING&&!c.getStringCellValue().isBlank()){
                            streak=c.getColumnIndex()==previous+1?streak+1:1;
                            previous=c.getColumnIndex();
                            longest=Math.max(longest,streak);
                        }
                        if(c.getCellType()!=CellType.FORMULA)continue;
                        formulas++;
                        String f=c.getCellFormula().replace("$","").toUpperCase(Locale.ROOT);
                        String reason=null;
                        if(f.contains("#REF!")||c.getCachedFormulaResultType()==CellType.ERROR)reason="公式引用或结果错误";
                        else if(kind.equals("total")&&header>=0){
                            var range=java.util.regex.Pattern.compile("SUM\\(([A-Z]+)([0-9]+):\\1([0-9]+)\\)").matcher(f);
                            if(range.matches()&&Integer.parseInt(range.group(2))==header+2&&Integer.parseInt(range.group(3))<r)
                                reason="合计范围未覆盖末行，请核对是否漏算";
                        }
                        if(reason!=null){
                            count++;
                            if(issues.size()<LIMIT)issues.add(new Issue(sheet.getSheetName(),c.getAddress().formatAsString(),reason));
                        }
                    }
                    if(kind.equals("total")){
                        if(header>=0&&r>header+1)bands.add(new Region(sheet.getSheetName(),header+2,r,List.copyOf(subs),r+1));
                        header=-1;best=2;subs.clear();
                    }else if(kind.equals("subtotal"))subs.add(r+1);
                    else if(longest>best){header=r;best=longest;subs.clear();}
                }
            }
            return new Analysis(bands,formulas,count,issues);
        }
    }
    private static String value(Cell c){
        if(c==null)return "";
        var type=c.getCellType()==CellType.FORMULA?c.getCachedFormulaResultType():c.getCellType();
        return switch(type){
            case NUMERIC -> "数值 "+java.math.BigDecimal.valueOf(c.getNumericCellValue()).stripTrailingZeros().toPlainString();
            case STRING -> c.getStringCellValue().isEmpty()?"":"文本 "+c.getStringCellValue();
            case BOOLEAN -> "布尔 "+c.getBooleanCellValue();
            case ERROR -> "错误 "+c.getErrorCellValue();
            default -> "";
        };
    }
    private static String clip(String s){return s.length()<=160?s:s.substring(0,160)+"…";}
    public static Comparison compare(byte[] output,byte[] reference)throws IOException{
        try(var actual=ExcelWorkbook.openData(output);var expected=ExcelWorkbook.openData(reference)){
            var names=new LinkedHashSet<String>();
            for(var book:List.of(expected,actual))for(var sheet:book)names.add(sheet.getSheetName());
            var examples=new ArrayList<Difference>();
            int count=0;
            for(var name:names){
                var a=actual.getSheet(name);
                var e=expected.getSheet(name);
                if(a==null||e==null){
                    count++;
                    if(examples.size()<LIMIT)examples.add(new Difference(name,"","sheet",e==null?"":"存在",a==null?"":"存在"));
                    continue;
                }
                for(int i=0;i<=Math.max(a.getLastRowNum(),e.getLastRowNum());i++){
                    Row ar=a.getRow(i),er=e.getRow(i);
                    var cols=new TreeSet<Integer>();
                    if(ar!=null)for(var c:ar)cols.add(c.getColumnIndex());
                    if(er!=null)for(var c:er)cols.add(c.getColumnIndex());
                    for(int col:cols){
                        String x=value(ar==null?null:ar.getCell(col)),y=value(er==null?null:er.getCell(col));
                        if(x.equals(y))continue;
                        count++;
                        if(examples.size()<LIMIT)examples.add(new Difference(name,new org.apache.poi.ss.util.CellAddress(i,col).formatAsString(),"value",clip(y),clip(x)));
                    }
                }
            }
            return new Comparison(count==0,count,examples,count>LIMIT);
        }
    }
    public static WorkbookView preview(byte[] data)throws IOException{
        try(var book=ExcelWorkbook.openData(data)){return WorkbookView.read(book,false);}
    }
}
