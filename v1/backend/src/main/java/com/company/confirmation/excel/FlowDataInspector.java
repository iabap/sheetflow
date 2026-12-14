package com.company.confirmation.excel;

import com.company.confirmation.excel.FlowEngine.*;
import com.company.confirmation.excel.RuntimeOverrides.*;
import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/** The local report may identify a file. Only Summary is allowed across the model boundary. */
public final class FlowDataInspector {
    public record Issue(String severity,String title,String location,String detail,String suggestion) {}
    public record Fix(String id,String kind,String source,String label,String detail,Integer header,String actualField,String targetField) {}
    public record Report(String status,String summary,List<Issue> issues,boolean aiUsed,String modelName,String note,List<Fix> fixes) {
        public Report(String status,String summary,List<Issue> issues,boolean aiUsed,String modelName,String note){
            this(status,summary,issues,aiUsed,modelName,note,List.of());
        }
    }
    public record FileStats(int source,int file,int configuredHeader,int detectedHeader,int columns,int rows,int missing) {}
    public record Finding(String severity,String type,int row) {}
    public record Summary(String status,List<FileStats> files,List<Integer> stageRows,int groups,List<Finding> findings) {}
    public record Inspection(Report local,Summary summary) {}

    private final List<FileStats> files=new ArrayList<>();
    private final List<Issue> issues=new ArrayList<>();
    private final List<Finding> findings=new ArrayList<>();

    private final List<Fix> fixes=new ArrayList<>();
    private FlowDataInspector(){}
    private void add(String severity,String title,String location,String detail,String suggestion,int row){
        issues.add(new Issue(severity,title,location,detail,suggestion));
        // Only literal anomaly types and structural numbers. Even guessed headers can be data rows.
        findings.add(new Finding(severity,title,row));
    }

    public static Inspection inspect(Plan plan,boolean layout,List<List<Upload>> uploads,FlowEngine engine,TrialResult trial){
        return inspect(plan,layout,uploads,engine,trial,Overrides.EMPTY);
    }
    public static Inspection inspect(Plan plan,boolean layout,List<List<Upload>> uploads,FlowEngine engine,TrialResult trial,Overrides rules){
        var inspector=new FlowDataInspector();
        var proposed=new HashMap<>(rules.sources());
        for(int i=0;i<plan.sources().size();i++){
            var source=plan.sources().get(i);
            var required=requiredFields(source.name(),plan,layout);
            var rule=rules.forSource(source.name());
            var headers=new LinkedHashSet<Integer>();
            var schemas=new ArrayList<List<String>>();
            for(int j=0;j<uploads.get(i).size();j++)
                inspector.checkFile(source,i+1,uploads.get(i).get(j),j+1,required,rule,headers,schemas);
            if(headers.size()!=1||schemas.size()!=uploads.get(i).size())continue;
            int row=headers.iterator().next();
            var aliases=new LinkedHashMap<>(rule.aliases());
            if(row!=rule.row(source))inspector.fixes.add(new Fix("header-"+i,"HEADER",source.name(),
                    "表头行改为第 "+row+" 行","数据源「"+source.name()+"」原配置第 "+rule.row(source)+" 行，检测第 "+row+" 行包含所需表头",row,null,null));
            // A source-wide mapping must be unambiguous across every uploaded file in the group.
            var all=schemas.stream().flatMap(List::stream).distinct().toList();
            var unused=all.stream().filter(f->!required.contains(f)&&!aliases.containsValue(f)).toList();
            var missing=required.stream().filter(f->!all.contains(f)).toList();
            for(String field:missing){
                String actual=uniqueMatch(field,unused);
                if(actual==null||aliases.size()>=64||missing.stream().filter(f->matches(f,actual)).count()!=1)continue;
                aliases.put(actual,field);
                inspector.fixes.add(new Fix("alias-"+i+"-"+aliases.size(),"ALIAS",source.name(),"映射「"+actual+"」→「"+field+"」",
                        "数据源「"+source.name()+"」将按模板列名读取，请核对两列含义是否一致。",null,actual,field));
            }
            proposed.put(source.name(),new SourceOverride(row,aliases));
        }
        inspector.checkTrial(plan,engine,trial);
        if(!rules.cleanNumbers()&&trial.error()!=null){
            // A bad header may mask a later numeric failure. Probe locally without writing an export or allocating serials.
            var probe=engine;
            if(!engine.hasCleanableNumber()&&!inspector.fixes.isEmpty()){
                probe=new FlowEngine(new Overrides(proposed,false));
                var trialProbe=probe.run(plan,uploads);
                if(trialProbe.error()==null)checkSums(probe,plan,layout);
            }
            if(probe==engine&&trial.error().contains("非数字"))checkSums(engine,plan,layout);
            if(probe.hasCleanableNumber())inspector.fixes.add(new Fix("numbers","CLEAN_NUMBERS",null,
                    "自动清理数值格式（货币符号与空格）","仅在数值运算时移除货币符号、元和空格，空白和文字仍会报错。",null,null,null));
        }
        int groups=trial instanceof FlowBatch.Trial batch?batch.files().size():0;
        String status=inspector.issues.stream().anyMatch(i->i.severity().equals("error"))?"ERROR":
                inspector.issues.isEmpty()?"PASS":"WARN";
        int fileCount=uploads.stream().mapToInt(List::size).sum();
        String message="已检查 "+fileCount+" 份文件，"+switch(status){
            case "ERROR" -> "试算存在异常，请修复后重试。";
            case "WARN" -> "试算完成，请核对以下提醒。";
            default -> "表头与加工步骤检查通过，可以预览结果。";
        };
        var local=new Report(status,message,List.copyOf(inspector.issues),false,"本地规则引擎","未连接 AI 模型，已由本地规则引擎完成数据体检",List.copyOf(inspector.fixes));
        var summary=new Summary(status,inspector.files,trial.stages().stream().map(Sample::count).toList(),groups,inspector.findings);
        return new Inspection(local,summary);
    }

