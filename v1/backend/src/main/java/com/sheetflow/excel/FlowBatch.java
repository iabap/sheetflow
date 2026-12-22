package com.sheetflow.excel;

import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** The preview, save check and ZIP export use the same ordered partition and filenames. */
public final class FlowBatch {
    public record Split(String input,String field,String pattern,Map<String,String> keys,String serialRule) {
        public Split(String input,String field,String pattern,Map<String,String> keys){this(input,field,pattern,keys,null);}
    }
    public record FileInfo(String key,String name,Map<String,Integer> counts,
                           @com.fasterxml.jackson.annotation.JsonIgnore Map<String,BigDecimal> sums) {
        public FileInfo(String key,String name,Map<String,Integer> counts){this(key,name,counts,Map.of());}
    }
    public record Trial(List<FlowEngine.Sample> stages,List<FlowEngine.Sample> outputs,String error,
                        WorkbookView workbook,List<FileInfo> files,int index) implements FlowEngine.TrialResult {}
    private static final Pattern TOKEN=Pattern.compile("\\{([^{}]+)}");
    private static final Pattern WIDTH=Pattern.compile("0?([1-9]|[1-5][0-9]|60)");
    private static final Set<String> SPECIAL=Set.of("序号","分组","流水号");
    private static final Pattern INVALID=Pattern.compile("[\\p{Cc}\\p{Cf}<>:\"/\\\\|?*]");
    private static final Pattern RESERVED=Pattern.compile("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?$");
    private final List<FileInfo> files=new ArrayList<>();
    private final List<FlowEngine> groups=new ArrayList<>();
    private final FlowLayout template;
    private final List<FlowLayout.Binding> bindings;
    private static void check(boolean value,String message){
        if(!value)throw new IllegalArgumentException(message);
    }

    public FlowBatch(FlowEngine engine,FlowEngine.Plan plan,FlowLayout template){
        this(engine,plan,template,n->List.of());
    }
    private final List<String> numbers;
    public List<String> numbers(){return numbers;}
    public byte[] workbook(int index)throws IOException{
        var group=groups.get(index);
        return template==null?group.export():template.fill(group,bindings);
    }
    public int size(){return files.size();}
    List<FlowEngine> auditGroups(){return Collections.unmodifiableList(groups);}
    public record HeaderCoverage(int empty,int mixed){}
    /** Check the actual rows in each file without exposing a group or a cell value. */
    public HeaderCoverage headerCoverage(FlowLayout.Binding binding){
        int empty=0,mixed=0;
        for(var group:groups){
            group.checkCancelled();
            if(!group.hasValue(binding))empty++;
            if(group.hasMultipleValues(binding))mixed++;
        }
        return new HeaderCoverage(empty,mixed);
    }
    public int filesWithEmptyDetails(){
        var bands=new LinkedHashMap<String,List<FlowLayout.Binding>>();
        for(var mark:bindings)if("rows".equals(mark.mode()))
            bands.computeIfAbsent(mark.sheet()+"!"+mark.cell().replaceAll("[A-Z]",""),k->new ArrayList<>()).add(mark);
        int empty=0;
        for(var group:groups){
            group.checkCancelled();
            if(bands.values().stream().anyMatch(band->band.stream().noneMatch(group::hasValue)))empty++;
        }
        return empty;
    }
    public FlowBatch(FlowEngine engine,FlowEngine.Plan plan,FlowLayout template,java.util.function.IntFunction<List<String>> serials){
        this.template=template;
        bindings=plan.bindings();
        check(template==null||bindings!=null&&!bindings.isEmpty(),"请先标注模板中的取值位置");
        var split=plan.split();
        String pattern=split.pattern()==null||split.pattern().isBlank()?"{序号}_{分组}":split.pattern().strip();
        var literal=TOKEN.matcher(pattern).replaceAll("");
        check(pattern.length()<=160&&!literal.contains("{")&&!literal.contains("}"),"请检查命名规则中的花括号，最多 160 个字符");
        var tokens=new HashMap<String,NameToken>();
        TOKEN.matcher(pattern).results().forEach(m->tokens.computeIfAbsent(m.group(1),
                raw->NameToken.parse(raw,name->engine.hasColumn(split.input(),name))));
        var used=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var partition=engine.partition(plan,template!=null);
        numbers=serials.apply(partition.size());
        check(!numbers.isEmpty()||tokens.values().stream().noneMatch(t->t.field().equals("流水号")),"请在导出设置中选择流水号规则");
        partition.forEach((key,group)->{
            String serial=numbers.isEmpty()?null:numbers.get(groups.size());
            group.serial(serial);
            String filename=filename(pattern,tokens,split.input(),key,group,groups.size()+1,used,serial);
            var sums=new LinkedHashMap<String,BigDecimal>();
            if(template!=null)for(var b:bindings){
                var values=group.values(b);
                if("sum".equals(b.mode()))sums.merge(b.input(),(BigDecimal)values.get(0),BigDecimal::add);
            }
            files.add(new FileInfo(key,filename,group.groupSizes(),sums));
            groups.add(group);
        });
    }

