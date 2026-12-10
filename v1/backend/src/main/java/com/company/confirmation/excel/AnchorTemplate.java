package com.company.confirmation.excel;

import java.io.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.*;

/** M1 workbook dialect: ordinary local formulas and explicitly marked template cells. */
public final class AnchorTemplate {
    private AnchorTemplate() {}
    private static final Pattern TOKEN = Pattern.compile("\\{\\{([A-Z0-9_.]+)}}");
    private static final Pattern SUM = Pattern.compile("(?i)SUM\\((\\$?[A-Z]{1,3}\\$?)([1-9][0-9]{0,4}):(\\$?[A-Z]{1,3}\\$?)([1-9][0-9]{0,4})\\)");
    private static final Set<String> KEYS = Set.of("ENTITY_NAME","LETTER_NO","CUTOFF_DATE","CUTOFF_DATE_CN","CUSTOMER_CODE","CUSTOMER_NAME","TOTAL_BALANCE","LEDGER_NET_AMOUNT","CONTRACT.CONTRACT_NO","CONTRACT.CONTRACT_AMOUNT","CONTRACT.RECEIVED_AMOUNT","CONTRACT.RECEIVABLE_BALANCE","CONTRACT.INVOICED_AMOUNT","CONTRACT.SHIP_DATE","LEDGER.CONTRACT_REF","LEDGER.GL_ACCOUNT","LEDGER.AMOUNT","LEDGER.TEXT","LEDGER.DOC_DATE");
    private static final List<String> REQUIRED = List.of("CUSTOMER_NAME", "TOTAL_BALANCE");
    public record Hit(String key, String cell) {}
    public record Check(List<String> sheets, List<Hit> hits, List<String> missing, List<String> errors) {
        public boolean isValid() { return missing.isEmpty() && errors.isEmpty(); }
    }
    public static Check validate(byte[] bytes) throws IOException {
        try (var book = open(bytes)) { return scan(book); }
    }
    private static XSSFWorkbook open(byte[] bytes) throws IOException {
        return ExcelWorkbook.open(new ByteArrayInputStream(bytes), "内测母版", true);
    }
    private static Check scan(XSSFWorkbook book) {
        List<String> sheets=new ArrayList<>(), errors=new ArrayList<>(); List<Hit> hits=new ArrayList<>();
        Set<String> found=new HashSet<>();
        for (var name : book.getAllNames()) {
            if (!"_xlnm.Print_Area".equalsIgnoreCase(name.getNameName()) || name.getRefersToFormula()==null || !name.getRefersToFormula().matches("(?:'[^']+'|[\\p{L}0-9_]+)!\\$?[A-Za-z]+\\$?[0-9]+:\\$?[A-Za-z]+\\$?[0-9]+")) errors.add("暂仅支持单矩形打印区域，不支持其他定义名称");
        }
        for (Sheet s : book) {
            sheets.add(s.getSheetName());
            for (Row r : s) {
                Set<String> groups=new HashSet<>(); boolean formula=false;
                for (Cell c : r) {
                    String addr=s.getSheetName()+"!"+c.getAddress();
                    if (c.getCellType()==CellType.FORMULA) {
                        formula=true; String f=c.getCellFormula();
                        if (!SUM.matcher(f).matches() && !f.matches("(?:\\$?[A-Z]{1,3}\\$?[1-9][0-9]{0,4}|[0-9]+(?:\\.[0-9]+)?)(?:[+*/-](?:\\$?[A-Z]{1,3}\\$?[1-9][0-9]{0,4}|[0-9]+(?:\\.[0-9]+)?))*")) errors.add(addr+"：暂不支持此公式，仅限本表基本运算和单区域 SUM");
                        continue;
                    }
                    if (c.getCellType()!=CellType.STRING) continue;
                    String text=c.getStringCellValue(); Matcher m=TOKEN.matcher(text);
                    while(m.find()) {
                        String key=m.group(1); hits.add(new Hit(key,addr)); found.add(key);
                        if (!KEYS.contains(key)) errors.add(addr+"：未知或尚无已确认数据来源的锚点 "+key);
                        if (key.contains(".")) groups.add(key.substring(0,key.indexOf('.')));
                    }
                    String rest=TOKEN.matcher(text).replaceAll("");
                    if(rest.contains("{{") || rest.contains("}}")) errors.add(addr+"：锚点拼写或括号不完整");
                }
                if(groups.size()>1 || !groups.isEmpty() && formula) errors.add(s.getSheetName()+"!"+(r.getRowNum()+1)+"：一行只能有一种明细，汇总公式请放在模板行下方");
                if(!groups.isEmpty()) for(var merge:s.getMergedRegions()) if(merge.getFirstRow()<=r.getRowNum() && merge.getLastRow()>=r.getRowNum() && merge.getFirstRow()!=merge.getLastRow()) errors.add(s.getSheetName()+"!"+merge.formatAsString()+"：跨明细原型行的纵向合并不支持");
            }
        }
        return new Check(sheets,hits,REQUIRED.stream().filter(k->!found.contains(k)).toList(),errors);
    }
    public static byte[] preview(byte[] bytes) throws IOException {
        List<ExcelEngine.ArLine> ar=new ArrayList<>();
        for(int i=1;i<=3;i++) ar.add(new ExcelEngine.ArLine(i,"0000"+i,new BigDecimal("110.10"),new BigDecimal("10.00"),new BigDecimal("100.10"),null,""));
        var ledger=List.of(new ExcelEngine.LedgerLine(2,"00001",new BigDecimal("15.50"),"00001234","2026-10-01","合成记录"));
        var l=new ExcelEngine.Letter("01","00001234","合成客户甲",new BigDecimal("300.30"),false,1,new BigDecimal("15.50"),ar,ledger,true);
        return render(bytes,l,"合成示例主体",LocalDate.of(2026,10,31));
    }
    public static byte[] render(byte[] bytes, ExcelEngine.Letter l, String subject, LocalDate date) throws IOException {
        try(var book=open(bytes); var out=new ByteArrayOutputStream()) {
            Check result=scan(book); if(!result.isValid()) throw new IOException("母版未通过校验：缺少 "+result.missing()+"；"+result.errors().stream().limit(3).toList());
            Map<String,Object> scalar=Map.of("CUSTOMER_NAME",l.name(),"CUSTOMER_CODE",l.customer(),"ENTITY_NAME",subject,"LETTER_NO","内测样张-"+l.group(),"CUTOFF_DATE",date.toString(),"CUTOFF_DATE_CN",date.format(DateTimeFormatter.ofPattern("yyyy年MM月dd日")),"TOTAL_BALANCE",l.balance(),"LEDGER_NET_AMOUNT",l.ledgerNet());
            for(int i=0;i<book.getNumberOfSheets();i++) {
                var s=book.getSheetAt(i);
                // Work bottom-up so expanding one band does not invalidate remaining prototype coordinates.
                for(int n=s.getLastRowNum();n>=0;n--) {
                    var r=s.getRow(n); if(r==null) continue;
                    String group="";
                    for(Cell c:r) if(c.getCellType()==CellType.STRING) {String t=c.getStringCellValue(); if(t.contains("{{CONTRACT."))group="CONTRACT"; if(t.contains("{{LEDGER."))group="LEDGER";}
                    int count=switch(group){case "CONTRACT"->l.arLines().size(); case "LEDGER"->l.ledgerLines().size(); default->1;};
                    int delta=Math.max(0,count-1);
                    if(s.getLastRowNum()+delta>20000) throw new IOException("明细展开超出内测行数限制");
                    if(delta>0) expand(s,r,delta);
                    for(int j=0;j<=delta;j++) {
                        Map<String,Object> values=new HashMap<>(scalar);
                        if(count>0 && group.equals("CONTRACT")){var a=l.arLines().get(j); values.put("CONTRACT.CONTRACT_NO",a.contract()); values.put("CONTRACT.CONTRACT_AMOUNT",a.amount()); values.put("CONTRACT.RECEIVED_AMOUNT",a.received()); values.put("CONTRACT.RECEIVABLE_BALANCE",a.balance()); values.put("CONTRACT.INVOICED_AMOUNT",a.invoiced()); values.put("CONTRACT.SHIP_DATE",a.shipDate());}
                        if(count>0 && group.equals("LEDGER")){var a=l.ledgerLines().get(j); values.put("LEDGER.CONTRACT_REF",a.contract());values.put("LEDGER.GL_ACCOUNT",a.account());values.put("LEDGER.AMOUNT",a.amount());values.put("LEDGER.TEXT",a.text());values.put("LEDGER.DOC_DATE",a.date());}
                        for(Cell c:s.getRow(n+j)) fill((XSSFCell)c,values);
                    }
                }
                var footer=s.getFooter(); footer.setCenter(footer.getCenter()+"  内测样张 · 不得发函");
            }
            book.getCreationHelper().createFormulaEvaluator().evaluateAll();
            // POI's evaluator uses binary doubles. For direct numeric SUM ranges preserve
            // the exact decimal cache, without rounding or changing the formula itself.
            for(Sheet sheet:book) for(Row row:sheet) for(Cell cell:row) if(cell.getCellType()==CellType.FORMULA) {
                if(cell.getCachedFormulaResultType()==CellType.ERROR) throw new IOException("公式计算错误："+sheet.getSheetName()+"!"+cell.getAddress());
                Matcher sum=SUM.matcher(cell.getCellFormula()); if(!sum.matches()) continue;
                CellRangeAddress range=CellRangeAddress.valueOf(sum.group(1)+sum.group(2)+":"+sum.group(3)+sum.group(4));
                if((long)(range.getLastRow()-range.getFirstRow()+1)*(range.getLastColumn()-range.getFirstColumn()+1)>120000) throw new IOException("公式范围过大");
                BigDecimal exact=BigDecimal.ZERO; boolean allLiteral=true;
                for(var address:range) {Row rr=sheet.getRow(address.getRow()); Cell cc=rr==null?null:rr.getCell(address.getColumn());
                    if(cc==null) continue; if(cc.getCellType()==CellType.FORMULA){allLiteral=false;break;}
                    if(cc.getCellType()==CellType.NUMERIC) exact=exact.add(new BigDecimal(((XSSFCell)cc).getRawValue()));}
                if(allLiteral) ((XSSFCell)cell).getCTCell().setV(exact.toPlainString());
            }
            book.setForceFormulaRecalculation(true); book.write(out); return out.toByteArray();
        }
    }
    private static void expand(XSSFSheet sheet,XSSFRow proto,int delta) {
        int n=proto.getRowNum(), end=sheet.getLastRowNum();
        var merges=sheet.getMergedRegions().stream().filter(a->a.getFirstRow()==n && a.getLastRow()==n).toList();
        if(end>n) sheet.shiftRows(n+1,end,delta,true,false);
        var policy=new CellCopyPolicy.Builder().mergedRegions(false).build();
        for(int j=1;j<=delta;j++) {
            var dest=sheet.createRow(n+j); dest.copyRowFrom(proto,policy); dest.setHeight(proto.getHeight());
            for(var m:merges) sheet.addMergedRegion(new CellRangeAddress(n+j,n+j,m.getFirstColumn(),m.getLastColumn()));
        }
        for(Row below:sheet) if(below.getRowNum()>n+delta) for(Cell c:below) if(c.getCellType()==CellType.FORMULA){
            var m=SUM.matcher(c.getCellFormula());
            if(m.matches() && Integer.parseInt(m.group(4))==n+1 && Integer.parseInt(m.group(2))<=n+1) c.setCellFormula("SUM("+m.group(1)+m.group(2)+":"+m.group(3)+(n+delta+1)+")");
        }
    }
    private static void fill(XSSFCell cell, Map<String,Object> values) throws IOException {
        if(cell.getCellType()!=CellType.STRING) return;
        String text=cell.getStringCellValue(); Matcher m=TOKEN.matcher(text); if(!m.find()) return;
        if(m.start()==0 && m.end()==text.length()) {
            Object value=values.get(m.group(1));
            if(value instanceof BigDecimal d) {
                if(d.stripTrailingZeros().precision()>15) throw new IOException("金额超过 Excel 数值精度，拒绝生成："+cell.getAddress());
                cell.setCellType(CellType.NUMERIC);cell.getCTCell().setV(d.toPlainString());
            } else if(value==null) cell.setBlank(); else cell.setCellValue(value.toString());
        } else {cell.setCellValue(m.replaceAll(match->Matcher.quoteReplacement(Objects.toString(values.get(match.group(1)),""))));}
    }
}
