package com.company.confirmation.excel;

import java.io.*;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** The preview, save check and ZIP export use the same ordered partition and filenames. */
public final class FlowBatch {
    public record Split(String input,String field,String pattern,Map<String,String> keys) {}
    public record FileInfo(String key,String name,Map<String,Integer> counts) {}
    public record Trial(List<FlowEngine.Sample> stages,List<FlowEngine.Sample> outputs,String error,
                        WorkbookView workbook,List<FileInfo> files,int index) {}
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
        this.template=template;
        bindings=plan.bindings();
        check(template==null||bindings!=null&&!bindings.isEmpty(),"请先标注模板中的取值位置");
        var split=plan.split();
        String pattern=split.pattern()==null||split.pattern().isBlank()?"{序号}_{分组}":split.pattern().strip();
        var literal=TOKEN.matcher(pattern).replaceAll("");
        check(pattern.length()<=160&&!literal.contains("{")&&!literal.contains("}"),"请检查命名规则中的花括号，最多 160 个字符");
        var used=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        engine.partition(plan,template!=null).forEach((key,group)->{
            String filename=filename(pattern,split.input(),key,group,groups.size()+1,used);
            if(template!=null)for(var b:bindings)group.values(b);
            files.add(new FileInfo(key,filename,group.groupSizes()));
            groups.add(group);
        });
    }

    private static String filename(String pattern,String input,String key,FlowEngine group,int n,Set<String> used){
        var result=new StringBuilder();
        var matcher=TOKEN.matcher(pattern);
        int cursor=0;
        while(matcher.find()){
            String token=matcher.group(1);
            result.append(pattern,cursor,matcher.start()).append(switch(token){
                case "序号" -> String.format(Locale.ROOT,"%03d",n);
                case "分组" -> key;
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
    public byte[] archive() throws IOException {
        var out=new ByteArrayOutputStream();
        long size=0;
        try(var zip=new ZipOutputStream(out)){
            zip.setLevel(0);
            for(int i=0;i<files.size();i++){
                var group=groups.get(i);
                var file=files.get(i);
                byte[] content=template==null?group.export():template.fill(group,bindings);
                size+=content.length;
                check(size<=64L*1024*1024,"生成的 Excel 合计超过 64 MB，请分批导出");
                zip.putNextEntry(new ZipEntry(file.name()));
                zip.write(content);
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