    // An exact legacy header such as "批次:02" wins over the formatting suffix.
    private static String tokenName(String raw,Predicate<String> known){
        int colon=raw.lastIndexOf(':');
        return colon<0||known.test(raw)?raw:raw.substring(0,colon);
    }
    static Set<String> namingFields(String pattern,Predicate<String> known){
        var result=new LinkedHashSet<String>();
        TOKEN.matcher(Objects.toString(pattern,"")).results().map(m->tokenName(m.group(1),known))
                .filter(name->!SPECIAL.contains(name)&&!name.isBlank()).forEach(result::add);
        return result;
    }
    public static String localPattern(String pattern,Map<String,String> columns){
        if(columns.isEmpty())return pattern;
        return TOKEN.matcher(pattern).replaceAll(m->{
            String raw=m.group(1),field=tokenName(raw,columns::containsKey);
            String local=SPECIAL.contains(field)?field:columns.getOrDefault(field,field);
            return Matcher.quoteReplacement("{"+local+raw.substring(field.length())+"}");
        });
    }
    private record NameToken(String field,int width){
        static NameToken parse(String raw,Predicate<String> known){
            String field=tokenName(raw,known);
            int width=field.equals("序号")?3:0;
            if(field.length()!=raw.length()){
                var digits=WIDTH.matcher(raw.substring(field.length()+1));
                check(!field.isBlank()&&digits.matches(),"文件名补零位数应为 1 至 60，例如 {分组:02}");
                width=Integer.parseInt(digits.group(1));
            }
            check(SPECIAL.contains(field)||known.test(field),"文件名引用了拆分主表中不存在的列，请核对列名「"+field+"」");
            return new NameToken(field,width);
        }
        String format(String value){
            // Identifiers are text. Never parse them as numbers or discard existing zeroes.
            if(value.length()>=width||!value.matches("[0-9]+"))return value;
            return "0".repeat(width-value.length())+value;
        }
    }
    private static String filename(String pattern,Map<String,NameToken> tokens,String input,String key,FlowEngine group,int n,Set<String> used,String serial){
        var result=new StringBuilder();
        var matcher=TOKEN.matcher(pattern);
        int cursor=0;
        while(matcher.find()){
            var token=tokens.get(matcher.group(1));
            String value=switch(token.field()){
                case "序号" -> Integer.toString(n);
                case "分组" -> key;
                case "流水号" -> serial;
                default -> group.groupValue(input,token.field());
            };
            result.append(pattern,cursor,matcher.start()).append(token.format(value));
            cursor=matcher.end();
        }
        result.append(pattern.substring(cursor));
        String base=Normalizer.normalize(result,Normalizer.Form.NFC).strip().replaceFirst("(?i)\\.xlsx$","");
        base=INVALID.matcher(base).replaceAll("_").replaceAll("^[. ]+|[. ]+$","");
        check(!base.isBlank(),"文件名不能为空");
        if(base.codePointCount(0,base.length())>60)base=base.substring(0,base.offsetByCodePoints(0,60)).replaceAll("[. ]+$","");
        if(RESERVED.matcher(base).matches())base="_"+base;
        String name=base+".xlsx";
        for(int i=2;!used.add(name);i++)name=base+"_"+i+".xlsx";
        return name;
    }

    public Trial preview(FlowEngine.Preview full,int index) throws IOException {
        check(index>=0&&index<files.size(),"请选择有效的预览文件");
        FlowEngine group=groups.get(index);
        return withView(full,index,template==null?group.outputView():template.preview(group,bindings));
    }
    public Trial withView(FlowEngine.Preview full,int index,WorkbookView view){
        return new Trial(full.stages(),template==null?groups.get(index).outputSamples():full.outputs(),null,view,files,index);
    }
    @FunctionalInterface
    public interface ProgressCallback {void update(int done,int total,String currentFile);}
    private static final long LIMIT=256L*1024*1024;
    private static final class Limited extends FilterOutputStream {
        long size;
        Limited(OutputStream out){super(out);}
        private void count(int n)throws IOException{
            if((size+=n)>LIMIT)throw new IOException("生成的 Excel 合计超过 256 MB，请分批导出");
        }
        public void write(int b)throws IOException{count(1);out.write(b);}
        public void write(byte[] b,int off,int len)throws IOException{count(len);out.write(b,off,len);}
    }
    public byte[] archive() throws IOException {
        Path temp=Files.createTempFile("flow-",".zip");
        try{
            archiveTo(temp,(done,total,file)->{},()->false);
            return Files.readAllBytes(temp);
        }finally{Files.deleteIfExists(temp);}
    }
    public void archiveTo(Path targetZip,ProgressCallback progress,BooleanSupplier cancelled)throws IOException{
        Path temp=Files.createTempFile(targetZip.toAbsolutePath().getParent(),".batch-",".tmp");
        try{
            try(var out=new BufferedOutputStream(Files.newOutputStream(temp));
                var zip=new ZipOutputStream(new Limited(out))){
                zip.setLevel(0);
                var entries=new Limited(zip);
                for(int i=0;i<files.size();i++){
                    if(cancelled.getAsBoolean())throw new CancellationException();
                    var group=groups.get(i);
                    String name=files.get(i).name();
                    zip.putNextEntry(new ZipEntry(name));
                    if(template==null)group.exportTo(entries);
                    else template.fillTo(group,bindings,entries);
                    zip.closeEntry();
                    progress.update(i+1,files.size(),name);
                }
            }
            if(cancelled.getAsBoolean())throw new CancellationException();
            Files.move(temp,targetZip,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(temp);}
    }
}
