package com.company.confirmation.excel;

import java.io.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.*;
import org.apache.poi.xssf.usermodel.*;
import org.jxls.expression.ExpressionEvaluator;
import org.jxls.transform.poi.JxlsPoiTemplateFillerBuilder;

/** Finance dialect: area + disjoint single-row each/if bands. Never evaluate user JEXL. */
public final class JxlsTemplate {
    private JxlsTemplate() {}
    static final String MODE="JXLS_3";
    private static final Set<String> FIELDS=Set.of("summary.shippedAmount","summary.unshippedAmount","letter.cutoffYmd","letter.cutoffExcel",
            "c.uninvoicedAmount","c.model","l.debit","l.credit","l.runningBalance","l.note","l.postingDate","entity.code","entity.name","customer.code","customer.name","letter.letterNo","letter.batchNo","letter.cutoffDate","letter.cutoffDateCn","summary.totalBalance","summary.ledgerNetAmount","summary.contractCount","summary.ledgerCount","c.contractNo","c.contractAmount","c.receivedAmount","c.receivableBalance","c.invoicedAmount","c.shipDate","l.glAccount","l.contractRef","l.amount","l.docDate","l.text");
    private static final Set<String> REQUIRED=Set.of("customer.name","summary.totalBalance");
    private static final Pattern EXPR=Pattern.compile("\\$\\{([^{}]+)}"), CMD=Pattern.compile("jx:(area|each|if)\\(([^()]*)\\)"), ATTR=Pattern.compile("\\G\\s*([a-zA-Z]+)=\"([^\"\\r\\n]*)\"\\s*"), SUM=Pattern.compile("SUM\\(([A-Z]{1,2}[1-9][0-9]{0,3})(?::([A-Z]{1,2}[1-9][0-9]{0,3}))?\\)",Pattern.CASE_INSENSITIVE);
    static boolean supportedFormula(String formula) { return SUM.matcher(formula).matches(); }
    public record Hit(String key,String cell){}
    public record Report(List<String> sheets,List<Hit> hits,List<Hit> commands,List<String> missing,List<String> errors){public boolean isValid(){return missing.isEmpty()&&errors.isEmpty();}}
    private record Plan(Report report,Map<String,CellRangeAddress> areas,Map<String,List<Band>> bands,Map<String,CellRangeAddress> print,Map<String, Map<CellAddress,String>> bindings){}
    private record Band(String collection,CellRangeAddress rect){}
    private static Plan scan(byte[] bytes)throws IOException{
        List<String> sheets=new ArrayList<>(), errors=new ArrayList<>();List<Hit> hits=new ArrayList<>(), commands=new ArrayList<>();Map<String,CellRangeAddress> areas=new HashMap<>(), print=new HashMap<>();Map<String,List<Band>> bands=new HashMap<>();
        Map<String, Map<CellAddress,String>> bindings = new HashMap<>();
        try(var w=ExcelWorkbook.openJxls(new ByteArrayInputStream(bytes))){
            for(var name:w.getAllNames())if(!"_xlnm.Print_Area".equalsIgnoreCase(name.getNameName()))errors.add("仅支持单矩形打印区域，不支持其他定义名称");
            for(var sheet:w){String sn=sheet.getSheetName();sheets.add(sn);bindings.put(sn,new HashMap<>());List<Band> bs=new ArrayList<>();bands.put(sn,bs);
                String pa=w.getPrintArea(w.getSheetIndex(sheet));if(pa!=null){String rect=pa.substring(pa.lastIndexOf('!')+1).replace("$","");if(pa.contains(",")||!rect.matches("[A-Z]{1,2}[1-9][0-9]{0,3}:[A-Z]{1,2}[1-9][0-9]{0,3}"))errors.add(sn+"：仅支持单矩形打印区域");else print.put(sn,CellRangeAddress.valueOf(rect));}
                for(var ent:sheet.getCellComments().entrySet()){
                    var at=ent.getKey();String pos=sn+"!"+at;String note=ent.getValue().getString().getString().strip();
                    for(String line:note.split("\\R")){Matcher cm=CMD.matcher(line.strip());if(!cm.matches()){errors.add(pos+"：批注仅允许受支持的 jx 命令");continue;}String op=cm.group(1);String args=cm.group(2);Matcher ma=ATTR.matcher(args);Map<String,String> a=new HashMap<>();int end=0;while(ma.find()){if(a.put(ma.group(1),ma.group(2))!=null)break;end=ma.end();}Set<String> keys=switch(op){case "area"->Set.of("lastCell");case "each"->Set.of("lastCell","items","var");default->Set.of("lastCell","condition");};
                        if(end!=args.length()||!a.keySet().equals(keys)||!a.get("lastCell").matches("[A-Z]{1,2}[1-9][0-9]{0,3}")){errors.add(pos+"：命令参数或 lastCell 无效");continue;}var last=new CellAddress(a.get("lastCell"));if(last.getRow()<at.getRow()||last.getColumn()<at.getColumn()||last.getColumn()>=64||last.getRow()>sheet.getLastRowNum()){errors.add(pos+"：区域边界无效");continue;}var rect=new CellRangeAddress(at.getRow(),last.getRow(),at.getColumn(),last.getColumn());commands.add(new Hit(op+" "+rect.formatAsString(),pos));
                        if(op.equals("area")){if(areas.put(sn,rect)!=null||at.getRow()!=0||at.getColumn()!=0)errors.add(pos+"：每张表仅支持一个从 A1 开始的区域");}
                        else {String collection=op.equals("each")?a.get("items"):a.get("condition");if(rect.getFirstRow()!=rect.getLastRow()||bs.stream().anyMatch(b->b.rect.getFirstRow()==at.getRow())||!(op.equals("each")?(Set.of("contracts","equipment").contains(collection)&&"c".equals(a.get("var"))||Set.of("ledgers","postings").contains(collection)&&"l".equals(a.get("var"))):Set.of("hasContracts","hasLedgers").contains(collection)))errors.add(pos+"：仅支持独立单行 each/if 和约定集合、变量或条件");else bs.add(new Band(collection,rect));}
                    }
                }
                var root=areas.get(sn);if(root==null){errors.add(sn+"：请在 A1 设置工作表范围");continue;}for(Band b:bs)if(!root.containsRow(b.rect.getLastRow())||!root.containsColumn(b.rect.getLastColumn()))errors.add(sn+"：明细超出 area");
                for(Row r:sheet)for(Cell c:r){if(c.getCellType()==CellType.BLANK)continue;String pos=sn+"!"+c.getAddress();if(!root.isInRange(c)){errors.add(pos+"：单元格不在 area 内");continue;}if(c.getCellType()==CellType.FORMULA&&!supportedFormula(c.getCellFormula()))errors.add(pos+"：暂仅支持本表 SUM 引用");if(c.getCellType()!=CellType.STRING)continue;String s=c.getStringCellValue();Matcher m=EXPR.matcher(s);while(m.find()){String key=m.group(1);hits.add(new Hit(key,pos));if(m.group().equals(s))bindings.get(sn).put(c.getAddress(),key);if(!FIELDS.contains(key))errors.add(pos+"：未知或未确认的字段/表达式 "+key);else if((key.startsWith("c.")||key.startsWith("l."))&&bs.stream().noneMatch(b->b.rect.isInRange(c)&&accepts(b.collection,key)))errors.add(pos+"：请先在本行首格设置对应的明细类型和结束位置");}if(EXPR.matcher(s).replaceAll("").contains("${")||s.contains("{{"))errors.add(pos+"：字段格式不正确，请参考标准模板的标注");}
            }
        }var missing=REQUIRED.stream().filter(k->hits.stream().noneMatch(h->h.key.equals(k))).sorted().toList();return new Plan(new Report(sheets,hits,commands,missing,errors),areas,bands,print,bindings);
    }
    private static boolean accepts(String collection, String key) {
        return switch (collection) {
            case "contracts" -> key.startsWith("c.") && !key.equals("c.uninvoicedAmount");
            case "equipment" -> key.startsWith("c.");
            case "ledgers" -> Set.of("l.glAccount","l.contractRef","l.amount","l.docDate","l.text").contains(key);
            case "postings" -> key.startsWith("l.");
            default -> false;
        };
    }
    // A non-reflective map reader replaces the general-purpose expression evaluator, including command conditions.
    private record Lookup(String expression) implements ExpressionEvaluator {
        public String getExpression(){return expression;}
        public Object evaluate(Map<String,Object> data){return evaluate(expression,data);}
        public Object evaluate(String key,Map<String,Object> data){if(Set.of("equipment","postings","contracts","ledgers","hasContracts","hasLedgers").contains(key))return data.get(key);if(!FIELDS.contains(key))throw new IllegalArgumentException("不支持的表达式");int p=key.indexOf('.');if(!(data.get(key.substring(0,p)) instanceof Map<?,?> map))throw new IllegalArgumentException("字段不在对应明细区域");return map.get(key.substring(p+1));}
    }
    public static Report validate(byte[] bytes)throws IOException{var p=scan(bytes);if(p.report.isValid()) for(int n:new int[]{0,3})try{fill(bytes,p,demo(n));}catch(Exception ex){p.report.errors.add("合成试渲染失败（"+n+" 行）：请核对区域、公式和明细行");break;}return p.report;}
    public static byte[] preview(byte[] bytes,int n)throws IOException{if(n<0||n>3)throw new IOException("样张行数无效");return checked(bytes,demo(n));}
    private static byte[] checked(byte[] bytes,Map<String,Object> data)throws IOException{var p=scan(bytes);if(!p.report.isValid())throw new IOException("模板未通过校验："+p.report.missing+" "+p.report.errors.stream().limit(2).toList());return fill(bytes,p,data);}
    private static int delta(Band b,Map<String,Object> data){Object value=data.get(b.collection);return value instanceof List<?> list?list.size()-1:Boolean.TRUE.equals(value)?0:-1;}
    private static byte[] fill(byte[] bytes,Plan p,Map<String,Object> data)throws IOException{
        long cellCount=0;for(var e:p.areas.entrySet()){var r=e.getValue();int rows=r.getLastRow()+1+p.bands.get(e.getKey()).stream().mapToInt(b->delta(b,data)).sum();cellCount+=(long)rows*(r.getLastColumn()+1);if(rows>20000||cellCount>120000)throw new IOException("明细展开超过内测上限");}
        try{byte[] rendered=JxlsPoiTemplateFillerBuilder.newInstance().withTemplate(new ByteArrayInputStream(bytes)).withExpressionEvaluatorFactory(Lookup::new).withExceptionThrower().withRecalculateFormulasBeforeSaving(true).withRecalculateFormulasOnOpening(true).buildAndFill(new HashMap<>(data));
            try(var w=new XSSFWorkbook(new ByteArrayInputStream(rendered));var out=new ByteArrayOutputStream()){
                for(Sheet sh:w){String sn=sh.getSheetName();var pr=p.print.get(sn);if(pr!=null){var bs=p.bands.get(sn);int first=pr.getFirstRow()+bs.stream().filter(b->b.rect.getFirstRow()<pr.getFirstRow()).mapToInt(b->delta(b,data)).sum();int last=pr.getLastRow()+bs.stream().filter(b->b.rect.getFirstRow()<=pr.getLastRow()).mapToInt(b->delta(b,data)).sum();w.setPrintArea(w.getSheetIndex(sh),pr.getFirstColumn(),pr.getLastColumn(),first,Math.max(first,last));}
                    sh.getFooter().setCenter(sh.getFooter().getCenter()+" · 内测样张，不得发函");for(Row r:sh)for(Cell c:r){if(c.getCellType()==CellType.FORMULA)exactSum(sh,(XSSFCell)c);if(c.getCellType()==CellType.ERROR || c.getCellType()==CellType.FORMULA && c.getCachedFormulaResultType()==CellType.ERROR)throw new IOException(sn+"!"+c.getAddress()+"：公式计算失败");if(c.getCellType()==CellType.STRING&&c.getStringCellValue().contains("${"))throw new IOException(sn+"!"+c.getAddress()+"：有未替换字段");}
                    var cells = p.bindings.get(sn);
                    var bands = p.bands.get(sn);
                    java.util.function.IntUnaryOperator shifted = row -> row + bands.stream()
                            .filter(b -> b.rect.getFirstRow() < row).mapToInt(b -> delta(b,data)).sum();
                    for (var band : bands) {
                        if (!List.of("equipment","postings").contains(band.collection)) continue;
                        Map<String,Integer> columns = new HashMap<>();
                        cells.forEach((at,key) -> { if (band.rect.isInRange(at)) columns.put(key, at.getColumn()); });
                        Integer totalRow = cells.entrySet().stream()
                                .filter(e -> e.getValue().equals("summary.ledgerNetAmount")
                                        && Objects.equals(e.getKey().getColumn(), columns.get("l.runningBalance"))
                                        && e.getKey().getRow() == band.rect.getLastRow()+1)
                                .map(e -> shifted.applyAsInt(e.getKey().getRow())).findFirst().orElse(null);
                        LetterFormulas.detail(sh, shifted.applyAsInt(band.rect.getFirstRow()), columns,
                                (List<?>) data.get(band.collection), band.collection.equals("postings"), totalRow);
                    }
                    if (bands.isEmpty()) LetterFormulas.cover(sh, cells);
                }w.setForceFormulaRecalculation(true);w.write(out);return out.toByteArray();}
        }catch(RuntimeException ex){throw new IOException("模板生成失败，请检查区域与公式",ex);}
    }
    // POI evaluates numeric sums in binary floating point. Preserve JXLS's formula but
    // store the exact decimal cache for direct references to monetary constants.
    private static void exactSum(Sheet sheet,XSSFCell formula)throws IOException {
        var m=SUM.matcher(formula.getCellFormula());if(!m.matches())return;
        var range=CellRangeAddress.valueOf(m.group(1)+":"+(m.group(2)==null?m.group(1):m.group(2)));
        if(range.getNumberOfCells()>120000)throw new IOException("汇总范围过大");BigDecimal total=BigDecimal.ZERO;
        for(var addr:range){Row r=sheet.getRow(addr.getRow());Cell c=r==null?null:r.getCell(addr.getColumn());if(c==null)continue;if(c.getCellType()==CellType.FORMULA)return;if(c.getCellType()==CellType.NUMERIC)total=total.add(new BigDecimal(((XSSFCell)c).getRawValue()));}
        if (!fitsExcelPrecision(total)) {
            throw new PrecisionException(sheet.getSheetName() + "!" + formula.getAddress() + " 的公式合计超过 Excel 的 15 位有效数字精度");
        }
        formula.getCTCell().setV(total.toPlainString());
    }

