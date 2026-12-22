package com.sheetflow.excel;

import com.sheetflow.excel.RuntimeOverrides.Overrides;

import java.io.*;
import java.math.*;
import java.util.*;
import java.util.stream.Collectors;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.WorkbookUtil;
import org.apache.poi.xssf.usermodel.*;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.ss.util.NumberToTextConverter;

/** A closed set of relational operations. Neither a prompt nor a workbook can supply executable expressions. */
public final class FlowEngine {
    public record Source(String name, String sheet, int header) {}
    public record Column(String field, String as, String fn) {}
    public record Step(String name, String op, String input, String right, List<String> keys, List<String> match,
                       List<Column> metrics, String field, String fn, String arg, boolean constant, String as,
                       String yes, String no) {}
    public record Output(String sheet, String input, List<Column> columns) {}
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown=true)
    public record Plan(List<Source> sources, List<Step> steps, List<Output> outputs, String instructions,
                       List<FlowLayout.Binding> bindings, FlowBatch.Split split, String serialRule) {
        public Plan {
            var refs=SourceReferences.forPlan(sources,steps,outputs,bindings,split);
            if(refs!=null){
                if(steps!=null)steps=steps.stream().map(refs::step).toList();
                if(outputs!=null)outputs=outputs.stream().map(refs::output).toList();
                if(bindings!=null)bindings=bindings.stream().map(refs::binding).toList();
                split=refs.split(split);
            }
        }
        public Plan(List<Source> sources,List<Step> steps,List<Output> outputs,String instructions,List<FlowLayout.Binding> bindings,FlowBatch.Split split){
            this(sources,steps,outputs,instructions,bindings,split,null);
        }
        public String activeRule(){
            String code=split==null?serialRule:split.serialRule();
            return code==null||code.isBlank()?null:code;
        }
        public Plan(List<Source> sources,List<Step> steps,List<Output> outputs,String instructions,List<FlowLayout.Binding> bindings){
            this(sources,steps,outputs,instructions,bindings,null);
        }
    }
    public record Upload(String name, byte[] bytes, @com.fasterxml.jackson.annotation.JsonIgnore ParsedSource parsed) {
        public Upload(String name,byte[] bytes){this(name,bytes,null);}
    }
    public record Origin(String source, String file, String sheet, int row) {}
    public record Line(List<String> values, List<Origin> origins, int originCount) {}
    public record Sample(String name, List<String> fields, int count, List<Line> rows, List<String> notes,
                         @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                         Map<String,List<String>> enums) {
        public Sample(String name,List<String> fields,int count,List<Line> rows,List<String> notes){
            this(name,fields,count,rows,notes,Map.of());
        }
    }
    private static final java.util.regex.Pattern SKIP_ENUM_FIELD=java.util.regex.Pattern.compile(
            "(客户|名称|姓名|联系人|电话|手机|地址|邮编|邮箱|备注|文本|摘要|金额|余额|收款|回款|开票|价格|单价|数量|日期|时间|合同|编号|单号|凭证号|付款参考|用户名|员工|账号|银行|税号|身份证|SAP|编码)",
            java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern CODE_ENUM_VALUE=java.util.regex.Pattern.compile("[A-Za-z0-9_/-]{1,16}");
    private static final java.util.regex.Pattern DATE_LIKE=java.util.regex.Pattern.compile("\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}");
    public interface TrialResult {
        List<Sample> stages();
        String error();
    }
    public record Preview(List<Sample> stages, List<Sample> outputs, String error, WorkbookView workbook) implements TrialResult {}
    // These markers are local to the engine. Labels and row counts cannot reliably
    // identify a subtotal, or distinguish a fallback copy from an original row.
    record Assignment(String step,int row,String group,boolean fallback) {}
    record Data(Map<String,Object> values, List<Origin> origins, int count, boolean subtotal, Assignment assignment) {
        Data(Map<String,Object> values,List<Origin> origins,int count){this(values,origins,count,false,null);}
        Data withValues(Map<String,Object> values){return new Data(values,origins,count,subtotal,assignment);}
    }
    record Table(List<String> fields, List<Data> rows, List<String> notes) {
        Table(List<String> fields,List<Data> rows){this(fields,rows,List.of());}
        void check(String field) {
            require(field!=null && fields.contains(field),"找不到列「"+field+"」，请核对表头");
        }
        Map<String,List<String>> codeEnums() {
            if(rows.size()<3)return Map.of();
            var result=new LinkedHashMap<String,List<String>>();
            for(String field:fields){
                if(SKIP_ENUM_FIELD.matcher(field).find())continue;
                var distinct=new TreeSet<String>();
                int nonBlank=0;
                boolean valid=true;
                for(var row:rows){
                    String v=display(row.values.get(field)).strip();
                    if(v.isEmpty())continue;
                    nonBlank++;
                    if(!CODE_ENUM_VALUE.matcher(v).matches()||DATE_LIKE.matcher(v).matches()){valid=false;break;}
                    distinct.add(v);
                    if(distinct.size()>12){valid=false;break;}
                }
                if(valid&&nonBlank>=3&&!distinct.isEmpty()&&distinct.size()<=Math.max(2,nonBlank/3)){
                    result.put(field,List.copyOf(distinct));
                    if(result.size()==8)break;
                }
            }
            return result;
        }
        Sample sample(String name) { return sample(name,false); }
        Sample sample(String name,boolean includeEnums) {
            return new Sample(name, fields, rows.size(), rows.stream().limit(30).map(row ->
                    new Line(fields.stream().map(k -> display(row.values.get(k))).toList(),row.origins,row.count)).toList(),
                    notes, includeEnums?codeEnums():Map.of());
        }
    }
    public static List<String> formulaFunctions(){return FlowFormula.functions();}

    // MCP-only, default overrides. Operators publish complete tables and never
    // mutate their inputs. Each request still owns its outputs and split state.
    private Prefix prefix;
    private int reused;
    public int reusedSteps(){return reused;}
    public boolean reusedSources(){return prefix!=null;}
    public static final class Prefix {
        private final List<Step> steps;
        private final Map<String,Table> tables;
        private final Map<String,TrialAudit.Check> checks;
        private Prefix(FlowEngine engine,Plan plan){
            tables=Map.copyOf(engine.data);
            steps=List.copyOf(plan.steps.subList(0,tables.size()-plan.sources.size()));
            checks=Map.copyOf(engine.cleanupChecks);
        }
    }
    public Prefix snapshot(Plan plan){
        if(data.size()<plan.sources.size()||cells>2_500_000)return null;
        return new Prefix(this,plan);
    }
    public Preview resume(Plan plan,List<List<Upload>> files,Prefix previous){
        prefix=previous;
        return run(plan,files);
    }

    private final Map<String,Table> data = new LinkedHashMap<>();
    private final Map<String,Table> outputs = new LinkedHashMap<>();
    private long cells;
    private int fileCount;
    public static final Set<String> COMPARISONS=Set.of("eq","ne","in","notIn","contains","empty","notEmpty","gt","gte","lt","lte");
    public static final Set<String> AGGREGATIONS=Set.of("sum","max","min","count","avg","first");
    public static final Set<String> CALCULATIONS=Set.of("add","sub","mul","div","concat","coalesce");
    private static final MathContext EXCEL_PRECISION=new MathContext(15,RoundingMode.HALF_UP);
    private static final int MAX_ROWS=TabularReader.MAX_ROWS, MAX_ORIGINS=30;
    private static void require(boolean ok,String message) {
        if(!ok) throw new IllegalArgumentException(message);
    }
    private static String name(String s) {
        require(s!=null && !s.isBlank() && s.length()<=80 && s.equals(s.strip()) && !s.matches("(?s).*\\p{Cc}.*"),
                "名称须为 1 至 80 个字符，首尾不能有空格");
        return s;
    }
    static String display(Object v) {
        return v instanceof BigDecimal d ? d.stripTrailingZeros().toPlainString() : Objects.toString(v,"");
    }
    private boolean cleanableNumber;
    boolean hasCleanableNumber(){return cleanableNumber;}
    static String cleanNumber(String value){
        return value.replaceAll("[\\p{javaWhitespace}\\p{Zs}]+","")
                .replaceFirst("^([+-]?)[¥￥$€£]","$1").replaceFirst("元$","");
    }
    BigDecimal decimal(Object v,String field) {
        String raw=display(v);
        if(!(v instanceof String))return parseNumber(raw,field);
        if(overrides.cleanNumbers())return parseNumber(cleanNumber(raw),field);
        try{return parseNumber(raw,field);}
        catch(InvalidNumber invalid){
            if(numeric(cleanNumber(raw)))cleanableNumber=true;
            throw invalid;
        }
    }
    private static final java.util.regex.Pattern NUMBER=java.util.regex.Pattern.compile("[-+]?(?:\\d+|\\d{1,3}(?:,\\d{3})+)(?:\\.\\d+)?");
    private static boolean numeric(String value){
        return value.length()<=48&&NUMBER.matcher(value).matches();
    }
    // Keep provenance separate from the human-readable error (which may contain a filename).
    // A null field denotes a literal operand. Never put the literal itself in a diagnostic.
    private static final class InvalidNumber extends IllegalArgumentException {
        final String field;
        InvalidNumber(String field){
            super("「"+Objects.toString(field,"比较值")+"」包含空值或非数字，请先筛选或补齐");
            this.field=field;
        }
    }
    private static BigDecimal parseNumber(String s,String field){
        if(!numeric(s))throw new InvalidNumber(field);
        return new BigDecimal(s.replace(",",""));
    }
    public record FailedNumber(Step step,String field){}
    private FailedNumber failedNumber;
    public FailedNumber failedNumber(){return failedNumber;}
    public static final class InvalidSum extends IllegalArgumentException {
        public final FlowLayout.Binding binding;
        public final NumberIssue counts;
        private InvalidSum(InvalidNumber error,FlowLayout.Binding binding,NumberIssue counts){
            super(error.getMessage(),error);
            this.binding=binding;
            this.counts=counts;
        }
    }
    // Scan the full input, including rows beyond the 30-row UI sample.
    Optional<Origin> invalidNumber(String input,String field) {
        var table=data.get(input);
        if(table!=null && table.fields.contains(field))for(var row:table.rows){
            try{decimal(row.values.get(field),field);}
            catch(IllegalArgumentException invalid){return row.origins.stream().findFirst();}
        }
        return Optional.empty();
    }
    /** Before optional cleaning. cleanableRows is a subset of nonNumericRows. */
    public record NumberIssue(int totalRows,int blankRows,int nonNumericRows,int cleanableRows){}
    public NumberIssue numberIssue(String input,String field) {
        var table=data.get(input);
        if(table==null || !table.fields.contains(field))return new NumberIssue(0,0,0,0);
        int blank=0,bad=0,cleanable=0;
        int index=0;
        for(var row:table.rows){
            if(index++%256==0)checkCancelled();
            String raw=display(row.values.get(field));
            if(numeric(raw))continue;
            if(raw.codePoints().allMatch(c->Character.isWhitespace(c)||Character.isSpaceChar(c))){blank++;continue;}
            bad++;
            if(numeric(cleanNumber(raw)))cleanable++;
        }
        return new NumberIssue(table.rows.size(),blank,bad,cleanable);
    }
    private static List<String> distinct(List<String> keys) {
        require(keys!=null && !keys.isEmpty() && keys.size()<=ExcelWorkbook.DATA_MAX_COLS,"请指定 1–"+ExcelWorkbook.DATA_MAX_COLS+" 个字段");
        keys.forEach(FlowEngine::name);
        require(new HashSet<>(keys).size()==keys.size(),"字段名重复，请修改列名或别名");
        return List.copyOf(keys);
    }
    private static List<String> key(Data row,List<String> fields) {
        return fields.stream().map(k -> display(row.values.get(k))).toList();
    }
    static Data derived(Map<String,Object> values, List<Data> rows,boolean subtotal,Assignment assignment) {
        return new Data(values,rows.stream().flatMap(r -> r.origins.stream()).limit(MAX_ORIGINS).toList(),
                (int)Math.min(Integer.MAX_VALUE,rows.stream().mapToLong(Data::count).sum()),subtotal,assignment);
    }
    private static Object read(Cell c,DataFormatter format) {
        if(c==null || c.getCellType()==CellType.BLANK)return null;
        if(c.getCellType()==CellType.STRING)return c.getStringCellValue().strip();
        if(c.getCellType()==CellType.NUMERIC) {
            if(DateUtil.isCellDateFormatted(c))return c.getLocalDateTimeCellValue().toLocalDate().toString();
            if(c.getCellStyle()!=null && Objects.toString(c.getCellStyle().getDataFormatString(),"").matches("0{2,32}"))return format.formatCellValue(c);
            String raw=c instanceof XSSFCell xc && xc.getRawValue()!=null?xc.getRawValue():NumberToTextConverter.toText(c.getNumericCellValue());
            return excelNumber(raw);
        }
        if(c.getCellType()==CellType.BOOLEAN)return String.valueOf(c.getBooleanCellValue());
        throw new IllegalArgumentException(c.getAddress()+" 含公式或错误，请先在 Excel 中粘贴为值");
    }
    static BigDecimal excelNumber(String raw) {
        var number=new BigDecimal(raw);
        require(Math.abs((long)number.scale())<=32 && number.precision()<=32,"数字超出支持范围");
        // Excel displays 15 significant digits. Preserve integral identifiers, including long codes.
        return number.stripTrailingZeros().scale()>0 ? number.round(EXCEL_PRECISION) : number;
    }
    public record PreviewRow(int row, List<String> values) {}
    public record SheetHint(String sheet, int header, List<String> fields, boolean hidden, String warning,
                            int rowCount, List<PreviewRow> preview) {
        public SheetHint(String sheet, int header, List<String> fields, boolean hidden, String warning) {
            this(sheet,header,fields,hidden,warning,0,List.of());
        }
    }

    private static Object value(Object cell,DataFormatter format){
        if(cell instanceof StreamingXlsx.Scalar scalar)return scalar.value();
        return cell instanceof Cell c?read(c,format):cell;
    }
    static String previewValue(Object cell,DataFormatter format) {
        try{return display(value(cell,format));}
        catch(RuntimeException e){return "—";}
    }
    private static Map<String,Integer> header(TabularReader.Tab tab,int n,DataFormatter format,String label) {
        for(var row:tab.rows()){
            if(row.number()<n)continue;
            if(row.number()>n)break;
            Map<String,Integer> index=new LinkedHashMap<>();
            for(int col=0;col<row.cells().length;col++){
                String field=display(value(row.get(col),format)).strip();
                if(!field.isEmpty())require(index.put(name(field),col)==null,label+" 存在重复列「"+field+"」");
            }
            distinct(new ArrayList<>(index.keySet()));
            return index;
        }
        throw new IllegalArgumentException("找不到所选表头行");
    }
    // Prefer the first populated row. Skip a single title above a wider row of labels.
    private static int detectHeader(TabularReader.Tab tab){
        int first=0;
        for(var row:tab.rows()){
            int n=row.number();
            if(n>100 || first>0&&n>first+5)break;
            int filled=0,strings=0;
            for(Object raw:row.cells()){
                if(raw==null)continue;
                if(raw instanceof Cell cell){
                    if(cell.getCellType()==CellType.BLANK)continue;
                    if(cell.getCellType()==CellType.STRING)raw=cell.getStringCellValue();
                }
                if(raw instanceof String text){
                    if(text.isBlank())continue;
                    strings++;
                }
                filled++;
            }
            if(filled==0)continue;
            if(first==0)first=n;
            if(filled>1)return strings==filled?n:first;
        }
        return Math.max(1,first);
    }
    public static List<SheetHint> inspect(Upload file, Integer sheetIndex, Integer headerRow) throws IOException {
        var format=new DataFormatter(Locale.CHINA);
        var hints=new ArrayList<SheetHint>();
        try(var book=new TabularReader(file,true)){
            require(sheetIndex==null || sheetIndex>=0&&sheetIndex<book.tabs.size(),"请选择有效工作表");
            require(headerRow==null || headerRow>=1&&headerRow<=100,"表头行须在 1–100 之间");
            for(int i=0;i<book.tabs.size();i++){
                if(sheetIndex!=null && sheetIndex!=i)continue;
                var tab=book.tabs.get(i);
                int n=headerRow==null?detectHeader(tab):headerRow;
                Map<String,Integer> index;
                try{index=header(tab,n,format,tab.name());}
                catch(IllegalArgumentException e){
                    hints.add(new SheetHint(tab.name(),n,List.of(),tab.hidden(),e.getMessage()));
                    continue;
                }
                int count=0;
                var preview=new ArrayList<PreviewRow>();
                for(var row:tab.rows()){
                    if(row.number()<=n)continue;
                    var values=index.values().stream().map(col->previewValue(row.get(col),format));
                    if(preview.size()<10){
                        var cells=values.toList();
                        if(cells.stream().allMatch(String::isBlank))continue;
                        preview.add(new PreviewRow(row.number(),cells));
                    }else if(values.allMatch(String::isBlank))continue;
                    require(++count<=MAX_ROWS,"单个数据源最多 "+MAX_ROWS+" 行");
                }
                hints.add(new SheetHint(tab.name(),n,List.copyOf(index.keySet()),tab.hidden(),null,count,preview));
            }
        }
        return hints;
    }
    private long inputBytes;
    private Table source(Source s,List<Upload> files) throws IOException {
        require(files!=null && !files.isEmpty(),"请为「"+s.name+"」选择工作簿");
        var rule=overrides.forSource(s.name);
        int rowNumber=rule.row(s);
        require(rowNumber>=1 && rowNumber<=100,"表头行须在 1–100 之间");
        List<String> fields=null;
        var rows=new ArrayList<Data>();
        var notes=new ArrayList<String>();
        var format=new DataFormatter(Locale.CHINA);
        var hashes=new HashSet<String>();
        for(var f:files) {
            checkCancelled();
            require(++fileCount<=TabularReader.MAX_FILES,"每次最多处理 64 份文件");
            require((inputBytes+=f.bytes.length)<=TabularReader.MAX_BATCH_BYTES,"文件合计最多 100 MB");
            String digest=org.apache.commons.codec.digest.DigestUtils.sha256Hex(f.bytes);
            require(hashes.add(digest),"同一数据源内重复上传了相同文件");
            var key=new ParsedSource.Key(digest,s.sheet,rowNumber,rule.aliases());
            if(f.parsed!=null){
                var cached=f.parsed.read(key,fields,rows,cells,s.name,f.name,this::checkCancelled);
                if(cached!=null){
                    fields=cached.fields();
                    notes.add(f.name+" · "+cached.sheet()+" · "+cached.count()+" 行");
                    continue;
                }
            }
            try(var book=new TabularReader(f,false)) {
                var tab=s.sheet==null||s.sheet.isBlank()?book.tabs.get(0):book.tabs.stream()
                        .filter(t->t.name().equalsIgnoreCase(s.sheet)).findFirst().orElse(null);
                require(tab!=null,f.name+" 找不到工作表「"+s.sheet+"」");
                var index=new LinkedHashMap<String,Integer>();
                header(tab,rowNumber,format,f.name).forEach((actual,col)->{
                    String target=rule.aliases().getOrDefault(actual,actual);
                    require(index.put(target,col)==null,"列名映射后存在重复列「"+target+"」，请检查清洗规则");
                });
                if(fields==null)fields=distinct(new ArrayList<>(index.keySet()));
                require(index.keySet().equals(new HashSet<>(fields)),f.name+" 与同一数据源的首份文件表头不一致");
                var active=new HashSet<>(index.values());
                int start=rows.size();
                for(var row:tab.rows()) {
                    if(row.number()<=rowNumber)continue;
                    if(row.number()%256==0)checkCancelled();
                    for(int col=0;col<row.cells().length;col++)if(!active.contains(col)&&!display(value(row.get(col),format)).isBlank())
                        throw new IllegalArgumentException(f.name+" 的 "+new org.apache.poi.ss.util.CellAddress(row.number()-1,col)+" 对应列缺少表头");
                    Map<String,Object> values=new LinkedHashMap<>();
                    for(String field:fields)values.put(field,value(row.get(index.get(field)),format));
                    if(values.values().stream().allMatch(v -> display(v).isBlank()))continue;
                    require(rows.size()<MAX_ROWS,"单个数据源最多 "+MAX_ROWS+" 行");
                    require(cells+(rows.size()+1L)*fields.size()<=TabularReader.MAX_CELLS,"加工数据过多，请拆分工作簿或减少步骤");
                    rows.add(new Data(values,List.of(new Origin(s.name,f.name,tab.name(),row.number())),1));
                }
                if(f.parsed!=null)f.parsed.save(key,tab.name(),fields,rows.subList(start,rows.size()));
                notes.add(f.name+" · "+tab.name()+" · "+(rows.size()-start)+" 行");
            }
        }
        return new Table(fields,rows,notes);
    }
    // Package-private access for local statistics only. Never serialize this view.
    List<Map<String,Object>> profileRows(String name){
        return get(name).rows.stream().map(Data::values).toList();
    }
    Table auditTable(String name){return get(name);}
    Table auditOutput(String name){return outputs.get(name);}
    final Map<String,TrialAudit.Check> cleanupChecks=new HashMap<>();
    private Table get(String id) {
        require(id!=null && data.containsKey(id),"找不到输入表「"+id+"」，请核对上游名称和顺序");
        return data.get(id);
    }
    private static Set<String> choices(Object value) {
        var items=Arrays.stream(display(value).split("[,，]")).map(String::strip)
                .filter(v->!v.isEmpty()).collect(Collectors.toSet());
        require(!items.isEmpty(),"请填写至少一个比较值，多个值用逗号分隔");
        return items;
    }
    private static final java.util.regex.Pattern DATE_TEXT=java.util.regex.Pattern.compile("([0-9]{4})[-/.]([0-9]{1,2})[-/.]([0-9]{1,2})");
    static java.time.LocalDate parseDate(Object v){
        String s=display(v).strip();
        if(s.isEmpty()||s.length()>32)return null;
        int sep=s.indexOf(' ');
        if(sep<0)sep=s.indexOf('T');
        if(sep>0)s=s.substring(0,sep);
        if(s.endsWith("日"))s=s.substring(0,s.length()-1).replace('年','-').replace('月','-');
        var m=DATE_TEXT.matcher(s);
        if(!m.matches())return null;
        try{return java.time.LocalDate.of(Integer.parseInt(m.group(1)),Integer.parseInt(m.group(2)),Integer.parseInt(m.group(3)));}
        catch(java.time.DateTimeException e){return null;}
    }
    private boolean compare(Object a,Step s,Object b) {
        String fn=s.fn,field=s.field;
        return switch(fn) {
            case "eq","ne" -> {
                boolean equal=a instanceof BigDecimal x && display(b).matches("[-+]?[0-9]+([.][0-9]+)?")
                        ? x.compareTo(decimal(b,s.constant?null:s.arg))==0 : display(a).equals(display(b));
                yield "eq".equals(fn)==equal;
            }
            case "in","notIn" -> {
                var items=b instanceof Set<?> set?set:choices(b);
                yield items.contains(display(a))=="in".equals(fn);
            }
            case "contains" -> display(a).contains(display(b));
            case "notEmpty" -> !display(a).isEmpty();
            case "empty" -> display(a).isEmpty();
            case "gt","gte","lt","lte" -> {
                var bd=parseDate(b);
                if(bd!=null){
                    String raw=display(a).strip();
                    if(raw.isEmpty())yield false;
                    var ad=parseDate(raw);
                    require(ad!=null,"「"+field+"」包含无效日期，请先筛选或补齐");
                    int cmp=ad.compareTo(bd);
                    yield switch(fn){case "gt" -> cmp>0;case "gte" -> cmp>=0;case "lt" -> cmp<0;default -> cmp<=0;};
                }
                if(display(a).isBlank()||display(b).isBlank()&&parseDate(a)!=null)yield false;
                int cmp=decimal(a,field).compareTo(decimal(b,s.constant?null:s.arg));
                yield switch(fn){case "gt" -> cmp>0;case "gte" -> cmp>=0;case "lt" -> cmp<0;default -> cmp<=0;};
            }
            default -> throw new IllegalArgumentException("请选择有效的比较方式");
        };
    }
    private Object calculate(Step s,Object a,Object b) {
        if("concat".equals(s.fn)){
            String v=display(a)+display(b);
            require(v.length()<=4096,"拼接结果过长");
            return v;
        }
        if("coalesce".equals(s.fn))return display(a).isEmpty()?b:a;
        BigDecimal x=decimal(a,s.field),y=decimal(b,s.constant?null:s.arg);
        return switch(s.fn) {
            case "add" -> x.add(y);
            case "sub" -> x.subtract(y);
            case "mul" -> x.multiply(y);
            case "div" -> {
                require(y.signum()!=0,"除数为零，请先筛选或修改规则");
                yield x.divide(y,6,RoundingMode.HALF_UP);
            }
            default -> throw new IllegalArgumentException("不支持的计算方式");
        };
    }
    private Table transform(Step s,Table t) {
        t.check(s.field);
        boolean filter=s.op.equals("filter"),calc=s.op.equals("calc");
        boolean unary=!calc && Set.of("empty","notEmpty").contains(name(s.fn));
        if(!unary && !s.constant)t.check(s.arg);
        if(calc)require(CALCULATIONS.contains(name(s.fn)),"请选择计算方式");
        else require(COMPARISONS.contains(name(s.fn)),"请选择比较方式");
        Object constant=s.constant&&Set.of("in","notIn").contains(s.fn)?choices(s.arg):Objects.toString(s.arg,"");
        var fields=new ArrayList<>(t.fields);
        if(!filter)fields.add(name(s.as));
        distinct(fields);
        var out=new ArrayList<Data>();
        for(var row:t.rows) {
            Object a=row.values.get(s.field),b=s.constant?constant:row.values.get(s.arg);
            try {
                if(filter) {
                    if(compare(a,s,b))out.add(row);
                } else {
                    var values=new LinkedHashMap<>(row.values);
                    Object v=calc?calculate(s,a,b):compare(a,s,b)?s.yes:s.no;
                    require(display(v).length()<=4096,"计算值过长");
                    values.put(s.as,v);
                    out.add(row.withValues(values));
                }
            } catch(IllegalArgumentException e) {
                Origin origin=row.origins.get(0);
                throw new IllegalArgumentException(origin.file+" 第 "+origin.row+" 行附近 · "+e.getMessage(),e);
            }
        }
        return new Table(fields,out,filter?List.of("筛除 "+(t.rows.size()-out.size())+" 行"):List.of());
    }
    // Signed movements, in input order within each group. Subtotal rows contain
    // display columns and group keys only, so the original amount is not counted twice.
    private Table ledger(Step s,Table t){
        distinct(s.keys).forEach(t::check);
        t.check(s.field);t.check(s.arg);
        require(!s.keys.contains(s.field)&&!s.keys.contains(s.arg)&&!s.field.equals(s.arg),"金额、摘要和分组列不能重复");
        boolean separate="columns".equals(s.fn);
        if(separate){
            require(s.match!=null&&s.match.size()==1,"独立借贷模式需指定一列贷方金额");
            t.check(s.match.get(0));
            require(!s.match.get(0).equals(s.field)&&!s.match.get(0).equals(s.arg)&&!s.keys.contains(s.match.get(0)),"贷方列与其他列不能重复");
        }
        var fields=new ArrayList<>(t.fields);
        if(!separate||!"借方".equals(s.field))fields.add("借方");
        if(!separate||!"贷方".equals(s.match.get(0)))fields.add("贷方");
        fields.add("滚动余额");
        distinct(fields);
        var groups=new LinkedHashMap<List<String>,List<Data>>();
        for(var row:t.rows){
            var id=key(row,s.keys);
            require(!id.contains(""),"流水分组列不能为空");
            groups.computeIfAbsent(id,k->new ArrayList<>()).add(row);
        }
        var result=new ArrayList<Data>();
        for(var group:groups.values()){
            BigDecimal debit=BigDecimal.ZERO,credit=BigDecimal.ZERO;
            for(var line:group){
                var values=new LinkedHashMap<>(line.values);
                BigDecimal amount=separate&&display(values.get(s.field)).isBlank()?BigDecimal.ZERO:decimal(values.get(s.field),s.field);
                if(separate){
                    String other=s.match.get(0);
                    BigDecimal paid=display(values.get(other)).isBlank()?BigDecimal.ZERO:decimal(values.get(other),other);
                    debit=debit.add(amount);
                    credit=credit.add(paid);
                    if(!display(values.get(s.field)).isBlank())values.put("借方",amount);
                    if(!display(values.get(other)).isBlank())values.put("贷方",paid);
                }else if(amount.signum()>=0){
                    debit=debit.add(amount);
                    values.put("借方",amount);
                }else{
                    credit=credit.subtract(amount);
                    values.put("贷方",amount.negate());
                }
                values.put("滚动余额",debit.subtract(credit));
                result.add(line.withValues(values));
            }
            var summary=new LinkedHashMap<String,Object>();
            for(String key:s.keys)summary.put(key,group.get(0).values.get(key));
            summary.put(s.arg,display(summary.get(s.keys.get(s.keys.size()-1)))+(s.as==null||s.as.isBlank()?" 小计":s.as));
            summary.put("借方",debit);summary.put("贷方",credit);
            summary.put("滚动余额",debit.subtract(credit));
            result.add(derived(summary,group,true,null));
        }
        return new Table(fields,result,List.of("按输入顺序逐笔累计，共 "+groups.size()+" 组小计。汇总净额请使用原始流水。"));
    }
    private Table group(Step s,Table t) {
        require(s.keys!=null,"请设置分组列");
        s.keys.forEach(t::check);
        var fields=new ArrayList<>(s.keys);
        require(s.metrics!=null && !s.metrics.isEmpty(),"请添加汇总指标");
        for(var col:s.metrics) {
            require(col!=null && AGGREGATIONS.contains(name(col.fn)),"无效的汇总方式");
            if(!"count".equals(col.fn))t.check(col.field);
            fields.add(name(col.as));
        }
        distinct(fields);
        var groups=t.rows.stream().collect(Collectors.groupingBy(r -> key(r,s.keys),LinkedHashMap::new,Collectors.toList()));
        var out=new ArrayList<Data>();
        for(var rows:groups.values()) {
            var values=new LinkedHashMap<String,Object>();
            for(String field:s.keys)values.put(field,rows.get(0).values.get(field));
            for(var col:s.metrics)values.put(col.as,aggregate(rows,col.fn,col.field));
            out.add(derived(values,rows,false,null));
        }
        return new Table(fields,out,List.of(t.rows.size()+" 行 → "+out.size()+" 组"));
    }
    private Object aggregate(List<Data> rows,String fn,String field){
        if(rows.isEmpty())return Set.of("sum","count").contains(fn)?BigDecimal.ZERO:"";
        if("count".equals(fn))return BigDecimal.valueOf(rows.size());
        if("first".equals(fn))return rows.stream().map(r->r.values.get(field))
                .filter(v->!display(v).isBlank()).findFirst().orElse("");
        var nums=rows.stream().map(r->decimal(r.values.get(field),field));
        return switch(fn){
            case "min" -> nums.reduce(BigDecimal::min).orElseThrow();
            case "max" -> nums.reduce(BigDecimal::max).orElseThrow();
            case "avg" -> nums.reduce(BigDecimal.ZERO,BigDecimal::add).divide(BigDecimal.valueOf(rows.size()),6,RoundingMode.HALF_UP);
            default -> nums.reduce(BigDecimal.ZERO,BigDecimal::add);
        };
    }
    private Table ffill(Step s,Table t){
        require(s.keys!=null&&s.keys.size()<=64,"请选择 1–64 个填充列");
        distinct(s.keys).forEach(t::check);
        boolean anchored=s.field!=null&&!s.field.isBlank();
        if(anchored)t.check(s.field);
        String anchor="";
        var carried=new HashMap<String,Object>();
        var out=new ArrayList<Data>();
        int filled=0;
        for(var row:t.rows){
            if(out.size()%256==0)checkCancelled();
            if(anchored){
                String next=display(row.values.get(s.field));
                if(!next.isBlank()&&!next.equals(anchor)){carried.clear();anchor=next;}
            }
            var values=new LinkedHashMap<>(row.values);
            for(String k:s.keys){
                var value=row.values.get(k);
                if(!display(value).isBlank())carried.put(k,value);
                else if(carried.containsKey(k)){values.put(k,carried.get(k));filled++;}
            }
            out.add(row.withValues(values));
        }
        return new Table(t.fields,out,List.of("向下填充 "+filled+" 个空白单元格"));
    }
    private Table pivot(Step s,Table t){
        require(s.keys!=null&&s.keys.size()<=8,"请选择 1–8 个行分组列");
        distinct(s.keys).forEach(t::check);
        t.check(s.field);
        require(!s.keys.contains(s.field),"透视列不能同时作为行分组列");
        require(AGGREGATIONS.contains(Objects.toString(s.fn,"")),"无效的透视汇总方式");
        if(!"count".equals(s.fn))t.check(s.arg);
        String prefix=s.as==null||s.as.isBlank()?"":s.as.strip()+"_";
        var columns=new LinkedHashMap<String,String>();
        for(var row:t.rows){
            String label=display(row.values.get(s.field));
            if(label.isBlank())continue;
            columns.computeIfAbsent(label,k->prefix+k);
            require(columns.size()<=64,"透视列不同值超过 64 个，请先筛选");
        }
        require(!columns.isEmpty(),"透视列没有非空值");
        var fields=new ArrayList<>(s.keys);
        fields.addAll(columns.values());
        distinct(fields);
        var groups=t.rows.stream().collect(Collectors.groupingBy(r->key(r,s.keys),LinkedHashMap::new,Collectors.toList()));
        require(cells+(long)groups.size()*fields.size()<=TabularReader.MAX_CELLS,"透视后单元格过多，请减少分组或透视列");
        var out=new ArrayList<Data>();
        for(var rows:groups.values()){
            if(out.size()%256==0)checkCancelled();
            var buckets=rows.stream().collect(Collectors.groupingBy(r->display(r.values.get(s.field))));
            var values=new LinkedHashMap<String,Object>();
            for(String k:s.keys)values.put(k,rows.get(0).values.get(k));
            columns.forEach((label,col)->values.put(col,aggregate(buckets.getOrDefault(label,List.of()),s.fn,s.arg)));
            out.add(derived(values,rows,false,null));
        }
        return new Table(fields,out,List.of("交叉透视生成 "+columns.size()+" 个指标列"));
    }
    private Table unpivot(Step s,Table t){
        var keys=s.keys==null?List.<String>of():s.keys;
        require(keys.size()<=16,"最多保留 16 个标识列");
        if(!keys.isEmpty())distinct(keys).forEach(t::check);
        require(s.match!=null&&s.match.size()<=64,"请选择 1–64 个逆透视列");
        distinct(s.match).forEach(t::check);
        require(Collections.disjoint(keys,s.match),"标识列与逆透视列不能重复");
        String attr=s.field==null||s.field.isBlank()?"项目":name(s.field);
        String val=s.as==null||s.as.isBlank()?"数值":name(s.as);
        var fields=new ArrayList<>(keys);
        fields.add(attr);fields.add(val);distinct(fields);
        boolean skipBlank=!"all".equals(s.fn);
        var out=new ArrayList<Data>();
        for(var row:t.rows){
            checkCancelled();
            for(String col:s.match){
                var value=row.values.get(col);
                if(skipBlank&&display(value).isBlank())continue;
                require(out.size()<MAX_ROWS&&cells+(out.size()+1L)*fields.size()<=TabularReader.MAX_CELLS,
                        "逆透视后行数或单元格过多，请先筛选或减少列数");
                var values=new LinkedHashMap<String,Object>();
                for(String k:keys)values.put(k,row.values.get(k));
                values.put(attr,col);values.put(val,value);
                out.add(row.withValues(values));
            }
        }
        return new Table(fields,out,List.of("逆透视展开为 "+out.size()+" 行"));
    }
    private Table join(Step s,Table left,Table right) {
        distinct(s.keys).forEach(left::check);
        distinct(s.match).forEach(right::check);
        require(s.keys.size()==s.match.size(),"两侧关联字段数量不同");
        String mode=s.fn==null||s.fn.isBlank()?"oneToOne":s.fn;
        require(Set.of("oneToOne","oneToMany","manyToOne","manyToMany").contains(mode),"请选择关联方式");
        boolean manyRight=mode.equals("oneToMany")||mode.equals("manyToMany");
        boolean manyLeft=mode.equals("manyToOne")||mode.equals("manyToMany");
        var index=new LinkedHashMap<List<String>,List<Data>>();
        for(var row:right.rows) {
            var k=key(row,s.match);
            require(!k.contains(""),"右表关联键为空，请先补齐或筛选");
            var matches=index.computeIfAbsent(k,id->new ArrayList<>());
            require(manyRight||matches.isEmpty(),"右表关联键重复，请核对关联方式或先汇总右表");
            matches.add(row);
        }
        Map<String,String> extra=new LinkedHashMap<>();
        var fields=new ArrayList<>(left.fields);
        for(var f:right.fields)if(!s.match.contains(f)){
            String dest=fields.contains(f)?s.right+"."+f:f;
            extra.put(f,dest);fields.add(dest);
        }
        distinct(fields);
        var out=new ArrayList<Data>();
        int missing=0;
        var matched=new HashSet<List<String>>();
        for(var row:left.rows){
            var k=key(row,s.keys);
            var matches=index.get(k);
            if(matches==null){
                missing++;
                out.add(row);
                continue;
            }
            require(matched.add(k)||manyLeft,"左表存在重复匹配，请核对关联方式或先汇总左表");
            long size=(long)out.size()+matches.size();
            require(size<=MAX_ROWS&&cells+size*fields.size()<=TabularReader.MAX_CELLS,"关联展开后行数或单元格过多，请增加关联条件或先汇总");
            for(var other:matches){
                var values=new LinkedHashMap<>(row.values);
                extra.forEach((f,dest)->values.put(dest,other.values.get(f)));
                out.add(derived(values,List.of(row,other),row.subtotal,row.assignment));
            }
        }
        int unused=index.entrySet().stream().filter(entry->!matched.contains(entry.getKey())).mapToInt(entry->entry.getValue().size()).sum();
        var notes=new ArrayList<>(List.of("左表未匹配 "+missing+" 行，保留空值","右表未使用 "+unused+" 行",
                "左表 "+left.rows.size()+" 行 × 右表 "+right.rows.size()+" 行，关联后 "+out.size()+" 行"));
        if(manyLeft||manyRight)notes.add("同一记录可能多次出现，请勿直接累加重复的金额。");
        return new Table(fields,out,notes);
    }

    private Table subtotal(Step s,Table t){
        distinct(s.keys).forEach(t::check);
        distinct(s.match).forEach(t::check);
        require(s.keys.size()<=8,"最多支持八层小计");
        t.check(s.field);
        require(!s.keys.contains(s.field)&&!s.match.contains(s.field)&&Collections.disjoint(s.keys,s.match),
                "分组、金额和小计标签请选择不同列");
        var result=new ArrayList<Data>();
        subtotalLevel(s,t.rows,0,result);
        return new Table(t.fields,result,List.of("按层级保留明细并生成 "+(result.size()-t.rows.size())+" 行小计。计算总额请使用上游原始明细。"));
    }
    private void subtotalLevel(Step s,List<Data> rows,int level,List<Data> result){
        String field=s.keys.get(level);
        var groups=new LinkedHashMap<String,List<Data>>();
        for(var row:rows){
            String id=display(row.values.get(field));
            require(!id.isBlank(),"分组列「"+field+"」不能为空");
            groups.computeIfAbsent(id,k->new ArrayList<>()).add(row);
        }
        for(var block:groups.values()){
            if(level+1<s.keys.size())subtotalLevel(s,block,level+1,result);
            else result.addAll(block);
            require(result.size()<MAX_ROWS,"小计展开超过行数上限");
            var summary=new LinkedHashMap<String,Object>();
            for(var k:s.keys.subList(0,level+1))summary.put(k,block.get(0).values.get(k));
            summary.put(s.field,display(summary.get(field))+" 小计");
            for(String col:s.match)summary.put(col,block.stream().map(row->decimal(row.values.get(col),col))
                    .reduce(BigDecimal.ZERO,BigDecimal::add));
            result.add(derived(summary,block,true,null));
        }
    }
    private Table formula(Step s,Table t) throws IOException {
        var fields=new ArrayList<>(t.fields);
        fields.add(name(s.as));distinct(fields);
        var rows=new ArrayList<Data>();
        try(var formula=new FlowFormula(t.fields,s.arg)){
            for(var line:t.rows){
                if(rows.size()%256==0)checkCancelled();
                var values=new LinkedHashMap<>(line.values);
                values.put(s.as,formula.calculate(line.values,rows.size()+1));
                rows.add(line.withValues(values));
            }
        }
        return new Table(fields,rows);
    }
    private Table step(Step s) throws IOException {
        Table t=get(s.input);
        return switch(name(s.op)) {
            case "append" -> {
                Table r=get(s.right);
                require(!s.input.equals(s.right) && new HashSet<>(t.fields).equals(new HashSet<>(r.fields)),"追加需要两张不同且列名一致的表");
                var rows=new ArrayList<>(t.rows);rows.addAll(r.rows);
                yield new Table(t.fields,rows);
            }
            case "join" -> join(s,t,get(s.right));
            case "group" -> group(s,t);
            case "ffill" -> ffill(s,t);
            case "pivot" -> pivot(s,t);
            case "unpivot" -> unpivot(s,t);
            case "reconcile" -> {
                Table right=get(s.right);
                require(right!=t,"请选择不同的流水表和底稿表");
                require(s.keys!=null && s.keys.size()==7 && s.match!=null && s.match.size()==3,
                        "请依次指定流水的客户、合同、科目、凭证类型、凭证编号、凭证日期、反记账，以及底稿的客户、合同、分组");
                require("matched".equals(s.fn)||"fallback".equals(s.fn),"请选择仅保留匹配合同，或整组无匹配时保留客户有效流水");
                var inputs=new ArrayList<>(s.keys);
                t.check(s.field);t.check(s.arg);
                inputs.add(s.field);inputs.add(s.arg);
                distinct(inputs).forEach(t::check);
                distinct(s.match).forEach(right::check);
                var fields=new ArrayList<>(t.fields);
                fields.add(name(s.as));
                yield FlowReconciliation.run(this,s,t,right,distinct(fields),TabularReader.MAX_CELLS-cells);
            }
            case "ledger" -> ledger(s,t);
            case "subtotal" -> subtotal(s,t);
            case "formula" -> formula(s,t);
            case "sort" -> {
                t.check(s.field);
                require(List.of("asc","desc","numAsc","numDesc").contains(Objects.toString(s.fn,"")),"请选择排序方式");
                var rows=new ArrayList<>(t.rows);
                boolean numbers=s.fn.startsWith("num");
                boolean descending=s.fn.equals("desc")||s.fn.equals("numDesc");
                var parsed=new IdentityHashMap<Data,BigDecimal>();
                var dates=new IdentityHashMap<Data,java.time.LocalDate>();
                boolean useDates=!numbers;
                if(!numbers)for(var row:rows){
                    Object value=row.values.get(s.field);
                    if(display(value).isEmpty())continue;
                    var date=parseDate(value);
                    if(date==null){useDates=false;break;}
                    dates.put(row,date);
                }
                if(numbers){
                    useDates=rows.stream().map(r->r.values.get(s.field)).filter(v->!display(v).isEmpty())
                            .findFirst().map(v->parseDate(v)!=null).orElse(false);
                    for(var row:rows){
                        Object v=row.values.get(s.field);
                        if(display(v).isEmpty())continue;
                        if(useDates){
                            var d=parseDate(v);
                            require(d!=null,"「"+s.field+"」包含无效日期，请先筛选或补齐");
                            dates.put(row,d);
                        }else parsed.put(row,decimal(v,s.field));
                    }
                }
                boolean sortByDate=useDates;
                rows.sort((a,b)->{
                    String av=display(a.values.get(s.field)),bv=display(b.values.get(s.field));
                    if(av.isEmpty()||bv.isEmpty())return Boolean.compare(av.isEmpty(),bv.isEmpty());
                    int cmp=sortByDate?dates.get(a).compareTo(dates.get(b)):numbers?parsed.get(a).compareTo(parsed.get(b)):av.compareTo(bv);
                    return descending?-cmp:cmp;
                });
                yield new Table(t.fields,rows,List.of("空值排在最后，同值保留原顺序"));
            }
            case "dedup" -> {
                distinct(s.keys).forEach(t::check);
                require("first".equals(s.fn)||"last".equals(s.fn),"请选择重复时保留的行");
                var selected=new HashMap<List<String>,Integer>();
                for(int i=0;i<t.rows.size();i++){
                    var k=key(t.rows.get(i),s.keys);
                    require(!k.contains(""),"去重列含空值，请先筛选或补齐");
                    if("first".equals(s.fn))selected.putIfAbsent(k,i);
                    else selected.put(k,i);
                }
                var kept=selected.values().stream().sorted().map(t.rows::get).toList();
                yield new Table(t.fields,kept,List.of("去除 "+(t.rows.size()-kept.size())+" 行重复记录"));
            }
            case "calc","filter","if" -> transform(s,t);
            case "select" -> project(t,s.metrics);
            default -> throw new IllegalArgumentException("未知加工步骤");
        };
    }
    private Table project(Table t,List<Column> cols) {
        if(cols==null || cols.isEmpty())return t;
        for(var c:cols){require(c!=null,"请选择输出字段");t.check(c.field);}
        var fields=distinct(cols.stream().map(c -> c.as==null||c.as.isBlank()?c.field:c.as).toList());
        var rows=new ArrayList<Data>();
        for(var row:t.rows) {
            var values=new LinkedHashMap<String,Object>();
            for(int i=0;i<cols.size();i++)values.put(fields.get(i),row.values.get(cols.get(i).field));
            rows.add(row.withValues(values));
        }
        return new Table(fields,rows);
    }
    private void put(Map<String,Table> dest,String key,Table table) {
        require(!dest.containsKey(name(key)),"名称重复，请使用不同名称");
        cells+=(long)table.rows.size()*table.fields.size();
        require(table.rows.size()<=MAX_ROWS && cells<=TabularReader.MAX_CELLS,"加工数据过多，请拆分工作簿或减少步骤");
        dest.put(key,table);
    }
    private final java.util.function.BooleanSupplier cancelled;
    private final Overrides overrides;
    public FlowEngine(){this(Overrides.EMPTY);}
    public FlowEngine(Overrides overrides){this(()->false,overrides);}
    public FlowEngine(java.util.function.BooleanSupplier cancelled){this(cancelled,Overrides.EMPTY);}
    public FlowEngine(java.util.function.BooleanSupplier cancelled,Overrides overrides){
        this(cancelled,overrides,false);
    }
    private FlowEngine(java.util.function.BooleanSupplier cancelled,Overrides overrides,boolean inspecting){
        this.cancelled=cancelled;
        this.overrides=Objects.requireNonNull(overrides);
        this.inspecting=inspecting;
    }
    void checkCancelled(){
        if(cancelled.getAsBoolean())throw new java.util.concurrent.CancellationException();
    }
    public Preview run(Plan plan,List<List<Upload>> files) {return run(plan,files,()->{});}
    public Preview run(Plan plan,List<List<Upload>> files,Runnable processing) {
        return runWithStepResolver(plan,files,processing,null);
    }
    /** Resolve references against the real upstream schema, without exposing row values. */
    @FunctionalInterface public interface StepResolver<E extends Exception> {
        Step prepare(int index,Step step,List<String> left,List<String> right)throws E;
    }
    public <E extends Exception> Preview runWithStepResolver(Plan plan,List<List<Upload>> files,Runnable processing,
                                                            StepResolver<E> resolver)throws E {
        require(data.isEmpty(),"请使用新的试算实例");
        String at="方案";
        String error=null;
        try {
            require(plan!=null && plan.sources!=null && !plan.sources.isEmpty() && plan.sources.size()<=16,"请配置 1–16 个数据源");
            require(files!=null && files.size()==plan.sources.size(),"数据源与文件组不一致");
            require(plan.steps!=null && plan.steps.size()<=40 && plan.outputs!=null && plan.outputs.size()<=8,"最多 40 步、8 张输出表");
            for(int i=0;i<plan.sources.size();i++){
                var src=plan.sources.get(i);
                require(src!=null,"请设置数据源");
                at=name(src.name);
                put(data,at,prefix==null?source(src,files.get(i)):prefix.tables.get(at));
            }
            processing.run();
            for(int index=0;index<plan.steps.size();index++) {
                checkCancelled();
                var step=plan.steps.get(index);
                require(step!=null,"请设置步骤");
                at=name(step.name);
                if(resolver!=null)step=resolver.prepare(index,step,List.copyOf(get(step.input).fields),
                        step.right==null||step.right.isBlank()?List.of():List.copyOf(get(step.right).fields));
                if(prefix!=null&&index==reused&&index<prefix.steps.size()&&step.equals(prefix.steps.get(index))){
                    put(data,at,prefix.tables.get(at));
                    if(prefix.checks.containsKey(at))cleanupChecks.put(at,prefix.checks.get(at));
                    reused++;
                    continue;
                }
                try{put(data,at,step(step));}
                catch(IllegalArgumentException ex){
                    if((ex.getCause()==null?ex:ex.getCause()) instanceof InvalidNumber invalid)
                        failedNumber=new FailedNumber(step,invalid.field);
                    throw ex;
                }
            }
            require(!plan.outputs.isEmpty(),"请添加输出表");
            Set<String> sheetNames=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for(var out:plan.outputs){
                require(out!=null,"请设置输出");
                at=name(out.sheet);
                require(at.length()<=31 && at.equals(WorkbookUtil.createSafeSheetName(at)) && sheetNames.add(at),"工作表名称重复、过长或含特殊字符");
                put(outputs,at,project(get(out.input),out.columns));
            }
        } catch (IOException | IllegalArgumentException ex) {error=at+" · "+ex.getMessage();}
        var sourceNames=plan!=null&&plan.sources!=null?plan.sources.stream().filter(Objects::nonNull).map(Source::name).collect(Collectors.toSet()):Set.<String>of();
        return new Preview(data.entrySet().stream().map(e -> e.getValue().sample(e.getKey(),sourceNames.contains(e.getKey()))).toList(),
                outputs.entrySet().stream().map(e -> e.getValue().sample(e.getKey())).toList(),error,null);
    }
    private final boolean inspecting;
    private final Set<String> excludedPrimaryKeys=new HashSet<>();
    int excludedGroupCount(){return excludedPrimaryKeys.size();}
    private final Set<String> unmatchedFormats=new LinkedHashSet<>();
    public static FlowEngine forInspection(Overrides rules){
        return new FlowEngine(()->false,rules,true);
    }
    Set<String> unmatchedFormats(){return Collections.unmodifiableSet(unmatchedFormats);}
    private static final java.util.regex.Pattern NUMERIC_KEY=java.util.regex.Pattern.compile("[0-9]+");
    private static final java.util.regex.Pattern LEADING_ZEROS=java.util.regex.Pattern.compile("^0+(?=\\d)");
    static String normalizedKey(String key){
        String trimmed=key.strip();
        return trimmed.startsWith("0")&&NUMERIC_KEY.matcher(trimmed).matches()
                ?LEADING_ZEROS.matcher(trimmed).replaceFirst(""):trimmed;
    }
    static String splitField(FlowBatch.Split split,String input){
        return input.equals(split.input())||split.keys()==null?split.field():split.keys().getOrDefault(input,split.field());
    }
    // Scan actual rows once per stage, retaining only counts relevant to the primary groups.
    Map<String,Integer> keyCounts(String input,String field,Set<String> wanted,boolean normalize){
        var counts=new HashMap<String,Integer>();
        var table=data.get(input);
        if(table==null||!table.fields.contains(field))return counts;
        for(var row:table.rows){
            String key=display(row.values.get(field));
            if(normalize)key=normalizedKey(key);
            if(wanted.contains(key))counts.merge(key,1,Integer::sum);
        }
        return counts;
    }

    static final int MAX_SPLIT_FILES=2_000;
    static Set<String> splitInputs(Plan plan,boolean layout){
        var inputs=new LinkedHashSet<String>();
        inputs.add(plan.split().input());
        if(layout)plan.bindings().stream().filter(b->!"serial".equals(b.mode())).forEach(b->inputs.add(b.input()));
        else plan.outputs().forEach(o->inputs.add(o.input()));
        return inputs;
    }
    // Partition the actual input to each output, before projection can hide the grouping column.
    // A group engine never carries a reference to any other group's tables.
    Map<String,FlowEngine> partition(Plan plan,boolean layout){
        var split=plan.split();
        var inputs=splitInputs(plan,layout);
        var groups=new LinkedHashMap<String,FlowEngine>();
        // Index by comparison key, but keep the original primary key for filenames and previews.
        var originals=new HashMap<String,String>();
        var excludedMatchKeys=new HashSet<String>();
        for(String key:overrides.excludeGroups())
            excludedMatchKeys.add(overrides.normalizeKeys()?normalizedKey(key):key);
        excludedPrimaryKeys.clear();
        for(String input:inputs){
            var t=get(input);
            boolean main=input.equals(split.input());
            String field=splitField(split,input);
            require(t.fields.contains(field),"请为「"+input+"」选择对应的拆分字段");
            var buckets=new LinkedHashMap<String,List<Data>>();
            for(var row:t.rows){
                checkCancelled();
                String key=display(row.values.get(field));
                String normalized=overrides.normalizeKeys()||inspecting?normalizedKey(key):key;
                String match=overrides.normalizeKeys()?normalized:key;
                if(excludedMatchKeys.contains(match)){
                    if(main)excludedPrimaryKeys.add(match);
                    continue;
                }
                if(overrides.normalizeKeys()||inspecting){
                    if(main){
                        String first=originals.putIfAbsent(normalized,key);
                        if(overrides.normalizeKeys()&&first!=null)key=first;
                    }else if(overrides.normalizeKeys()){
                        key=originals.getOrDefault(normalized,key);
                    }else if(!groups.containsKey(key)&&originals.containsKey(normalized)){
                        // Only diagnosis can set aside a format variant. Trial and export remain strict.
                        unmatchedFormats.add(input);
                        continue;
                    }
                }
                if(key.isBlank()){
                    var origin=row.origins.get(0);
                    var issue=SplitIssue.empty(this,plan,input,field,t);
                    throw new SplitIssue.EmptyKey(issue,origin.file+" 第 "+origin.row+" 行 · 「"+input+"」的拆分字段「"+field+"」存在空值，请先筛选或补齐");
                }
                if(!main&&!groups.containsKey(key)){
                    var origin=row.origins.get(0);
                    throw new IllegalArgumentException(origin.file+" 第 "+origin.row+" 行 · 「"+input+"」含主表未列出的分组，请核对拆分字段或先筛选");
                }
                if(main){
                    groups.computeIfAbsent(key,k->new FlowEngine(cancelled,overrides));
                    require(groups.size()<=MAX_SPLIT_FILES,"一次最多拆分 2000 个文件，请先筛选或分批处理");
                }
                buckets.computeIfAbsent(key,k->new ArrayList<>()).add(row);
            }
            require(!groups.isEmpty(),excludedGroupCount()>0?"所有分组均已被排除，请清除排除规则后重试":"拆分主表没有数据");
            groups.forEach((key,engine)->engine.data.put(input,new Table(t.fields,buckets.getOrDefault(key,List.of()))));
        }
        if(!layout)for(var group:groups.values())for(var out:plan.outputs())
            group.outputs.put(out.sheet,group.project(group.get(out.input),out.columns));
        return groups;
    }

    Map<String,Integer> groupSizes(){
        var counts=new LinkedHashMap<String,Integer>();
        data.forEach((key,t)->counts.put(key,t.rows.size()));
        return counts;
    }
    List<Sample> outputSamples(){
        return outputs.entrySet().stream().map(e->e.getValue().sample(e.getKey())).toList();
    }
    boolean hasColumn(String input,String field){return data.containsKey(input)&&data.get(input).fields.contains(field);}
    String groupValue(String input,String field){
        var table=get(input);
        table.check(field);
        var values=table.rows.stream().map(r->display(r.values.get(field))).distinct().limit(2).toList();
        require(values.size()==1&&!values.get(0).isBlank(),"文件名字段「"+field+"」在同一组内必须有唯一的非空值");
        return values.get(0);
    }
    private String serial;
    public void serial(String value){serial=value;}
    /** Check for completely blank mappings across the full stage without exporting any values. */
    public boolean hasValue(FlowLayout.Binding binding){
        var table=get(binding.input());
        table.check(binding.field());
        if("first".equals(binding.mode()))
            return !table.rows.isEmpty()&&!display(table.rows.get(0).values.get(binding.field())).isBlank();
        return table.rows.stream().anyMatch(row->!display(row.values.get(binding.field())).isBlank());
    }
    public boolean hasMultipleValues(FlowLayout.Binding binding){
        var table=get(binding.input());
        table.check(binding.field());
        return table.rows.stream().map(r->display(r.values.get(binding.field()))).filter(v->!v.isBlank())
                .distinct().limit(2).count()>1;
    }
    List<Object> values(FlowLayout.Binding binding) {
        if("serial".equals(binding.mode())){
            require(serial!=null,"请在导出设置中选择流水号规则");
            return List.of(Objects.toString(binding.field(),"")+serial);
        }
        var table=get(binding.input());
        String field=binding.field();
        table.check(field);
        return switch(binding.mode()){
            case "rows" -> table.rows.stream().map(row->row.values.get(field)).toList();
            case "first" -> Collections.singletonList(table.rows.isEmpty()?null:table.rows.get(0).values.get(field));
            case "sum" -> {
                try{
                    yield List.of(table.rows.stream().map(row->decimal(row.values.get(field),field))
                            .reduce(BigDecimal.ZERO,BigDecimal::add));
                }catch(InvalidNumber invalid){
                    // During a split this engine contains only the failing partition.
                    throw new InvalidSum(invalid,binding,numberIssue(binding.input(),field));
                }
            }
            case "count" -> List.of(BigDecimal.valueOf(table.rows.size()));
            default -> throw new IllegalArgumentException("请选择填入方式");
        };
    }

    static void writeValue(Cell c,Object v) {
        c.setBlank();
        if(v instanceof BigDecimal d && d.stripTrailingZeros().precision()<=15){
            c.setCellValue(d.doubleValue());
            if(c instanceof XSSFCell xc)xc.getCTCell().setV(d.toPlainString());
        } else if(v!=null)c.setCellValue(display(v));
    }

    public WorkbookView outputView() throws IOException {
        try(var book=new XSSFWorkbook()){
            populate(book,100);
            return WorkbookView.read(book,false);
        }
    }
    public byte[] export() throws IOException {
        var out=new ByteArrayOutputStream();
        exportTo(out);
        return out.toByteArray();
    }
    public void exportTo(OutputStream out)throws IOException{
        var book=new SXSSFWorkbook(200);
        try(book){
            book.setCompressTempFiles(true);
            populate(book,MAX_ROWS);
            checkCancelled();
            book.write(out);
        }finally{book.dispose();}
    }
    private static CellStyle bordered(Workbook book){
        var style=book.createCellStyle();
        short grey=IndexedColors.GREY_25_PERCENT.getIndex();
        style.setBorderTop(BorderStyle.THIN);style.setTopBorderColor(grey);
        style.setBorderBottom(BorderStyle.THIN);style.setBottomBorderColor(grey);
        style.setBorderLeft(BorderStyle.THIN);style.setLeftBorderColor(grey);
        style.setBorderRight(BorderStyle.THIN);style.setRightBorderColor(grey);
        return style;
    }
    private static int width(String text){
        return Math.max(10,Math.min(42,text.codePoints().limit(42).map(c->c>=0x2e80?2:1).sum()+3));
    }
    private void populate(Workbook book,int limit) {
        var style=bordered(book);
        var font=book.createFont();font.setBold(true);font.setColor(IndexedColors.WHITE.getIndex());
        style.setFont(font);style.setFillForegroundColor(IndexedColors.DARK_TEAL.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setAlignment(HorizontalAlignment.CENTER);
        var bold=book.createFont();bold.setBold(true);
        var formats=book.createDataFormat();
        var body=new CellStyle[2][3];
        for(int subtotal=0;subtotal<2;subtotal++)for(int kind=0;kind<3;kind++){
            var cell=body[subtotal][kind]=bordered(book);
            if(kind>0)cell.setDataFormat(formats.getFormat(kind==1?"#,##0":"#,##0.00"));
            if(subtotal==1){
                cell.setFont(bold);
                cell.setFillForegroundColor(IndexedColors.LIGHT_TURQUOISE.getIndex());
                cell.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            }
        }
        for(var e:outputs.entrySet()){
            var t=e.getValue();
            var sheet=book.createSheet(e.getKey());
            var h=sheet.createRow(0);
            var widths=new int[t.fields.size()];
            for(int j=0;j<t.fields.size();j++){
                Cell c=h.createCell(j);c.setCellValue(t.fields.get(j));c.setCellStyle(style);
                widths[j]=width(t.fields.get(j));
            }
            sheet.createFreezePane(0,1);
            int i=1;
            for(var row:t.rows){
                if(i>limit)break;
                if(i%256==0)checkCancelled();
                var r=sheet.createRow(i++);
                int j=0;
                for(var f:t.fields){
                    var c=r.createCell(j);
                    var value=row.values.get(f);
                    writeValue(c,value);
                    int kind=value instanceof BigDecimal d&&c.getCellType()==CellType.NUMERIC?(d.scale()>0?2:1):0;
                    c.setCellStyle(body[row.subtotal?1:0][kind]);
                    if(i<=201)widths[j]=Math.max(widths[j],width(display(value)));
                    j++;
                }
            }
            for(int j=0;j<widths.length;j++)sheet.setColumnWidth(j,widths[j]*256);
            if(i>1)sheet.setAutoFilter(new org.apache.poi.ss.util.CellRangeAddress(0,i-1,0,widths.length-1));
        }
    }
}
