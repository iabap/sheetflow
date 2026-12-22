package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.DesignProtocol.Invalid;
import com.sheetflow.excel.*;
import com.sheetflow.excel.FlowEngine.*;

import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Lower the versioned model language into the existing Excel engine. All source
 * definitions come from the workspace. Only the engine establishes stage schemas.
 */
final class DesignCompiler {
    private final ObjectMapper json;
    private final AgentWorkspaceService.Workspace ws;
    private final Map<String,String> sources=new LinkedHashMap<>();
    private final Map<String,String> privateNames=new LinkedHashMap<>();
    private final Map<String,String> joinedColumns=new LinkedHashMap<>();
    private final List<String> pages;
    private final boolean allowSampleRows;
    private final Set<String> writable=new LinkedHashSet<>();
    private final Set<String> required=new LinkedHashSet<>();
    private final Set<String> keep=new LinkedHashSet<>();
    private final Map<String,String> targets=new LinkedHashMap<>();
    private final Set<String> detailTargets=new HashSet<>();
    private final List<String> onlyOutputs;
    private final ObjectNode pageCatalog;
    private static final Pattern ADDRESS=Pattern.compile("[A-Z]{1,2}[1-9][0-9]{0,2}");
    record Stage(String input,List<String> fields,int count,DesignFields.Input model){
        String pattern(String pattern){
            return FlowBatch.localPattern(pattern,model.localNames());
        }
    }
    record Work(ArrayNode steps,Map<String,Stage> tables,ArrayNode counts,JsonNode instructions){
        Set<String> terminals(){
            var ends=new LinkedHashSet<String>();
            for(var step:steps){
                ends.remove(value(step,"input"));
                ends.remove(value(step,"right"));
                ends.add(value(step,"name"));
            }
            return ends;
        }
    }
    DesignCompiler(ObjectMapper json,AgentWorkspaceService.Workspace ws,WorkbookView view,JsonNode layout,List<String> onlyOutputs){
        this(json,ws,view,layout,onlyOutputs,false);
    }
    DesignCompiler(ObjectMapper json,AgentWorkspaceService.Workspace ws,WorkbookView view,JsonNode layout,List<String> onlyOutputs,boolean allowSampleRows){
        this.allowSampleRows=allowSampleRows;
        this.json=json;this.ws=ws;this.onlyOutputs=onlyOutputs;
        var base=ws.basePlan();
        for(int i=0;i<base.sources().size();i++)sources.put("S"+(i+1),base.sources().get(i).name());
        sources.forEach((id,name)->privateNames.put(name,id));
        pages=view==null?List.of():view.sheets().stream().map(WorkbookView.Page::name).toList();
        pageCatalog=json.createObjectNode();
        for(int i=0;i<pages.size();i++){
            var page=view.sheets().get(i);
            String id="P"+(i+1),prefix=id+"!";
            var info=pageCatalog.putObject(id).put("rows",page.lines().size()).put("columns",page.widths().size());
            var hint=layout.path(i);
            boolean matches=page.name().equals(hint.path("sheet").asText());
            if(matches)info.put("sheet",page.name());
            for(var line:page.lines())for(var cell:line.cells()){
                if(!TemplateDesign.writable(cell.text()))continue;
                String at=prefix+cell.address();
                writable.add(at);
                if(!matches)continue;
                String instruction=hint.path("directives").path(cell.address()).asText();
                if(instruction.equals("keep")){keep.add(at);continue;}
                String label=hint.path("detailTargets").path(cell.address()).asText("");
                if(!label.isBlank())detailTargets.add(at);
                if(label.isBlank())label=hint.path("valueTargets").path(cell.address()).asText("");
                if(label.isBlank())label=hint.path("labels").path(cell.address()).asText("");
                if(instruction.equals("fill"))required.add(at);
                if(!label.isBlank()||required.contains(at))targets.put(at,label);
            }
            if(matches)hint.path("directives").fields().forEachRemaining(e->{
                if(ADDRESS.matcher(e.getKey()).matches()&&"fill".equals(e.getValue().asText()))required.add(prefix+e.getKey());
            });
        }
    }
    void discloseSource(String id,String name){privateNames.remove(name,id);}
    // FlowEngine qualifies duplicate right-hand fields with the local table name.
    // Only translate generated fields. Literal values, aliases and source headers stay intact.
    private DesignFields.Input input(String id,String name,List<String> fields)throws Invalid{
        if(joinedColumns.isEmpty()||sources.containsValue(name))return new DesignFields.Input(id,name,fields);
        var local=new LinkedHashMap<String,String>();
        for(String field:fields){
            String visible=joinedColumns.getOrDefault(field,field);
            if(local.put(visible,field)!=null)throw new Invalid("$.steps","关联列与现有列名冲突，请先重命名同名列");
        }
        return new DesignFields.Input(id,name,List.copyOf(local.keySet()),local);
    }
    // ref() accepts an unambiguous local source name as well as its ID. Persist only IDs.
    ObjectNode checkpointProgram(ObjectNode instructions){
        var copy=instructions.deepCopy();
        for(var step:copy.path("steps"))if(step instanceof ObjectNode item){
            for(String key:List.of("from","right")){
                String name=value(item,key);
                if(sources.containsKey(name))continue;
                sources.forEach((id,local)->{if(local.equals(name))item.put(key,id);});
            }
        }
        return (ObjectNode)trialFeedback(copy);
    }
    private String diagnostic(String message){
        for(var entry:privateNames.entrySet())message=message.replace(entry.getKey()+".",entry.getValue()+".");
        return message;
    }
    JsonNode trialFeedback(JsonNode node){
        if(privateNames.isEmpty())return node;
        if(node.isTextual())return TextNode.valueOf(diagnostic(node.asText()));
        if(node instanceof ObjectNode obj){
            var result=json.createObjectNode();
            obj.fields().forEachRemaining(e->result.set(e.getKey(),trialFeedback(e.getValue())));
            return result;
        }
        if(node.isArray()){
            var result=json.createArrayNode();
            node.forEach(value->result.add(trialFeedback(value)));
            return result;
        }
        return node;
    }
    // No row data or template body is serialized. Labels here are limited to
    // the short, already filtered strings supplied in the design request.
    ObjectNode targetCatalog(TemplateDesign.Survey survey){
        var result=json.createObjectNode();
        if(pages.isEmpty())return result;
        result.set("pages",pageCatalog);
        var slots=result.putObject("targets");
        for(var e:targets.entrySet())slots.put(e.getKey(),(detailTargets.contains(e.getKey())?"明细 ":"单值 ")+e.getValue());
        if(survey!=null)for(var r:concat(survey.regions(),survey.unmatched()))for(String cell:r.targets().keySet()){
            String at="P"+r.page()+"!"+cell;
            if(writable.contains(at)&&!keep.contains(at)&&!slots.has(at)&&slots.size()<256)
                slots.put(at,r.detail()?"明细":"单值");
        }
        if(!required.isEmpty())result.set("mustFill",json.valueToTree(required));
        if(!keep.isEmpty())result.set("mustKeep",json.valueToTree(keep));
        // Keep original page numbers. Pure instructions and cover sheets
        // have no business targets and should never trigger questions.
        if(!slots.isEmpty()){
            var active=new HashSet<String>();
            slots.fieldNames().forEachRemaining(at->active.add(at.substring(0,at.indexOf('!'))));
            for(var at:required)active.add(at.substring(0,at.indexOf('!')));
            result.set("pages",pageCatalog.deepCopy().retain(active));
        }
        return result;
    }
    private static <T> List<T> concat(List<T> first,List<T> second){
        var list=new ArrayList<>(first);list.addAll(second);return list;
    }
    boolean hasLayout(){return !pages.isEmpty();}
    // Unfilled candidates are a difference between the actual template and
    // final bindings. A model cannot cancel targets during intent extraction.
    ArrayNode unfilled(JsonNode patch){
        var used=new HashSet<String>();
        for(var b:patch.path("bindings"))
            used.add("P"+(pages.indexOf(value(b,"sheet"))+1)+"!"+value(b,"cell"));
        var items=json.createArrayNode();
        for(String at:keep)items.addObject().put("at",at).put("reason","按要求保留原样");
        targets.forEach((at,label)->{
            if(!used.contains(at)&&!keep.contains(at))items.addObject().put("at",at).put("reason",label+" · 尚未标注");
        });
        return items;
    }
    private static String value(JsonNode n,String key){return n.path(key).asText("").strip();}
    private static String ref(Map<String,String> stages,String key,String path)throws Invalid{
        if(stages.containsKey(key))return stages.get(key);
        // A source name is equivalent to its ID only if it is unambiguous.
        if(stages.containsValue(key))return key;
        throw new Invalid(path,"只能引用已有数据源或前面的步骤，不能引用自己、后续步骤或输出表");
    }
    private ArrayNode columns(JsonNode columns,boolean measures){
        var result=json.createArrayNode();
        for(var c:columns){
            String field=value(c,"column");
            var out=result.addObject().put("field",field).put("as",c.has("as")?value(c,"as"):field);
            if(measures)out.put("fn",value(c,"aggregate"));
        }
        return result;
    }
    private ObjectNode lower(JsonNode entry,String path,Map<String,String> stages)throws Invalid{
        String name=value(entry,"name");
        if(stages.containsKey(name)||stages.containsValue(name)||name.matches("S[1-9][0-9]*"))
            throw new Invalid(path+".name","步骤名与另一张表或来源编号重复");
        String from=ref(stages,value(entry,"from"),path+".from");
        var kind=DesignProtocol.Op.valueOf(value(entry,"op"));
        var step=json.createObjectNode().put("name",name).put("input",from).put("op",kind==DesignProtocol.Op.classify?"if":kind.name());
        switch(kind){
            case filter,calc,classify -> {
                boolean calc=kind==DesignProtocol.Op.calc;
                String fn=value(entry,calc?"operator":"test");
                step.put("field",value(entry,"column")).put("fn",fn);
                if(fn.equals("empty")||fn.equals("notEmpty")){
                    if(entry.has("otherColumn")||!value(entry,"value").isEmpty())
                        throw new Invalid(path,"空值判断不接受比较值或右列");
                    step.put("arg","").put("constant",true);
                }else{
                    if(entry.has("value")==entry.has("otherColumn"))
                        throw new Invalid(path,"固定值 value 与列名 otherColumn 必须且只能给一项");
                    if(Set.of("in","notIn").contains(fn)&&entry.has("otherColumn"))
                        throw new Invalid(path+".value","列表比较需把固定值用逗号分隔");
                    step.put("constant",entry.has("value")).put("arg",entry.has("value")?entry.get("value").asText():value(entry,"otherColumn"));
                }
                if(kind!=DesignProtocol.Op.filter)step.put("as",value(entry,"as"));
                if(kind==DesignProtocol.Op.classify)step.put("yes",entry.get("yes").asText()).put("no",entry.get("no").asText());
            }
            case sort -> step.put("field",value(entry,"column")).put("fn",value(entry,"order"));
            case ffill -> step.put("field",value(entry,"anchor")).set("keys",entry.get("by"));
            case pivot -> {
                String fn=value(entry,"aggregate");
                if(!fn.equals("count")&&!entry.has("valueColumn"))throw new Invalid(path+".valueColumn","请选择透视汇总的数值列");
                step.set("keys",entry.get("by"));
                step.put("field",value(entry,"pivotColumn")).put("arg",value(entry,"valueColumn"))
                        .put("fn",fn).put("as",value(entry,"prefix"));
            }
            case unpivot -> {
                step.set("keys",entry.get("by"));step.set("match",entry.get("columns"));
                step.put("field",value(entry,"attributeName")).put("as",value(entry,"valueName"))
                        .put("fn",entry.path("keepBlank").asBoolean()?"all":"nonEmpty");
            }
            case dedup -> step.put("fn",value(entry,"keep")).set("keys",entry.get("by"));
            case select -> step.set("metrics",columns(entry.get("columns"),false));
            case group -> {
                step.set("keys",entry.get("by"));
                step.set("metrics",columns(entry.get("measures"),true));
            }
            case join,append,reconcile -> {
                String right=ref(stages,value(entry,"right"),path+".right");
                if(right.equals(from))throw new Invalid(path+".right","左右表必须不同");
                step.put("right",right);
                if(kind==DesignProtocol.Op.join){
                    step.put("fn",value(entry,"relation"));
                    var left=step.putArray("keys");var match=step.putArray("match");
                    for(var pair:entry.path("on")){
                        left.add(value(pair,"left"));match.add(value(pair,"right"));
                    }
                }else if(kind==DesignProtocol.Op.reconcile){
                    var left=step.putArray("keys");var match=step.putArray("match");
                    for(String role:DesignProtocol.RECONCILE_KEYS)left.add(value(entry,role));
                    for(String role:DesignProtocol.RECONCILE_MATCH)match.add(value(entry,role));
                    step.put("field",value(entry,"amount")).put("arg",value(entry,"label"))
                            .put("as",value(entry,"as")).put("fn",value(entry,"policy"));
                }
            }
            case formula -> step.put("arg",value(entry,"expression")).put("as",value(entry,"as"));
            case subtotal -> {
                step.set("keys",entry.get("by"));step.set("match",entry.get("amounts"));
                step.put("field",value(entry,"label"));
            }
            case ledger -> {
                step.set("keys",entry.get("by"));step.put("field",value(entry,"amount")).put("arg",value(entry,"label"));
            }
        }
        stages.put(name,name);
        return step;
    }
    static class FailedCalculation extends Invalid {
        FailedCalculation(int index,String reason){super("$.steps["+index+"]",reason);}
    }
    static final class NumericStep extends FailedCalculation {
        final JsonNode feedback;
        NumericStep(int index,JsonNode feedback){
            super(index,FlowAssistant.trialIssue(feedback.path("error").asText()));
            this.feedback=feedback;
        }
    }
    Work work(JsonNode instructions,List<String> operations)throws Invalid,IOException{
        joinedColumns.clear();
        var steps=json.createArrayNode();
        if(!operations.isEmpty())DesignProtocol.check(instructions,DesignProtocol.work(operations),"$");
        var program=operations.isEmpty()?json.createArrayNode():(ArrayNode)instructions.get("steps").deepCopy();
        var stages=new LinkedHashMap<>(sources);
        for(var item:program)steps.add(lower(item,"$.steps["+steps.size()+"]",stages));
        var base=ws.basePlan();
        var only=new Output("check",base.sources().get(0).name(),List.of());
        var executable=new Plan(base.sources(),Arrays.asList(json.treeToValue(steps,Step[].class)),List.of(only),null,List.of());
        var engine=new FlowEngine(()->Thread.currentThread().isInterrupted());
        var prepared=new LinkedHashMap<>(sources);
        var pivotBranches=new HashSet<String>();
        var preview=engine.<Invalid>runWithStepResolver(executable,ws.inputs(),()->{},(index,step,left,right)->{
            var instruction=(ObjectNode)program.path(index);
            String path="$.steps["+index+"]";
            var lhs=input(value(instruction,"from"),step.input(),left);
            var rhs=input(value(instruction,"right"),step.right(),right);
            if(!allowSampleRows&&("pivot".equals(step.op())||pivotBranches.contains(step.input())||pivotBranches.contains(step.right())))
                pivotBranches.add(step.name());
            try{DesignFields.prepare(instruction,path,lhs.visible(),rhs.visible());}
            catch(DesignFields.Missing missing){
                // During a failed run there is no final catalog to alias yet.
                if(pivotBranches.contains(step.input())||pivotBranches.contains(step.right()))
                    throw new Invalid(missing.path,"透视后的取值列不存在，请核对列名与前缀");
                throw missing;
            }
            var local=instruction.deepCopy();
            if(!lhs.localNames().isEmpty()||!rhs.localNames().isEmpty())DesignFields.prepare(local,path,lhs,rhs);
            var resolved=lower(local,path,prepared);
            if("join".equals(step.op())){
                String prefix=privateNames.getOrDefault(step.right(),step.right());
                for(String field:right)if(left.contains(field)){
                    String key=step.right()+"."+field;
                    String visible=prefix+"."+joinedColumns.getOrDefault(field,field);
                    if(!visible.equals(key))joinedColumns.put(key,visible);
                }
            }
            steps.set(index,resolved);
            return json.convertValue(resolved,Step.class);
        });
        if(preview.error()!=null){
            int idx=preview.stages().size()-base.sources().size();
            if(idx<0||idx>=steps.size())throw new Invalid("$.sources","源表读取失败，请核对文件和表头");
            if(engine.failedNumber()!=null)
                throw new NumericStep(idx,trialFeedback(RepairPrompt.numberFailure(engine,preview,idx)));
            var failed=json.createObjectNode();
            var one=failed.putArray("steps");
            for(int n=0;n<idx;n++)one.addNull();
            one.add(steps.get(idx));
            var reason=RepairPrompt.description(preview.error(),failed)
                    .replaceFirst("^[A-Z_]+: *","").replaceFirst("^加工步骤 *\\d+ *[：:·] *","");
            var issue=RepairPrompt.stepIssue(executable,preview,idx);
            throw new FailedCalculation(idx,issue==null?diagnostic(reason):FlowAssistant.trialIssue(issue));
        }
        var tables=new LinkedHashMap<String,Stage>();
        var counts=json.createArrayNode();
        var headers=new DesignFields.PivotHeaders();
        for(int i=0;i<preview.stages().size();i++){
            var sample=preview.stages().get(i);
            String id=i<base.sources().size()?"S"+(i+1):sample.name();
            if(!allowSampleRows&&i>=base.sources().size())
                headers.observe(executable.steps().get(i-base.sources().size()),sample.fields());
            var model=headers.protect(input(id,sample.name(),sample.fields()));
            tables.put(id,new Stage(sample.name(),sample.fields(),sample.count(),model));
            if(i>=base.sources().size()){
                counts.addObject().put("name",id).put("rows",sample.count()).put("columns",sample.fields().size());
            }
        }
        return new Work(steps,tables,counts,program);
    }
    ObjectNode tableCatalog(Work work){
        var out=json.createObjectNode();
        work.tables().forEach((id,s)->out.putObject(id).put("rows",s.count()).set("columns",json.valueToTree(s.model().columns())));
        return out;
    }
    private String address(JsonNode item,String path)throws Invalid{
        String at=value(item,"at").replace("$","").toUpperCase(Locale.ROOT);
        if(!writable.contains(at)||keep.contains(at))throw new Invalid(path+".at","该目标未开放或被保护。请核对页码、空白格、合并位置和保留要求");
        return at;
    }
    record DetailCell(int index,String at,String from,String column){}
    static final class RowConflict extends Invalid {
        final Map<String,List<DetailCell>> rows;
        RowConflict(Map<String,List<DetailCell>> rows){
            super("$.fills",describe(rows.values().iterator().next()));
            this.rows=rows;
        }
        Invalid unresolved(String row){
            return new RowConflict(Map.of(row,rows.get(row)));
        }
        private static String describe(List<DetailCell> row){
            var first=row.get(0);
            var other=row.stream().filter(c->!c.from().equals(first.from())).findFirst().orElseThrow();
            return first.at()+" 取自「"+first.from()+"」，"+other.at()+" 取自「"+other.from()
                    +"」。同一明细行只能使用同一个处理结果。请指定该行的取值表。如果需要跨表取值，请说明按哪些列关联";
        }
    }
    ObjectNode delivery(Work work,ObjectNode data,boolean split)throws Invalid{
        var schema=DesignProtocol.delivery(work.tables().keySet(),hasLayout(),split);
        DesignProtocol.check(data,schema,"$");
        var patch=json.createObjectNode().put("mode","propose").put("message","请核对以下处理逻辑和试算结果。");
        patch.set("steps",work.steps());
        var outputs=patch.putArray("outputs");
        var sheetNames=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var references=new LinkedHashSet<String>();
        var terminals=work.terminals();
        for(var output:data.path("outputs")){
            String path="$.outputs["+outputs.size()+"]";
            String sheet=value(output,"sheet"),from=value(output,"from");
            var table=work.tables().get(from);
            if(!sheetNames.add(sheet)||!sheet.equals(org.apache.poi.ss.util.WorkbookUtil.createSafeSheetName(sheet)))
                throw new Invalid(path+".sheet","输出表名重复或含不支持的字符");
            if(!hasLayout()&&!split&&data.path("outputs").size()==1&&terminals.size()==1&&!terminals.contains(from))
                throw new Invalid("$.outputs[0].from","唯一输出表必须使用最后的加工结果，不能跳过已完成的步骤");
            var selected=output.path("columns").deepCopy();
            for(var c:selected)((ObjectNode)c).put("column",table.model().resolve(value(c,"column"),path+".columns"));
            outputs.addObject().put("sheet",sheet).put("input",table.input()).set("columns",columns(selected,false));
            if(!hasLayout())references.add(from);
        }
        if(!onlyOutputs.isEmpty()&&!onlyOutputs.equals(outputNames(outputs)))
            throw new Invalid("$.outputs","输出表名称和顺序必须符合用户指定的 onlyOutputs");
        var bindings=patch.putArray("bindings");
        var seen=new HashSet<String>();
        var rows=new LinkedHashMap<String,List<DetailCell>>();
        var repeated=new LinkedHashMap<List<String>,List<String>>();
        for(var mark:data.path("fills")){
            String path="$.fills["+bindings.size()+"]";
            String at=address(mark,path);
            if(!seen.add(at))throw new Invalid(path+".at","同一格不能标注两次");
            int sep=at.indexOf('!');
            String cell=at.substring(sep+1),sheet=pages.get(Integer.parseInt(at.substring(1,sep))-1);
            String from=value(mark,"from"),mode=value(mark,"mode");
            var table=work.tables().get(from);
            String column=table.model().visibleColumn(value(mark,"column"),path+".column");
            String field=table.model().localColumn(column);
            if("rows".equals(mode)){
                String band=at.replaceFirst("![A-Z]+","!");
                rows.computeIfAbsent(band,k->new ArrayList<>()).add(new DetailCell(bindings.size(),at,from,column));
                if(table.count()==0)throw new Invalid(path+".from","明细的取值表为 0 行");
            }
            if(!"first".equals(mode)&&targets.containsKey(at)){
                String group="rows".equals(mode)?cell.replaceAll("[A-Z]",""):"";
                var key=List.of(sheet,group,from,field,mode);
                repeated.computeIfAbsent(key,k->new ArrayList<>()).add(at);
            }
            bindings.addObject().put("sheet",sheet).put("cell",cell).put("input",table.input()).put("field",field).put("mode",mode);
            references.add(from);
        }
        rows.values().removeIf(row->row.stream().allMatch(c->c.from().equals(row.get(0).from())));
        if(!rows.isEmpty())throw new RowConflict(rows);
        if(!seen.containsAll(required)){
            var missing=new LinkedHashSet<>(required);
            missing.removeAll(seen);
            throw new Invalid("$.fills","缺少用户指定的位置 "+String.join("、",missing));
        }
        var conflicts=new LinkedHashSet<String>();
        for(var cells:repeated.values())if(cells.size()>1&&!required.containsAll(cells)
                &&cells.stream().map(targets::get).distinct().count()>1)conflicts.addAll(cells);
        if(!conflicts.isEmpty())throw new Invalid("$.fills","不同含义的目标重复引用同一列和范围："+String.join("、",conflicts)
                +"。只保留有依据的映射。分类条件缺失时这些分类格都应留空，不能任选其中一个。",conflicts);
        if(split){
            var spec=data.get("split");
            String from=value(spec,"from");var table=work.tables().get(from);
            String by=table.model().resolve(value(spec,"by"),"$.split.by");
            var result=patch.putObject("split").put("input",table.input()).put("field",by)
                    .put("pattern",spec.has("pattern")?table.pattern(value(spec,"pattern")):"{序号}_{分组}");
            var keys=result.putObject("keys");
            for(var pair:spec.path("keys")){
                String other=value(pair,"from");var target=work.tables().get(other);
                String key=target.model().resolve(value(pair,"by"),"$.split.keys");
                if(other.equals(from)){
                    if(!key.equals(by))throw new Invalid("$.split.keys","主表不能指定两个不同分组字段");
                }else{
                    if(keys.has(target.input()))throw new Invalid("$.split.keys","同一个取值表只能有一个拆分字段");
                    if(references.contains(other))keys.put(target.input(),key);
                }
            }
            var missing=new LinkedHashSet<String>();
            for(String id:references){
                var target=work.tables().get(id);
                if(!keys.has(target.input())&&!target.fields().contains(by))missing.add(id);
            }
            if(!missing.isEmpty())throw new Invalid("$.split.keys",String.join("、",missing)
                    +" 缺少同名分组列，请说明哪些列对应「"+value(spec,"by")+"」",missing);
        }
        // A syntactically valid result can still bypass a filter or calculation.
        // Only steps feeding actual export roots (or the split table) can affect the workbook.
        var used=new HashSet<String>();
        for(String id:references)used.add(work.tables().get(id).input());
        for(var output:outputs)used.add(value(output,"input"));
        if(split)used.add(patch.at("/split/input").asText());
        for(int i=work.steps().size()-1;i>=0;i--){
            var step=work.steps().get(i);
            if(!used.contains(value(step,"name")))
                throw new Invalid(hasLayout()?"$.fills":"$.outputs","第 "+(i+1)+" 步的结果没有用于最终交付，请核对取值表是否绕过了加工步骤");
            used.add(value(step,"input"));
            if(step.has("right"))used.add(value(step,"right"));
        }
        return patch;
    }
    private static List<String> outputNames(ArrayNode outputs){
        var names=new ArrayList<String>();
        for(var output:outputs)names.add(value(output,"sheet"));
        return names;
    }
}
