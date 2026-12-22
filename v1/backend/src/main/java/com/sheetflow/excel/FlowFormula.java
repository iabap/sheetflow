package com.sheetflow.excel;

import java.io.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.*;
import org.apache.poi.ss.formula.WorkbookEvaluator;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** Excel's local calculation subset. Never trust cached input or run a macro, link or user function. */
final class FlowFormula implements Closeable {
    private static final Set<String> FUNCTIONS=new HashSet<>(WorkbookEvaluator.getSupportedFunctionNames());
    private static final Set<String> BLOCKED=Set.of("INDIRECT","OFFSET","HYPERLINK","WEBSERVICE","RTD","CELL","INFO","RAND","RANDBETWEEN","NOW");
    static List<String> functions(){
        return FUNCTIONS.stream().filter(f->!BLOCKED.contains(f)).sorted().toList();
    }
    private static final Pattern CALL=Pattern.compile("([\\p{L}\\d_.]+)\\s*\\(");
    private static final Pattern STRING=Pattern.compile("\"(?:[^\"\\r\\n]|\"\")*\"");
    // A bracket in an Excel string is literal text, including after an escaped quote.
    private static final Pattern TERMS=Pattern.compile(STRING.pattern()+"|\\[([^\\[\\]]+)]");
    private static final Pattern AREA=Pattern.compile("(?i)([A-Z]+)(\\d*):([A-Z]+)(\\d*)|([0-9]+):([0-9]+)");
    static boolean allowed(String expression){
        if(expression==null||expression.isBlank()||expression.length()>2048)return false;
        String code=STRING.matcher(expression).replaceAll("0");
        if(code.matches("(?s).*[\\[\\]|{}\"\\\\\\p{Cc}].*"))return false;
        var calls=CALL.matcher(code);
        while(calls.find()){
            String fn=calls.group(1).toUpperCase(Locale.ROOT);
            if(fn.startsWith("_XLFN."))fn=fn.substring(6);
            if(!FUNCTIONS.contains(fn)||BLOCKED.contains(fn))return false;
        }
        var area=AREA.matcher(code.replace("$","").replace(" ",""));
        while(area.find()){
            if(area.group(1)==null||area.group(2).isEmpty()||area.group(4).isEmpty())return false;
            try{
                long width=Math.abs((long)CellReference.convertColStringToIndex(area.group(1))-CellReference.convertColStringToIndex(area.group(3)))+1;
                long height=Math.abs((long)Integer.parseInt(area.group(2))-Integer.parseInt(area.group(4)))+1;
                if(width*height>300000)return false;
            }catch(RuntimeException ex){return false;}
        }
        return true;
    }

    static void evaluate(Workbook book,boolean replace){
        List<Cell> cells=new ArrayList<>();
        for(var sheet:book)for(var row:sheet)for(var cell:row)if(cell.getCellType()==CellType.FORMULA){
            if(!allowed(cell.getCellFormula()))throw new IllegalArgumentException(location(cell)+" 公式不支持，请改用本地函数或粘贴为值");
            cells.add(cell);
        }
        if(cells.isEmpty())return;
        var evaluator=book.getCreationHelper().createFormulaEvaluator();
        for(var cell:cells){
            CellType type;
            try{type=evaluator.evaluateFormulaCell(cell);}
            catch(RuntimeException|StackOverflowError ex){throw new IllegalArgumentException(location(cell)+" 无法计算，请检查函数或引用范围");}
            if(type==CellType.ERROR)throw new IllegalArgumentException(location(cell)+" 公式计算错误 "+FormulaError.forInt(cell.getErrorCellValue()).getString());
        }
        if(replace)for(var cell:cells){
            // HSSF removeFormula() can reset a BIFF record to column zero.
            if(book instanceof XSSFWorkbook)cell.removeFormula();
            else evaluator.evaluateInCell(cell);
        }
    }
    private static String location(Cell c){return c.getSheet().getSheetName()+"!"+c.getAddress();}

    private final XSSFWorkbook book;
    private final Map<String,Cell> inputs=new LinkedHashMap<>();
    private final Cell result;
    private final FormulaEvaluator evaluator;
    FlowFormula(List<String> fields,String raw) throws IOException {
        if(raw==null||raw.isBlank()||raw.length()>2048)throw new IllegalArgumentException("请输入本行公式");
        String expression=raw.strip().replaceFirst("^=","");
        String literal=TERMS.matcher(expression).replaceAll("0");
        if(Pattern.compile("(?i)(?<![A-Z0-9_.])[$]?[A-Z]{1,3}[$]?[0-9]+(?![A-Z0-9_(])").matcher(literal).find())
            throw new IllegalArgumentException("请用 [列名] 代替本行公式中的单元格坐标");
        var columns=new LinkedHashMap<String,Integer>();
        var terms=TERMS.matcher(expression);
        var rewritten=new StringBuilder();
        int reference=0;
        while(terms.find())if(terms.group(1)!=null){
            String name=terms.group(1);
            reference++;
            if(!fields.contains(name))throw new IllegalArgumentException("公式找不到列「"+name+"」（第 "+reference+" 个列引用）");
            int col=columns.computeIfAbsent(name,k->columns.size());
            terms.appendReplacement(rewritten,CellReference.convertNumToColString(col)+"1");
        }
        String formula=terms.appendTail(rewritten).toString();
        if(!allowed(formula)||columns.isEmpty()||formula.contains("!")||formula.contains(":"))
            throw new IllegalArgumentException("请用 [列名] 编写本行公式，如 ROUND([单价]*[数量],2)");
        book=new XSSFWorkbook();
        try{
            Row row=book.createSheet().createRow(0);
            columns.forEach((k,v)->inputs.put(k,row.createCell(v)));
            result=row.createCell(columns.size());
            result.setCellFormula(formula);
            evaluator=book.getCreationHelper().createFormulaEvaluator();
        }catch(RuntimeException ex){book.close();throw new IllegalArgumentException("公式无效，请检查括号、列名和函数");}
    }
    Object calculate(Map<String,Object> values,int index){
        inputs.forEach((field,cell)->FlowEngine.writeValue(cell,values.get(field)));
        evaluator.clearAllCachedResultValues();
        CellValue v;
        try{v=evaluator.evaluate(result);}
        catch(RuntimeException ex){throw new IllegalArgumentException("第 "+index+" 条数据无法计算，请检查公式");}
        return switch(v.getCellType()){
            case NUMERIC -> BigDecimal.valueOf(v.getNumberValue());
            case STRING -> v.getStringValue();
            case BOOLEAN -> Boolean.toString(v.getBooleanValue());
            default -> throw new IllegalArgumentException("第 "+index+" 条数据公式错误 "+v.formatAsString());
        };
    }
    public void close() throws IOException {book.close();}
}
