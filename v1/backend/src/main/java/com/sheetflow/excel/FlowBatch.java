package com.sheetflow.excel;

import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.text.Normalizer;
import java.util.*;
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
    public int size(){return files.size();}
    public FlowBatch(FlowEngine engine,FlowEngine.Plan plan,FlowLayout template,java.util.function.IntFunction<List<String>> serials){
        this.template=template;
        bindings=plan.bindings();
        check(template==null||bindings!=null&&!bindings.isEmpty(),"请先标注模板中的取值位置");
        var split=plan.split();
        String pattern=split.pattern()==null||split.pattern().isBlank()?"{序号}_{分组}":split.pattern().strip();
        var literal=TOKEN.matcher(pattern).replaceAll("");
        check(pattern.length()<=160&&!literal.contains("{")&&!literal.contains("}"),"请检查命名规则中的花括号，最多 160 个字符");
        var used=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var partition=engine.partition(plan,template!=null);
        numbers=serials.apply(partition.size());
        check(!pattern.contains("{流水号}")||!numbers.isEmpty(),"请在导出设置中选择流水号规则");
        partition.forEach((key,group)->{
            String serial=numbers.isEmpty()?null:numbers.get(groups.size());
            group.serial(serial);
            String filename=filename(pattern,split.input(),key,group,groups.size()+1,used,serial);
            var sums=new LinkedHashMap<String,BigDecimal>();
            if(template!=null)for(var b:bindings){
                var values=group.values(b);
                if("sum".equals(b.mode()))sums.merge(b.input(),(BigDecimal)values.get(0),BigDecimal::add);
            }
            files.add(new FileInfo(key,filename,group.groupSizes(),sums));
            groups.add(group);
        });
    }

    private static String filename(String pattern,String input,String key,FlowEngine group,int n,Set<String> used,String serial){
        var result=new StringBuilder();
        var matcher=TOKEN.matcher(pattern);
        int cursor=0;
        while(matcher.find()){
            String token=matcher.group(1);
            result.append(pattern,cursor,matcher.start()).append(switch(token){
                case "序号" -> String.format(Locale.ROOT,"%03d",n);
                case "分组" -> key;
                case "流水号" -> serial;
                default -> group.groupValue(input,token);
            });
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
        return new Trial(full.stages(),template==null?group.outputSamples():full.outputs(),null,
                template==null?group.outputView():template.preview(group,bindings),files,index);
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
