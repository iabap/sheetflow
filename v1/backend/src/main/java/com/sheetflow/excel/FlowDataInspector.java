package com.sheetflow.excel;

import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.RuntimeOverrides.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.*;
import java.util.stream.Collectors;
import java.util.regex.Pattern;

/** The local report may identify a file. Only Summary is allowed across the model boundary. */
public final class FlowDataInspector {
    public record Amounts(BigDecimal left,BigDecimal right,BigDecimal difference) {}
    public record Evidence(String key,String label,String category,String detail,String metric,
                           @com.fasterxml.jackson.annotation.JsonIgnore Amounts amounts) {
        public Evidence(String key,String label,String category,String detail,String metric){
            this(key,label,category,detail,metric,null);
        }
    }
    public record Action(String kind,String label,String detail,List<String> groupKeys) {}
    public record Issue(String severity,String title,String location,String detail,String suggestion,List<Evidence> items,Action action) {
        public Issue(String severity,String title,String location,String detail,String suggestion,List<Evidence> items){
            this(severity,title,location,detail,suggestion,items,null);
        }
        public Issue(String severity,String title,String location,String detail,String suggestion){
            this(severity,title,location,detail,suggestion,List.of());
        }
    }
    public record StageStat(String name,String kind,int rows,Integer delta,String note) {}
    public record Overview(int fileCount,int groupCount,int matchedGroups,Integer reconciledGroups,
                           List<StageStat> funnel,List<String> highlights) {}
    public record Fix(String id,String kind,String source,String label,String detail,Integer header,String actualField,String targetField) {}
    public record Report(String status,String summary,List<Issue> issues,boolean aiUsed,String modelName,String note,List<Fix> fixes,Overview overview) {
        public Report(String status,String summary,List<Issue> issues,boolean aiUsed,String modelName,String note,List<Fix> fixes){
            this(status,summary,issues,aiUsed,modelName,note,fixes,null);
        }
        public Report(String status,String summary,List<Issue> issues,boolean aiUsed,String modelName,String note){
            this(status,summary,issues,aiUsed,modelName,note,List.of());
        }
    }
    public record FileStats(int source,int file,int configuredHeader,int detectedHeader,int columns,int rows,int missing) {}
    public record Finding(String severity,String type,int row,int affectedGroups,int totalGroups,
                          int filteredOut,int formatMismatch,int absentInSource) {
        public Finding(String severity,String type,int row){this(severity,type,row,0,0,0,0,0);}
    }
    public record Summary(String status,List<FileStats> files,List<Integer> stageRows,int groups,List<Finding> findings,
                          int matchedGroups,Integer reconciledGroups) {
        @com.fasterxml.jackson.annotation.JsonProperty public int sourceRows(){return files.stream().mapToInt(FileStats::rows).sum();}
        public Summary(String status,List<FileStats> files,List<Integer> stageRows,int groups,List<Finding> findings){
            this(status,files,stageRows,groups,findings,groups,null);
        }
    }
    public record Inspection(Report local,Summary summary) {}

    private final List<FileStats> files=new ArrayList<>();
    private final List<Issue> issues=new ArrayList<>();
    private final List<Finding> findings=new ArrayList<>();

    private final List<Fix> fixes=new ArrayList<>();
    private final int evidenceLimit;
    private FlowDataInspector(int evidenceLimit){this.evidenceLimit=evidenceLimit;}
    private void add(String severity,String title,String location,String detail,String suggestion,int row){
        issues.add(new Issue(severity,title,location,detail,suggestion));
        // Only literal anomaly types and structural numbers. Even guessed headers can be data rows.
        findings.add(new Finding(severity,title,row));
    }