    private static void checkSums(FlowEngine engine,Plan plan,boolean layout){
        if(!layout||plan.bindings()==null)return;
        for(var binding:plan.bindings())if("sum".equals(binding.mode()))
            engine.invalidNumber(binding.input(),binding.field());
    }

    private static Set<String> requiredFields(String input,Plan plan,boolean layout){
        var fields=new LinkedHashSet<String>();
        for(var step:plan.steps()){
            if("join".equals(step.op()) && input.equals(step.right()))fields.addAll(step.match());
            if(!input.equals(step.input()))continue;
            switch(step.op()){
                case "filter","if","calc" -> {
                    fields.add(step.field());
                    if(!step.constant()&&!Set.of("empty","notEmpty").contains(step.fn()))fields.add(step.arg());
                }
                case "sort" -> fields.add(step.field());
                case "join","dedup" -> fields.addAll(step.keys());
                case "ledger" -> {fields.addAll(step.keys());fields.add(step.field());fields.add(step.arg());}
                case "subtotal" -> {fields.addAll(step.keys());fields.add(step.field());fields.addAll(step.match());}
                case "group" -> {
                    fields.addAll(step.keys());
                    for(var c:step.metrics())if(!"count".equals(c.fn()))fields.add(c.field());
                }
                case "select" -> {if(step.metrics()!=null)step.metrics().forEach(c->fields.add(c.field()));}
                case "formula" -> Pattern.compile("\\[([^\\[\\]]+)]").matcher(step.arg()).results().forEach(m->fields.add(m.group(1)));
            }
        }
        boolean partitioned=false;
        for(var out:plan.outputs())if(input.equals(out.input())){
            if(!layout)partitioned=true;
            if(out.columns()!=null)out.columns().forEach(c->fields.add(c.field()));
        }
        if(plan.bindings()!=null)for(var b:plan.bindings())if(!"serial".equals(b.mode())&&input.equals(b.input())){
            if(layout)partitioned=true;
            fields.add(b.field());
        }
        var split=plan.split();
        if(split!=null){
            if(input.equals(split.input())){
                fields.add(split.field());
                Pattern.compile("\\{([^{}]+)}").matcher(Objects.toString(split.pattern(),"")).results()
                        .map(m->m.group(1)).filter(k->!Set.of("序号","分组","流水号").contains(k)).forEach(fields::add);
            }else if(partitioned)fields.add(split.keys()==null?split.field():split.keys().getOrDefault(input,split.field()));
        }
        return fields;
    }

    private static String stem(String field){
        return field.replace('帐','账').replaceFirst("(?<=.)(编码|代码)$","编号")
                .replaceFirst("^收款金额$","回款金额").replaceFirst("^客户名$","客户名称");
    }
    private static boolean matches(String field,String actual){
        if(stem(field).equals(stem(actual)))return true;
        int n=Math.min(field.length(),actual.length());
        if(field.length()<2||Math.abs(field.length()-actual.length())>1)return false;
        int i=0;
        while(i<n&&field.charAt(i)==actual.charAt(i))i++;
        if(i==n)return true;
        int suffix=n-i-(field.length()==actual.length()?1:0);
        return actual.regionMatches(actual.length()-suffix,field,field.length()-suffix,suffix);
    }
    private static String uniqueMatch(String field,List<String> unused){
        var matches=unused.stream().filter(f->matches(field,f)).limit(2).toList();
        return matches.size()==1?matches.get(0):null;
    }