    static boolean fitsExcelPrecision(BigDecimal amount) {
        return amount.stripTrailingZeros().precision() <= 15;
    }

    public static final class PrecisionException extends IOException {
        private PrecisionException(String message) { super(message); }
        private PrecisionException(String message, Throwable cause) { super(message, cause); }
    }

    static byte[] letter(byte[] bytes, ExcelEngine.Letter letter, String code, String name, String batch, LocalDate date) throws IOException {
        try {
            return checked(bytes, context(letter, code, name, batch, date));
        } catch (PrecisionException e) {
            throw new PrecisionException("函组「" + letter.group() + "」：" + e.getMessage(), e);
        }
    }

    private static Map<String, Object> context(ExcelEngine.Letter letter, String code, String name, String batch,
                                               LocalDate date) throws PrecisionException {
        List<Map<String, Object>> contracts = new ArrayList<>();
        for (var line : letter.arLines()) {
            contracts.add(map("contractNo", line.contract(), "contractAmount", line.amount(),
                    "receivedAmount", line.received(), "receivableBalance", line.balance(),
                    "invoicedAmount", line.invoiced(), "shipDate", line.shipDate(), "model", line.model()));
        }
        List<Map<String, Object>> ledgers = new ArrayList<>();
        for (var line : letter.ledgerLines()) {
            ledgers.add(map("contractRef", line.contract(), "amount", line.amount(), "glAccount", line.account(),
                    "docDate", line.date(), "text", line.text()));
        }
        var equipment = new ArrayList<Map<String,Object>>();
        for (var c : LetterLayout.equipment(letter)) {
            var invoiced = c.invoiced() == null ? BigDecimal.ZERO : c.invoiced();
            equipment.add(map("contractNo", c.contract(), "model", c.model(), "contractAmount", c.amount(),
                    "receivedAmount", c.received(), "receivableBalance", c.balance(), "invoicedAmount", invoiced,
                    "uninvoicedAmount", c.amount().subtract(invoiced), "shipDate", c.shipDate()));
        }
        var postings = new ArrayList<Map<String,Object>>();
        for (var line : LetterLayout.postings(letter)) {
            var src = line.source();
            String day = src == null ? null : src.date();
            postings.add(map("debit", line.debit(), "credit", line.credit(), "runningBalance", line.balance(),
                    "text", line.text(), "note", line.note(), "subtotal", line.subtotal(),
                    "postingDate", day == null ? null : DateUtil.getExcelDate(LocalDate.parse(day)),
                    "docDate", day, "glAccount", src == null ? null : src.account(),
                    "contractRef", src == null ? null : src.contract(), "amount", src == null ? null : src.amount()));
        }
        var shipped = LetterLayout.shipped(letter);
        return map("entity", map("code", code, "name", name),
                "customer", map("code", letter.customer(), "name", letter.name()),
                "letter", map("letterNo", LetterLayout.number(code,date,letter.group()), "batchNo", batch, "cutoffDate", date.toString(),
                        "cutoffYmd", date.format(DateTimeFormatter.ofPattern("yyyy.MM.dd")),
                        "cutoffExcel", DateUtil.getExcelDate(date), "cutoffDateCn", date.format(DateTimeFormatter.ofPattern("yyyy年MM月dd日"))),
                "summary", map("totalBalance", letter.balance(), "ledgerNetAmount", letter.ledgerNet(),
                        "shippedAmount", shipped, "unshippedAmount", letter.balance().subtract(shipped),
                        "contractCount", contracts.stream().map(contract -> contract.get("contractNo")).distinct().count(),
                        "ledgerCount", ledgers.size()),
                "equipment", equipment, "postings", postings, "contracts", List.copyOf(contracts), "ledgers", List.copyOf(ledgers),
                "hasContracts", !contracts.isEmpty(), "hasLedgers", !ledgers.isEmpty());
    }