    public static Inspection inspect(Plan plan,boolean layout,List<List<Upload>> uploads,FlowEngine engine,TrialResult trial){
        return inspect(plan,layout,uploads,engine,trial,Overrides.EMPTY);
    }
    public static Inspection inspect(Plan plan,boolean layout,List<List<Upload>> uploads,FlowEngine engine,TrialResult trial,Overrides rules){
        return inspect(plan,layout,uploads,engine,trial,rules,50);
    }
    public static Inspection inspectFull(Plan plan,boolean layout,List<List<Upload>> uploads,FlowEngine engine,TrialResult trial,Overrides rules){
        return inspect(plan,layout,uploads,engine,trial,rules,Integer.MAX_VALUE);
    }
    private static Inspection inspect(Plan plan,boolean layout,List<List<Upload>> uploads,FlowEngine engine,TrialResult trial,Overrides rules,int limit){
        var inspector=new FlowDataInspector(limit);
        var proposed=new HashMap<>(rules.sources());
        for(int i=0;i<plan.sources().size();i++){
            var source=plan.sources().get(i);
            var required=requiredFields(source.name(),plan,layout,engine);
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
        var lineage=new Lineage(plan);
        inspector.checkTrial(plan,engine,trial,lineage);
        int fileCount=uploads.stream().mapToInt(List::size).sum();
        var overview=inspector.overview(plan,layout,engine,trial,rules,lineage,fileCount);
        if(!rules.cleanNumbers()&&trial.error()!=null){
            // A bad header may mask a later numeric failure. Probe locally without writing an export or allocating serials.
            var probe=engine;
            if(!engine.hasCleanableNumber()&&!inspector.fixes.isEmpty()){
                probe=new FlowEngine(new Overrides(proposed,false,rules.normalizeKeys(),rules.excludeGroups()));
                var trialProbe=probe.run(plan,uploads);
                if(trialProbe.error()==null)checkSums(probe,plan,layout);
            }
            if(probe==engine&&trial.error().contains("非数字"))checkSums(engine,plan,layout);
            if(probe.hasCleanableNumber())inspector.fixes.add(new Fix("numbers","CLEAN_NUMBERS",null,
                    "自动清理数值格式（货币符号与空格）","仅在数值运算时移除货币符号、元和空格，空白和文字仍会报错。",null,null,null));
        }
        String status=inspector.issues.stream().anyMatch(i->i.severity().equals("error"))?"ERROR":
                inspector.issues.isEmpty()?"PASS":"WARN";
        String message="已检查 "+fileCount+" 份文件，"+switch(status){
            case "ERROR" -> "试算存在异常，请修复后重试。";
            case "WARN" -> engine.unmatchedFormats().isEmpty()?"试算完成，请核对以下提醒。":"请先核对未匹配的拆分键，再重新试算。";
            default -> "表头与加工步骤检查通过，可以预览结果。";
        };
        var local=new Report(status,message,List.copyOf(inspector.issues),false,"本地规则引擎","未连接 AI 模型，已由本地规则引擎完成数据体检",List.copyOf(inspector.fixes),overview);
        var summary=new Summary(status,inspector.files,trial.stages().stream().map(Sample::count).toList(),overview.groupCount(),inspector.findings,overview.matchedGroups(),overview.reconciledGroups());
        return new Inspection(local,summary);
    }

    private static void checkSums(FlowEngine engine,Plan plan,boolean layout){
        if(!layout||plan.bindings()==null)return;
        for(var binding:plan.bindings())if("sum".equals(binding.mode()))
            engine.invalidNumber(binding.input(),binding.field());
    }

    private static Set<String> requiredFields(String input,Plan plan,boolean layout,FlowEngine engine){
        var fields=new LinkedHashSet<String>();
        for(var step:plan.steps()){
            if(("join".equals(step.op())||"reconcile".equals(step.op())) && input.equals(step.right()))fields.addAll(step.match());
            if(!input.equals(step.input()))continue;
            switch(step.op()){
                case "filter","if","calc" -> {
                    fields.add(step.field());
                    if(!step.constant()&&!Set.of("empty","notEmpty").contains(step.fn()))fields.add(step.arg());
                }
                case "sort" -> fields.add(step.field());
                case "join","dedup" -> fields.addAll(step.keys());
                case "ledger","reconcile" -> {fields.addAll(step.keys());fields.add(step.field());fields.add(step.arg());if("ledger".equals(step.op())&&"columns".equals(step.fn())&&step.match()!=null)fields.addAll(step.match());}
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
                fields.addAll(FlowBatch.namingFields(split.pattern(),name->engine.hasColumn(input,name)));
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
            String msg=ex.getMessage();
            String detail=msg!=null&&!msg.isBlank()&&msg.length()<=160&&msg.chars().anyMatch(ch->ch>127)?msg:"无法识别工作簿结构。";
            add("error","文件无法读取",location,detail,"请检查文件格式，支持 .xlsx / .xls / .csv。",0);
        }
    }

    private void checkTrial(Plan plan,FlowEngine engine,TrialResult trial,Lineage lineage){
        var counts=new HashMap<String,Integer>();
        trial.stages().forEach(s->counts.put(s.name(),s.count()));
        var bound=trial instanceof FlowBatch.Trial batch&&!batch.files().isEmpty()
                ?batch.files().get(0).counts().keySet():Set.<String>of();
        for(var step:plan.steps()){
            if("filter".equals(step.op())&&!lineage.branch(step.name())&&!bound.contains(step.name())
                    &&counts.getOrDefault(step.input(),0)>0&&Objects.equals(counts.get(step.name()),0))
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
                    case "ledger","reconcile" -> {numeric.add(step.field());if("ledger".equals(step.op())&&"columns".equals(step.fn())&&step.match()!=null)numeric.addAll(step.match());}
                }
                for(String field:numeric)engine.invalidNumber(step.input(),field).ifPresent(o->
                    add("error","数值列为空或格式错误",step.name()+" · "+o.file()+" · 第 "+o.row()+" 行",
                            "「"+field+"」无法用于数值运算。","请补齐空白，删除单位或其他非数值字符。",o.row()));
            }
        }
        String error=trial.error();
        if(error==null)return;
        int separator=error.indexOf(" · ");
        String where=separator<0?"输出与版式":error.substring(0,separator);
        if(error.contains("拆分字段")||error.contains("主表未列出")||error.contains("拆分主表"))
            add("error","拆分分组异常",where,error,"请补齐空白拆分字段，确保明细分组在主表中存在。",0);
        else add("error","试算未通过",where,error,"请核对该步骤的输入列和文件格式，修正后重新试算。",0);
    }

