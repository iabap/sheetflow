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
    private static final Set<String> FIELDS=Set.of("entity.code","entity.name","customer.code","customer.name","letter.letterNo","letter.batchNo","letter.cutoffDate","letter.cutoffDateCn","summary.totalBalance","summary.ledgerNetAmount","summary.contractCount","summary.ledgerCount","c.contractNo","c.contractAmount","c.receivedAmount","c.receivableBalance","c.invoicedAmount","c.shipDate","l.glAccount","l.contractRef","l.amount","l.docDate","l.text");
    private static final Set<String> REQUIRED=Set.of("customer.name","summary.totalBalance");
    private static final Pattern EXPR=Pattern.compile("\\$\\{([^{}]+)}"), CMD=Pattern.compile("jx:(area|each|if)\\(([^()]*)\\)"), ATTR=Pattern.compile("\\G\\s*([a-zA-Z]+)=\"([^\"\\r\\n]*)\"\\s*"), SUM=Pattern.compile("SUM\\(([A-Z]{1,2}[1-9][0-9]{0,3})(?::([A-Z]{1,2}[1-9][0-9]{0,3}))?\\)",Pattern.CASE_INSENSITIVE);
    public record Hit(String key,String cell){}
    public record Report(List<String> sheets,List<Hit> hits,List<Hit> commands,List<String> missing,List<String> errors){public boolean isValid(){return missing.isEmpty()&&errors.isEmpty();}}
    private record Plan(Report report,Map<String,CellRangeAddress> areas,Map<String,List<Band>> bands,Map<String,CellRangeAddress> print){}
    private record Band(String collection,CellRangeAddress rect){}
    private static Plan scan(byte[] bytes)throws IOException{
        List<String> sheets=new ArrayList<>(), errors=new ArrayList<>();List<Hit> hits=new ArrayList<>(), commands=new ArrayList<>();Map<String,CellRangeAddress> areas=new HashMap<>(), print=new HashMap<>();Map<String,List<Band>> bands=new HashMap<>();
        try(var w=ExcelWorkbook.openJxls(new ByteArrayInputStream(bytes))){
            for(var name:w.getAllNames())if(!"_xlnm.Print_Area".equalsIgnoreCase(name.getNameName()))errors.add("仅支持单矩形打印区域，不支持其他定义名称");
            for(var sheet:w){String sn=sheet.getSheetName();sheets.add(sn);List<Band> bs=new ArrayList<>();bands.put(sn,bs);
                String pa=w.getPrintArea(w.getSheetIndex(sheet));if(pa!=null){String rect=pa.substring(pa.lastIndexOf('!')+1).replace("$","");if(pa.contains(",")||!rect.matches("[A-Z]{1,2}[1-9][0-9]{0,3}:[A-Z]{1,2}[1-9][0-9]{0,3}"))errors.add(sn+"：仅支持单矩形打印区域");else print.put(sn,CellRangeAddress.valueOf(rect));}
                for(var ent:sheet.getCellComments().entrySet()){
                    var at=ent.getKey();String pos=sn+"!"+at;String note=ent.getValue().getString().getString().strip();
                    for(String line:note.split("\\R")){Matcher cm=CMD.matcher(line.strip());if(!cm.matches()){errors.add(pos+"：批注仅允许受支持的 jx 命令");continue;}String op=cm.group(1);String args=cm.group(2);Matcher ma=ATTR.matcher(args);Map<String,String> a=new HashMap<>();int end=0;while(ma.find()){if(a.put(ma.group(1),ma.group(2))!=null)break;end=ma.end();}Set<String> keys=switch(op){case "area"->Set.of("lastCell");case "each"->Set.of("lastCell","items","var");default->Set.of("lastCell","condition");};
                        if(end!=args.length()||!a.keySet().equals(keys)||!a.get("lastCell").matches("[A-Z]{1,2}[1-9][0-9]{0,3}")){errors.add(pos+"：命令参数或 lastCell 无效");continue;}var last=new CellAddress(a.get("lastCell"));if(last.getRow()<at.getRow()||last.getColumn()<at.getColumn()||last.getColumn()>=64||last.getRow()>sheet.getLastRowNum()){errors.add(pos+"：区域边界无效");continue;}var rect=new CellRangeAddress(at.getRow(),last.getRow(),at.getColumn(),last.getColumn());commands.add(new Hit(op+" "+rect.formatAsString(),pos));
                        if(op.equals("area")){if(areas.put(sn,rect)!=null||at.getRow()!=0||at.getColumn()!=0)errors.add(pos+"：每张表仅支持一个从 A1 开始的区域");}
                        else {String collection=op.equals("each")?a.get("items"):a.get("condition");if(rect.getFirstRow()!=rect.getLastRow()||bs.stream().anyMatch(b->b.rect.getFirstRow()==at.getRow())||!(op.equals("each")?("contracts".equals(collection)&&"c".equals(a.get("var"))||"ledgers".equals(collection)&&"l".equals(a.get("var"))):Set.of("hasContracts","hasLedgers").contains(collection)))errors.add(pos+"：仅支持独立单行 each/if 和约定集合、变量或条件");else bs.add(new Band(collection,rect));}
                    }
                }
                var root=areas.get(sn);if(root==null){errors.add(sn+"：A1 缺少 jx:area");continue;}for(Band b:bs)if(!root.containsRow(b.rect.getLastRow())||!root.containsColumn(b.rect.getLastColumn()))errors.add(sn+"：明细超出 area");
                for(Row r:sheet)for(Cell c:r){if(c.getCellType()==CellType.BLANK)continue;String pos=sn+"!"+c.getAddress();if(!root.isInRange(c)){errors.add(pos+"：单元格不在 area 内");continue;}if(c.getCellType()==CellType.FORMULA&&!SUM.matcher(c.getCellFormula()).matches())errors.add(pos+"：暂仅支持本表 SUM 引用");if(c.getCellType()!=CellType.STRING)continue;String s=c.getStringCellValue();Matcher m=EXPR.matcher(s);while(m.find()){String key=m.group(1);hits.add(new Hit(key,pos));if(!FIELDS.contains(key))errors.add(pos+"：未知或未确认的字段/表达式 "+key);else if((key.startsWith("c.")||key.startsWith("l."))&&bs.stream().noneMatch(b->b.rect.isInRange(c)&&b.collection.equals(key.startsWith("c.")?"contracts":"ledgers")))errors.add(pos+"：明细字段不在对应 each 区域");}if(EXPR.matcher(s).replaceAll("").contains("${")||s.contains("{{"))errors.add(pos+"：表达式或母版协议不正确");}
            }
        }var missing=REQUIRED.stream().filter(k->hits.stream().noneMatch(h->h.key.equals(k))).sorted().toList();return new Plan(new Report(sheets,hits,commands,missing,errors),areas,bands,print);
    }
    // A non-reflective map reader replaces the general-purpose expression evaluator, including command conditions.
    private record Lookup(String expression) implements ExpressionEvaluator {
        public String getExpression(){return expression;}
        public Object evaluate(Map<String,Object> data){return evaluate(expression,data);}
        public Object evaluate(String key,Map<String,Object> data){if(Set.of("contracts","ledgers","hasContracts","hasLedgers").contains(key))return data.get(key);if(!FIELDS.contains(key))throw new IllegalArgumentException("不支持的表达式");int p=key.indexOf('.');if(!(data.get(key.substring(0,p)) instanceof Map<?,?> map))throw new IllegalArgumentException("字段不在对应明细区域");return map.get(key.substring(p+1));}
    }
    public static Report validate(byte[] bytes)throws IOException{var p=scan(bytes);if(p.report.isValid()) for(int n:new int[]{0,3})try{fill(bytes,p,demo(n));}catch(Exception ex){p.report.errors.add("合成试渲染失败（"+n+" 行）：请核对区域、公式和明细行");break;}return p.report;}
    public static byte[] preview(byte[] bytes,int n)throws IOException{if(n<0||n>3)throw new IOException("样张行数无效");return checked(bytes,demo(n));}
    private static byte[] checked(byte[] bytes,Map<String,Object> data)throws IOException{var p=scan(bytes);if(!p.report.isValid())throw new IOException("母版未通过校验："+p.report.missing+" "+p.report.errors.stream().limit(2).toList());return fill(bytes,p,data);}
    private static int delta(Band b,Map<String,Object> data){Object value=data.get(b.collection);return value instanceof List<?> list?list.size()-1:Boolean.TRUE.equals(value)?0:-1;}
    private static byte[] fill(byte[] bytes,Plan p,Map<String,Object> data)throws IOException{
        long cells=0;for(var e:p.areas.entrySet()){var r=e.getValue();int rows=r.getLastRow()+1+p.bands.get(e.getKey()).stream().mapToInt(b->delta(b,data)).sum();cells+=(long)rows*(r.getLastColumn()+1);if(rows>20000||cells>120000)throw new IOException("明细展开超过内测上限");}
        try{byte[] rendered=JxlsPoiTemplateFillerBuilder.newInstance().withTemplate(new ByteArrayInputStream(bytes)).withExpressionEvaluatorFactory(Lookup::new).withExceptionThrower().withRecalculateFormulasBeforeSaving(true).withRecalculateFormulasOnOpening(true).buildAndFill(new HashMap<>(data));
            try(var w=new XSSFWorkbook(new ByteArrayInputStream(rendered));var out=new ByteArrayOutputStream()){
                for(Sheet sh:w){String sn=sh.getSheetName();var pr=p.print.get(sn);if(pr!=null){var bs=p.bands.get(sn);int first=pr.getFirstRow()+bs.stream().filter(b->b.rect.getFirstRow()<pr.getFirstRow()).mapToInt(b->delta(b,data)).sum();int last=pr.getLastRow()+bs.stream().filter(b->b.rect.getFirstRow()<=pr.getLastRow()).mapToInt(b->delta(b,data)).sum();w.setPrintArea(w.getSheetIndex(sh),pr.getFirstColumn(),pr.getLastColumn(),first,Math.max(first,last));}
                    sh.getFooter().setCenter(sh.getFooter().getCenter()+" · 内测样张，不得发函");for(Row r:sh)for(Cell c:r){if(c.getCellType()==CellType.FORMULA)exactSum(sh,(XSSFCell)c);if(c.getCellType()==CellType.ERROR || c.getCellType()==CellType.FORMULA && c.getCachedFormulaResultType()==CellType.ERROR)throw new IOException(sn+"!"+c.getAddress()+"：公式计算失败");if(c.getCellType()==CellType.STRING&&c.getStringCellValue().contains("${"))throw new IOException(sn+"!"+c.getAddress()+"：有未替换字段");}
                }w.setForceFormulaRecalculation(true);w.write(out);return out.toByteArray();}
        }catch(RuntimeException ex){throw new IOException("JXLS 渲染失败，请检查区域与公式",ex);}
    }
    // POI evaluates numeric sums in binary floating point. Preserve JXLS's formula but
    // store the exact decimal cache for direct references to monetary constants.
    private static void exactSum(Sheet sheet,XSSFCell formula)throws IOException {
        var m=SUM.matcher(formula.getCellFormula());if(!m.matches())return;
        var range=CellRangeAddress.valueOf(m.group(1)+":"+(m.group(2)==null?m.group(1):m.group(2)));
        if(range.getNumberOfCells()>120000)throw new IOException("汇总范围过大");BigDecimal total=BigDecimal.ZERO;
        for(var addr:range){Row r=sheet.getRow(addr.getRow());Cell c=r==null?null:r.getCell(addr.getColumn());if(c==null)continue;if(c.getCellType()==CellType.FORMULA)return;if(c.getCellType()==CellType.NUMERIC)total=total.add(new BigDecimal(((XSSFCell)c).getRawValue()));}
        if(total.stripTrailingZeros().precision()>15)throw new IOException("公式合计超过 Excel 数值精度");formula.getCTCell().setV(total.toPlainString());
    }
    static byte[] letter(byte[] bytes,ExcelEngine.Letter l,String code,String name,String batch,LocalDate date)throws IOException{return checked(bytes,context(l,code,name,batch,date));}
    private static Map<String,Object> context(ExcelEngine.Letter l,String code,String name,String batch,LocalDate date){List<Map<String,Object>> cs=new ArrayList<>(),ls=new ArrayList<>();for(var a:l.arLines())cs.add(map("contractNo",a.contract(),"contractAmount",a.amount(),"receivedAmount",a.received(),"receivableBalance",a.balance(),"invoicedAmount",a.invoiced(),"shipDate",a.shipDate()));for(var a:l.ledgerLines())ls.add(map("contractRef",a.contract(),"amount",a.amount(),"glAccount",a.account(),"docDate",a.date(),"text",a.text()));return map("entity",map("code",code,"name",name),"customer",map("code",l.customer(),"name",l.name()),"letter",map("letterNo","内测样张-"+l.group(),"batchNo",batch,"cutoffDate",date.toString(),"cutoffDateCn",date.format(DateTimeFormatter.ofPattern("yyyy年MM月dd日"))),"summary",map("totalBalance",l.balance(),"ledgerNetAmount",l.ledgerNet(),"contractCount",cs.stream().map(c->c.get("contractNo")).distinct().count(),"ledgerCount",ls.size()),"contracts",List.copyOf(cs),"ledgers",List.copyOf(ls),"hasContracts",!cs.isEmpty(),"hasLedgers",!ls.isEmpty());}
    private static Map<String,Object> map(Object... kv){Map<String,Object> m=new HashMap<>();for(int i=0;i<kv.length;i+=2){Object v=kv[i+1];if(v instanceof BigDecimal d&&d.stripTrailingZeros().precision()>15)throw new IllegalArgumentException("金额超出 Excel 数值精度");m.put((String)kv[i],v);}return Collections.unmodifiableMap(m);}
    private static Map<String,Object> demo(int n){var cs=new ArrayList<ExcelEngine.ArLine>();var ls=new ArrayList<ExcelEngine.LedgerLine>();var unit=new BigDecimal("100.10");for(int i=1;i<=n;i++){cs.add(new ExcelEngine.ArLine(i,"0000"+i,unit,BigDecimal.ZERO,unit,null,null));ls.add(new ExcelEngine.LedgerLine(i,"0000"+i,unit,"001122","2026-10-01","合成流水"));}var total=unit.multiply(BigDecimal.valueOf(n));return context(new ExcelEngine.Letter("01","00001234","合成客户甲",total,false,n,total,cs,ls,true),"0004","合成主体","DEMO-20261031-01",LocalDate.of(2026,10,31));}
}