    private void checkFile(Source src,int index,Upload upload,int file,Set<String> required,SourceOverride rule,
                           Set<Integer> headers,List<List<String>> schemas){
        int effective=rule.row(src);
        String location=src.name()+" · "+upload.name();
        try{
            boolean first=src.sheet()==null||src.sheet().isBlank();
            var hints=FlowEngine.inspect(upload,first?0:null,null);
            int sheet=0;
            if(!first)
                while(sheet<hints.size()&&!hints.get(sheet).sheet().equalsIgnoreCase(src.sheet()))sheet++;
            if(sheet==hints.size()){
                add("error","缺少工作表",location,"找不到「"+src.sheet()+"」。","请检查文件，或将对应工作表改名为「"+src.sheet()+"」。",0);
                return;
            }
            var auto=hints.get(sheet);
            var configured=auto.header()==effective?auto:FlowEngine.inspect(upload,sheet,effective).get(0);
            var current=rule.fields(configured.fields());
            var detected=rule.fields(auto.fields());
            boolean wrong=auto.header()!=effective&&auto.warning()==null&&(configured.warning()!=null||
                    detected.stream().filter(required::contains).count()>current.stream().filter(required::contains).count());
            var fields=wrong?detected:current;
            int row=wrong?auto.header():effective;
            if(wrong||configured.warning()==null){
                headers.add(row);
                schemas.add(fields);
            }
            var missing=new LinkedHashSet<>(required);
            missing.removeAll(fields);
            files.add(new FileStats(index,file,effective,auto.header(),current.size(),configured.rowCount(),
                    (int)required.stream().filter(f->!current.contains(f)).count()));
            if(auto.header()!=effective){
                add(wrong?"error":"warn","表头行可能不匹配",location,"配置表头第 "+effective+" 行，但文件疑似第 "+auto.header()+" 行才是表头。",
                        "请将表头移到第 "+effective+" 行，或在设计台核对表头行设置。",effective);
            }
            if(configured.warning()!=null){
                add("error","无法读取表头",location,"第 "+effective+" 行没有有效的唯一列名。","请补齐列名并删除重复表头。",effective);
                return;
            }
            var unused=fields.stream().filter(name->!required.contains(name)).toList();
            for(String field:missing){
                String near=uniqueMatch(field,unused);
                add("error","缺少必需列",location+" · 第 "+row+" 行","模板需要「"+field+"」。",
                        near==null?"请补充「"+field+"」列，并核对表头所在行。":"请核对后将「"+near+"」改为「"+field+"」。",effective);
            }
        }catch(IOException|RuntimeException ex){
            add("error","文件无法读取",location,"无法识别工作簿结构。","请检查文件格式，支持 .xlsx / .xls / .csv。",0);
        }
    }

    private void checkTrial(Plan plan,FlowEngine engine,TrialResult trial){
        var counts=new HashMap<String,Integer>();
        trial.stages().forEach(s->counts.put(s.name(),s.count()));
        for(var step:plan.steps()){
            if("filter".equals(step.op())&&counts.getOrDefault(step.input(),0)>0&&Objects.equals(counts.get(step.name()),0))
                add("warn","筛选后为 0 行",step.name(),"上游有 "+counts.get(step.input())+" 行，全部被筛除。","请核对筛选条件或编码格式。",0);
            if(trial.error()!=null && counts.containsKey(step.input())&&!counts.containsKey(step.name())){
                var numeric=new LinkedHashSet<String>();
                switch(step.op()){
                    case "calc" -> {
                        if(!Set.of("concat","coalesce").contains(step.fn())){
                            numeric.add(step.field());
                            if(!step.constant())numeric.add(step.arg());
                        }
                    }
                    case "group" -> step.metrics().stream().filter(c->!Set.of("first","count").contains(c.fn()))
                            .forEach(c->numeric.add(c.field()));
                    case "ledger" -> numeric.add(step.field());
                }
                for(String field:numeric)engine.invalidNumber(step.input(),field).ifPresent(o->
                    add("error","数值列为空或格式错误",step.name()+" · "+o.file()+" · 第 "+o.row()+" 行",
                            "「"+field+"」无法用于数值运算。","请补齐空白，删除单位或其他非数值字符。",o.row()));
            }
        }
        if(trial instanceof FlowBatch.Trial batch){
            var empty=new LinkedHashMap<String,Integer>();
            for(var file:batch.files())file.counts().forEach((name,n)->{if(n==0)empty.merge(name,1,Integer::sum);});
            empty.forEach((name,n)->add("warn","部分分组没有明细",name,n+" 个主表分组未匹配到记录。","请核对两表拆分字段及编码格式。",0));
        }
        String error=trial.error();
        if(error==null)return;
        int separator=error.indexOf(" · ");
        String where=separator<0?"输出与版式":error.substring(0,separator);
        if(error.contains("拆分字段")||error.contains("主表未列出")||error.contains("拆分主表"))
            add("error","拆分分组异常",where,error,"请补齐空白拆分字段，确保明细分组在主表中存在。",0);
        else add("error","试算未通过",where,error,"请核对该步骤的输入列和文件格式，修正后重新试算。",0);
    }
}