    // The left input owns the stage's key and sum family. Both inputs contribute ancestry.
    private static final class Lineage {
        final Map<String,Step> steps=new LinkedHashMap<>();
        final Map<String,Set<String>> ancestors=new HashMap<>();
        final Map<String,String> roots=new HashMap<>();
        final FlowBatch.Split split;
        Lineage(Plan plan){
            split=plan.split();
            for(var step:plan.steps()){
                steps.put(step.name(),step);
                var parents=new LinkedHashSet<String>();
                include(parents,step.input());
                if(Set.of("join","append","reconcile").contains(step.op()))include(parents,step.right());
                ancestors.put(step.name(),parents);
                roots.put(step.name(),root(step.input()));
            }
        }
        void include(Set<String> parents,String input){
            parents.add(input);
            parents.addAll(ancestors.getOrDefault(input,Set.of()));
        }
        String root(String stage){return roots.getOrDefault(stage,stage);}
        boolean descends(String stage,String parent){return ancestors.getOrDefault(stage,Set.of()).contains(parent);}
        boolean branch(String stage){return split!=null&&descends(stage,split.input());}

        // Trace key aliases backwards through projections, even for unbound intermediate stages.
        Map<String,String> fields(String stage){
            var fields=new LinkedHashMap<String,String>();
            String field=FlowEngine.splitField(split,stage);
            while(stage!=null&&!fields.containsKey(stage)){
                if(split.keys()!=null&&split.keys().containsKey(stage))field=FlowEngine.splitField(split,stage);
                fields.put(stage,field);
                var step=steps.get(stage);
                if(step==null)break;
                if("select".equals(step.op())&&step.metrics()!=null)
                    for(var col:step.metrics())if(field.equals(col.as())){field=col.field();break;}
                stage=step.input();
            }
            return fields;
        }
    }