    private static Map<String, Object> map(Object... pairs) throws PrecisionException {
        Map<String, Object> result = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            String key = (String) pairs[i];
            Object value = pairs[i + 1];
            if (value instanceof BigDecimal amount && !fitsExcelPrecision(amount)) {
                String label = switch (key) {
                    case "totalBalance" -> "底稿余额合计";
                    case "ledgerNetAmount" -> "流水净额";
                    default -> key;
                };
                throw new PrecisionException(label + "超过 Excel 的 15 位有效数字精度");
            }
            result.put(key, value);
        }
        return Collections.unmodifiableMap(result);
    }
    private static Map<String, Object> demo(int rows) throws PrecisionException {
        var contracts = new ArrayList<ExcelEngine.ArLine>();
        var ledgers = new ArrayList<ExcelEngine.LedgerLine>();
        var total = BigDecimal.ZERO;
        for (int i = 1; i <= rows; i++) {
            String contract = "HT-2026-00" + i;
            var amount = new BigDecimal(switch (i) { case 1 -> "128000.50"; case 2 -> "56000.00"; default -> "32500.00"; });
            var received = new BigDecimal(switch (i) { case 1 -> "48000.00"; case 2 -> "18000.00"; default -> "7500.00"; });
            var balance = amount.subtract(received);
            total = total.add(balance);
            var date = "2026-10-" + (10 + 5 * i);
            contracts.add(new ExcelEngine.ArLine(i, contract, amount, received, balance, i == 2 ? received : amount, i == 2 ? null : date, "示例销区", "设备 0"+i));
            ledgers.add(new ExcelEngine.LedgerLine(i, i == 2 ? "HT-2026-001" : contract,
                    i == 1 && rows > 1 ? balance.add(new BigDecimal("56000.00")) : i == 2 ? new BigDecimal("-18000.00") : balance,
                    "001122", date, i == 2 ? "收回设备款" : "设备销售 · 全电普票", i == 2 ? "ZR" : "RV", "DEMO"+i, false));
        }
        var letter = new ExcelEngine.Letter("01", "00001234", "合成客户甲", total, false, rows, total, contracts, ledgers, true);
        return context(letter, "0004", "示例设备有限公司", "DEMO-20261031-01", LocalDate.of(2026, 10, 31));
    }
}