    private Overview overview(Plan plan,boolean layout,FlowEngine engine,TrialResult trial,Overrides rules,Lineage lineage,int fileCount){
        var files=trial instanceof FlowBatch.Trial batch?batch.files():List.<FlowBatch.FileInfo>of();
        int total=files.size();
        var missing=new LinkedHashMap<String,Set<String>>();
        for(var file:files)file.counts().forEach((stage,count)->{
            if(count==0)missing.computeIfAbsent(stage,k->new LinkedHashSet<>()).add(file.key());
        });
        var funnel=new ArrayList<StageStat>();
        var coverage=new ArrayList<String>();
        var counts=new HashMap<String,Integer>();
        var unmatched=new HashSet<String>();
        var downstream=new LinkedHashMap<String,List<String>>();
        var keys=new LinkedHashSet<String>();
        files.forEach(file->keys.add(matchKey(file.key(),rules.normalizeKeys())));
        boolean independent=false;
        for(var sample:trial.stages()){
            String name=sample.name();
            counts.put(name,sample.count());
            var step=lineage.steps.get(name);
            boolean branch=lineage.branch(name);
            Integer delta=null;
            if(step!=null&&Set.of("filter","dedup").contains(step.op())&&counts.containsKey(step.input()))
                delta=sample.count()-counts.get(step.input());
            String note="";
            boolean bound=total>0&&files.get(0).counts().containsKey(name);
            var gaps=missing.getOrDefault(name,Set.of());
            if(branch&&total>0){
                int covered=total-gaps.size();
                if(!bound){
                    var field=FlowEngine.splitField(plan.split(),name);
                    covered=engine.keyCounts(name,field,keys,rules.normalizeKeys()).size();
                }
                note=covered+" / "+total+" 组有数据";
                coverage.add(name+" "+covered+"/"+total+" 组");
            }else if(bound&&!name.equals(plan.split().input())){
                independent=true;
                unmatched.addAll(gaps);
                if(!gaps.isEmpty()){
                    // Traverse in execution order, independent of output/binding order.
                    var owner=downstream.keySet().stream().filter(a->lineage.descends(name,a)&&gaps.equals(missing.get(a)))
                            .findFirst().orElse(null);
                    if(owner==null)downstream.put(name,new ArrayList<>());
                    else downstream.get(owner).add(name);
                }
            }
            funnel.add(new StageStat(name,step==null?"SOURCE":branch?"BRANCH":"STEP",sample.count(),delta,note));
        }
        downstream.forEach((name,affected)->missingIssue(engine,lineage,name,affected,files,missing.get(name),rules));
        boolean format=findings.stream().anyMatch(f->f.formatMismatch()>0);
        if(!engine.unmatchedFormats().isEmpty()&&!format)
            add("warn","拆分键格式不一致",String.join("、",engine.unmatchedFormats()),
                    "部分记录仅在忽略前导零与空格后匹配，本次体检未计入这些记录。","核实编码含义后应用拆分键对齐，再核对合计。",0);
        if(!rules.normalizeKeys()&&(format||!engine.unmatchedFormats().isEmpty()))
            fixes.add(new Fix("normalize-keys","NORMALIZE_KEYS",null,"自动对齐拆分键格式（忽略前导零与空格）",
                    "仅在按分组匹配时忽略纯数字编码的前导零与首尾空格，不修改原始显示值。",null,null,null));
        int matched=total-unmatched.size();
        var highlights=new ArrayList<String>();
        highlights.add("导入 "+fileCount+" 份文件"+(total>0?" · 拆分 "+total+" 份":""));
        if(!rules.excludeGroups().isEmpty())highlights.add("本次已手动排除 "+engine.excludedGroupCount()+" 个分组");
        if(independent)highlights.add("跨表完整匹配 "+matched+" / "+total+" 组");
        Integer reconciled=total>0&&layout&&plan.bindings()!=null?reconcile(plan,lineage,files,highlights):null;
        if(reconciled!=null)highlights.add(reconciled==total?"跨表金额勾稽全部一致（"+total+" / "+total+" 组）":
                "跨表金额勾稽一致 "+reconciled+" / "+total+" 组");
        if(!coverage.isEmpty())highlights.add("条件分支覆盖："+String.join("、",coverage.subList(0,Math.min(3,coverage.size())))+
                (coverage.size()>3?"等 "+coverage.size()+" 个分支":""));
        return new Overview(fileCount,total,matched,reconciled,funnel,highlights);
    }

    private static String label(FlowBatch.FileInfo file){return file.name().replaceFirst("(?i)\\.xlsx$","");}
    private static String matchKey(String key,boolean normalize){return normalize?FlowEngine.normalizedKey(key):key;}
    private void missingIssue(FlowEngine engine,Lineage lineage,String name,List<String> affected,
                              List<FlowBatch.FileInfo> files,Set<String> gaps,Overrides rules){
        var fields=lineage.fields(name);
        var chain=new ArrayList<>(fields.keySet());
        Collections.reverse(chain);
        String root=chain.get(0);
        var wanted=new HashSet<String>();
        var normalized=new HashSet<String>();
        for(String key:gaps){
            wanted.add(matchKey(key,rules.normalizeKeys()));
            normalized.add(FlowEngine.normalizedKey(key));
        }
        var raw=engine.keyCounts(root,fields.get(root),wanted,rules.normalizeKeys());
        var similar=rules.normalizeKeys()?raw:engine.keyCounts(root,fields.get(root),normalized,true);
        var dropped=new LinkedHashMap<String,String>();
        var previous=raw;
        for(String stage:chain.subList(1,chain.size())){
            var current=engine.keyCounts(stage,fields.get(stage),wanted,rules.normalizeKeys());
            for(String key:previous.keySet())if(!current.containsKey(key))dropped.put(key,stage);
            previous=current;
        }
        int filtered=0,format=0,absent=0;
        var items=new ArrayList<Evidence>();
        for(var file:files){
            if(!gaps.contains(file.key()))continue;
            String key=matchKey(file.key(),rules.normalizeKeys());
            int exact=raw.getOrDefault(key,0);
            int near=similar.getOrDefault(FlowEngine.normalizedKey(key),0);
            String category,detail,metric;
            if(exact>0){
                filtered++;
                category="FILTERED_OUT";
                detail="原表「"+root+"」有 "+exact+" 行，在步骤「"+dropped.getOrDefault(key,name)+"」被全部筛除";
                metric="原表 "+exact+" 行";
            }else if(near>0){
                format++;
                category="KEY_FORMAT";
                detail="原表「"+root+"」有 "+near+" 行疑似编码格式差异（如前导零或空格）";
                metric="格式差异";
            }else{
                absent++;
                category="ABSENT_IN_SOURCE";
                detail="原表「"+root+"」中未查到该分组，可能未导出或本期无发生额";
                metric="原表 0 行";
            }
            if(items.size()<evidenceLimit)items.add(new Evidence(file.key(),label(file),category,detail,metric));
        }
        var breakdown=new StringJoiner(" · ");
        var advice=new StringBuilder();
        if(filtered>0){
            breakdown.add("步骤筛除 "+filtered+" 组");
            advice.append("核对「").append(String.join("」「",new LinkedHashSet<>(dropped.values()))).append("」的筛选条件及被排除的记录。");
        }
        if(format>0){
            breakdown.add("格式差异 "+format+" 组");
            advice.append("确认前导零不区分分组后，应用拆分键格式对齐并重新试算。");
        }
        if(absent>0){
            breakdown.add("原表缺失 "+absent+" 组");
            advice.append("检查「").append(root).append("」的导出范围，确认缺失分组本期是否有记录。");
        }
        String title="部分分组没有明细";
        String detail="按「"+lineage.split.field()+"」↔「"+fields.get(name)+"」匹配，共 "+gaps.size()+" / "+files.size()+" 个分组在「"+name+"」中无记录（"+breakdown+"）。"+
                (affected.isEmpty()?"":"同时影响下游「"+String.join("」「",affected)+"」。");
        Action action=gaps.size()<files.size()&&gaps.stream().allMatch(RuntimeOverrides::validGroupKey)
                ?new Action("EXCLUDE_GROUPS","采纳：排除这 "+gaps.size()+" 个无明细分组并重算",
                    "仅对本次运行生效，导出其余 "+(files.size()-gaps.size())+" 个完整匹配分组，不修改原模板。",List.copyOf(gaps)):null;
        issues.add(new Issue("warn",title,name,detail,advice.toString(),items,action));
        findings.add(new Finding("warn",title,0,gaps.size(),files.size(),filtered,format,absent));
    }

    private record Difference(FlowBatch.FileInfo file,BigDecimal primary,BigDecimal other,BigDecimal diff){}
    // Each inspection has its own formatter. Never round an exact difference down to zero.
    private final DecimalFormat money=new DecimalFormat("#,##0.00######",DecimalFormatSymbols.getInstance(Locale.US));
    private String amount(BigDecimal value){
        money.setMaximumFractionDigits(Math.max(8,value.scale()));
        return money.format(value);
    }
    private record Side(String fields,String cells){
        static Side of(List<FlowLayout.Binding> sums){
            var fields=new LinkedHashSet<String>();
            var sheets=new LinkedHashMap<String,Set<String>>();
            for(var binding:sums){
                fields.add(binding.field());
                sheets.computeIfAbsent(binding.sheet(),k->new LinkedHashSet<>()).add(binding.cell());
            }
            var cells=new StringJoiner("；");
            sheets.forEach((sheet,refs)->cells.add(sheet+"!"+String.join("、",refs)));
            return new Side(String.join("＋",fields),cells.toString());
        }
        String description(String source){return source+"「"+fields+"」("+cells+")";}
        String location(String source){return source+"·"+fields+"（"+cells+"）";}
    }
    private Integer reconcile(Plan plan,Lineage lineage,List<FlowBatch.FileInfo> files,List<String> highlights){
        var sums=plan.bindings().stream().filter(b->"sum".equals(b.mode()))
                .collect(Collectors.groupingBy(b->lineage.root(b.input()),LinkedHashMap::new,Collectors.toList()));
        String primary=lineage.root(plan.split().input());
        if(!sums.containsKey(primary)||sums.size()<2)return null;
        var leftSide=Side.of(sums.remove(primary));
        var families=sums.keySet();
        var differences=new LinkedHashMap<String,List<Difference>>();
        var mismatched=new HashSet<String>();
        for(var file:files){
            var totals=new HashMap<String,BigDecimal>();
            file.sums().forEach((stage,sum)->totals.merge(lineage.root(stage),sum,BigDecimal::add));
            for(String other:families){
                BigDecimal left=totals.get(primary),right=totals.get(other);
                if(left==null||right==null)return null;
                if(left.compareTo(right)==0)continue;
                mismatched.add(file.key());
                differences.computeIfAbsent(other,k->new ArrayList<>()).add(new Difference(file,left,right,left.subtract(right)));
            }
        }
        for(String other:families){
            var rightSide=Side.of(sums.get(other));
            highlights.add(leftSide.description(primary)+" vs "+rightSide.description(other));
            var diffs=differences.get(other);
            if(diffs==null)continue;
            diffs.sort(Comparator.comparing((Difference d)->d.diff().abs()).reversed());
            var total=diffs.stream().map(d->d.diff().abs()).reduce(BigDecimal.ZERO,BigDecimal::add);
            var items=diffs.stream().limit(evidenceLimit).map(d->new Evidence(d.file().key(),label(d.file()),"RECONCILE_DIFF",
                    leftSide.fields()+" "+amount(d.primary())+" vs "+rightSide.fields()+" "+amount(d.other()),
                    "差额 "+(d.diff().signum()>0?"+":"")+amount(d.diff()),new Amounts(d.primary(),d.other(),d.diff()))).toList();
            String title="跨表金额勾稽存在差异";
            int kept=files.size()-diffs.size();
            var keys=diffs.stream().map(d->d.file().key()).toList();
            Action action=kept>0&&keys.stream().allMatch(RuntimeOverrides::validGroupKey)
                    ?new Action("EXCLUDE_GROUPS","采纳：仅保留勾稽一致的 "+kept+" 组并重算",
                        "本次运行将排除 "+diffs.size()+" 个有差额分组，先导出勾稽一致的分组。",keys):null;
            issues.add(new Issue("warn",title,leftSide.location(primary)+" ↔ "+rightSide.location(other),
                    "共 "+diffs.size()+" / "+files.size()+" 个分组的「"+leftSide.fields()+"」合计与「"+rightSide.fields()+"」合计不一致，累计绝对差额 "+amount(total)+"。",
                    "请核对下方差异分组的筛选范围、重分类凭证或漏导记录，确认后再正式导出。",items,action));
            findings.add(new Finding("warn",title,0,diffs.size(),files.size(),0,0,0));
        }
        return files.size()-mismatched.size();
    }
}
