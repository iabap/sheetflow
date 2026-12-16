package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sheetflow.excel.*;
import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.ReferenceComparator.WorkbookSnapshot;
import java.io.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class AgentTools {
    static final Map<String,String> TITLES=Map.of("profile_sources","探查源表结构与关联",
            "inspect_layout_and_reference","分析模板与历史成品","test_plan","试算方案","compare_reference","对比成品差异");
    private final ObjectMapper json;
    private final SerialService serials;
    AgentTools(ObjectMapper json,SerialService serials){this.json=json.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,DeserializationFeature.FAIL_ON_TRAILING_TOKENS);this.serials=serials;}
    List<Map<String,Object>> toolDefinitions(){
        var tools=new ArrayList<Map<String,Object>>();
        TITLES.forEach((name,title)->{
            var properties=new LinkedHashMap<String,Object>();
            if(name.equals("test_plan")){
                Map.of("steps","本轮新增或修改的加工步骤","outputs","完整输出表及列映射","bindings","本轮新增或修改的单元格标注").forEach((key,desc)->
                    properties.put(key,Map.of("type","array","items",Map.of("type","object"),"description",desc+"，一次性提交完整补丁，不传 sources")));
                properties.put("remove",Map.of("type","object","description","仅明确删除的 steps 名、outputs 表名、bindings 的 sheet 和 cell、split 布尔值"));
                properties.put("stepOrder",Map.of("type","array","items",Map.of("type","string"),"description","明确调序时提供修改后全部步骤名"));
                properties.put("split",Map.of("type","object","description","拆分主表 input、字段 field 和各表 keys 映射，随完整补丁提交，不传 sources"));
            }
            tools.add(Map.of("type","function","function",Map.of("name",name,"description",title,
                    "parameters",Map.of("type","object","properties",properties,"additionalProperties",false))));
        });
        return tools;
    }
    private Plan merge(Plan base,JsonNode patch,boolean replaceOutputs)throws IOException{
        if(!(patch instanceof ObjectNode obj))throw new IOException();
        var checked=FlowAssistant.validate(json,obj.deepCopy().put("mode","propose").put("message","试算").toString());
        for(var step:checked.path("steps")){
            switch(step.path("op").asText()){
                case "ledger"->{
                    if(step.path("arg").asText("").isBlank())throw new IOException("invalid_ledger_arg");
                    if(step.path("keys").isEmpty()||step.path("field").asText("").isBlank())throw new IOException("invalid_ledger_fields");
                }
                case "reconcile"->{
                    if(step.path("right").asText("").isBlank()||step.path("keys").size()!=7||step.path("match").size()!=3)
                        throw new IOException("invalid_reconcile");
                }
                case "join"->{
                    if(step.path("right").asText("").isBlank())throw new IOException("invalid_join_right");
                    if(step.path("keys").isEmpty()||step.path("match").isEmpty())throw new IOException("invalid_join_keys");
                }
                case "calc"->{
                    if(!FlowEngine.CALCULATIONS.contains(step.path("fn").asText("")))throw new IOException("invalid_calc_fn");
                    if(!step.path("constant").asBoolean()&&step.path("arg").asText("").isBlank())throw new IOException("invalid_calc_arg");
                }
            }
        }
        ObjectNode plan=json.valueToTree(base);
        for(String section:List.of("sources","steps","outputs","bindings")){
            var list=plan.hasNonNull(section)?plan.withArray(section):plan.putArray(section);
            if(replaceOutputs&&section.equals("outputs")&&!checked.path("outputs").isEmpty())list.removeAll();
            String key=switch(section){case "outputs","bindings"->"sheet";default->"name";};
            for(var value:checked.path(section)){
                int i=0;
                while(i<list.size()&&(!value.path(key).equals(list.get(i).path(key))||
                        section.equals("bindings")&&!value.path("cell").equals(list.get(i).path("cell"))))i++;
                if(section.equals("steps")&&Set.of("filter","if").contains(value.path("op").asText())&&!value.has("constant"))
                    ((ObjectNode)value).put("constant",true);
                if(i==list.size())list.add(value);else list.set(i,value);
            }
        }
        if(checked.has("split")){
            plan.set("split",checked.get("split"));
            if(base.activeRule()!=null&&!plan.path("split").hasNonNull("serialRule"))((ObjectNode)plan.get("split")).put("serialRule",base.activeRule());
        }
        TemplateEdits.apply(plan,checked);
        var result=json.treeToValue(plan,Plan.class);
        // A changed header or sheet could promote a business row to field names.
        if(!base.sources().equals(result.sources()))throw new IOException("DO_NOT_MODIFY_SOURCES");
        return result;
    }
    private String safeError(String toolName,Exception e,JsonNode patch){
        if(!"test_plan".equals(toolName))return "INVALID_WORKBOOK";
        String msg=Objects.toString(e.getMessage(),"");
        if("invalid_reconcile".equals(msg))return "INVALID_RECONCILE: 请指定流水来源 input 和含分组与合同的另一张表 right，keys 取自流水的 7 列，match 必须逐字选取 fields[right] 的客户代码、合同、分组 3 列。保留原有排序和流水计算，将新步骤接在它们之前";
        if("invalid_template_edit".equals(msg))return "INVALID_EDIT: 请核对要移除的项目和步骤顺序，不能同时移除和修改同一项，也不能循环引用";
        if("DO_NOT_MODIFY_SOURCES".equals(msg))return "DO_NOT_MODIFY_SOURCES: 请勿修改或重复传入 sources";
        if(e instanceof com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException)return "unknown_field: 请删除协议外字段";
        if(e instanceof com.fasterxml.jackson.databind.JsonMappingException)return "invalid_type: 请核对数组、对象和字段类型";
        if(e instanceof com.fasterxml.jackson.core.JsonProcessingException)return "invalid_json: 请提交合法 JSON 对象";
        return RepairPrompt.description(msg,patch instanceof ObjectNode o?o:json.createObjectNode());
    }
    private JsonNode unpack(String raw)throws IOException{
        JsonNode node=ModelClient.arguments(json,json.getNodeFactory().textNode(Objects.toString(raw,"")));
        for(int depth=0;depth<4;depth++){
            String wrapper=null;
            for(String key:List.of("planPatch","plan","patch"))if(node.has(key))wrapper=key;
            if(wrapper==null)return node;
            if(node.size()!=1)throw new IOException("invalid_arguments");
            node=ModelClient.arguments(json,node.get(wrapper));
        }
        throw new IOException("invalid_arguments");
    }
    record BestCandidate(JsonNode patch,Plan plan,int bindingCount,int coveredSheets,int emptyDetails,int actionableCount,boolean overallMatch,JsonNode comparison,List<String> notes){
        boolean atLeastAsGoodAs(BestCandidate other){
            if(other==null)return true;
            if(coveredSheets<other.coveredSheets)return false;
            if(comparison!=null&&other.comparison!=null){
                if(actionableCount!=other.actionableCount)return actionableCount<other.actionableCount;
                if(overallMatch!=other.overallMatch)return overallMatch;
            }
            if(coveredSheets>other.coveredSheets)return true;
            if(notes.size()!=other.notes.size())return notes.size()<other.notes.size();
            if(bindingCount!=other.bindingCount)return bindingCount>other.bindingCount;
            return comparison!=null||other.comparison==null;
        }
    }
    private record Run(Plan plan,FlowEngine engine,Preview preview){}
    private record FailedFormula(List<Step> prefix,String error){
        boolean unchanged(Plan plan){
            return plan.steps().size()>=prefix.size()&&prefix.equals(plan.steps().subList(0,prefix.size()));
        }
    }
    private static boolean emptyFilter(Plan plan,Preview preview){
        var counts=new HashMap<String,Integer>();
        preview.stages().forEach(s->counts.put(s.name(),s.count()));
        var fed=new HashSet<String>();
        plan.steps().forEach(s->{fed.add(s.input());fed.add(s.right());});
        plan.bindings().stream().filter(b->"rows".equals(b.mode())).forEach(b->fed.add(b.input()));
        return plan.steps().stream().anyMatch(s->"filter".equals(s.op())&&s.constant()&&
                Set.of("eq","ne","in","notIn","contains").contains(s.fn())&&fed.contains(s.name())&&
                counts.getOrDefault(s.input(),0)>0&&counts.getOrDefault(s.name(),-1)==0);
    }
    class Session {
        final AgentWorkspaceService.Workspace ws;
        private List<WorkbookSnapshot> books;
        private Plan tested;
        private FlowLayout template;
        private WorkbookView view;
        private TemplateDesign.Survey survey;
        private SourceProfiler.Profile profile;
        private final List<String> notes=new ArrayList<>();
        private List<Object> layoutInfo;
        BestCandidate bestVerified;
        private BestCandidate priorBest;
        String lastError;
        JsonNode locks,onlyEdit,referenceInference;
        boolean analyzeEdit;
        private FailedFormula failedFormula;
        final Map<String,List<String>> missingSplitFields=new LinkedHashMap<>();
        boolean complete;
        private int emptyDetails;
        private final JsonNode hints;
        private final boolean fullLayout;
        private final boolean imported;
        private final List<String> onlyOutputs;
        private final String userRequest;
        private void rank(){
            if(!complete)return;
            var bindings=tested.bindings();
            var candidate=new BestCandidate(lastValidPatch,tested,bindings.size(),
                    (int)bindings.stream().map(FlowLayout.Binding::sheet).distinct().count(),emptyDetails,
                    comparison==null?Integer.MAX_VALUE:comparison.path("actionableIssues").size(),
                    comparison!=null&&comparison.path("overallMatch").asBoolean(),comparison,List.copyOf(notes));
            bestVerified=candidate.atLeastAsGoodAs(priorBest)?candidate:priorBest;
        }
        JsonNode lastValidPatch;
        JsonNode comparison;
        Session(AgentWorkspaceService.Workspace ws){this(ws,json.createArrayNode(),false);}
        Session(AgentWorkspaceService.Workspace ws,JsonNode hints,boolean fullLayout){
            this(ws,hints,fullLayout,false);
        }
        Session(AgentWorkspaceService.Workspace ws,JsonNode hints,boolean fullLayout,boolean imported){
            this(ws,hints,fullLayout,imported,List.of(),"");
        }
        Session(AgentWorkspaceService.Workspace ws,JsonNode hints,boolean fullLayout,boolean imported,List<String> onlyOutputs,String userRequest){
            this.ws=ws;this.hints=hints;this.fullLayout=fullLayout;this.imported=imported;this.onlyOutputs=onlyOutputs;
            this.userRequest=userRequest;
        }
        SourceProfiler.Profile profile()throws IOException{
            if(profile==null)profile=SourceProfiler.profile(ws.basePlan(),ws.inputs());
            return profile;
        }
        private TemplateDesign.Survey survey(List<String> fields)throws IOException{
            if(survey==null&&layout()!=null){
                view=template.structure();
                survey=TemplateDesign.scan(view,fields);
            }
            return survey;
        }
        TemplateDesign.Survey survey()throws IOException{
            return survey(profile().sources().stream().flatMap(s->s.columns().stream()).map(SourceProfiler.ColumnStats::name).toList());
        }
        WorkbookView structure()throws IOException{
            if(ws.layout()!=null&&view==null)survey();
            return view;
        }
        // Check independent binding errors together, even when another step
        // failed. A missing downstream stage is unknowable until its step runs.
        private List<String> bindingProblems(JsonNode patch,Plan plan,Preview preview)throws IOException{
            if(ws.layout()==null||patch.path("bindings").isEmpty()||preview.stages().size()<plan.sources().size())return List.of();
            survey(preview.stages().stream().limit(plan.sources().size()).flatMap(s->s.fields().stream()).toList());
            var existing=Objects.requireNonNullElse(ws.basePlan().bindings(),List.<FlowLayout.Binding>of());
            // Use the same selectable cells as the editor. POI can create new
            // rows beyond this area, but those cannot be reviewed or applied.
            var unseen=new HashSet<String>();
            for(var b:plan.bindings())if(!existing.contains(b))unseen.add(b.sheet()+"!"+b.cell());
            var protectedTargets=new ArrayList<String>();
            int page=0;
            for(var sheet:view.sheets()){
                page++;
                for(var line:sheet.lines())for(var cell:line.cells())
                    if(unseen.remove(sheet.name()+"!"+cell.address())&&!TemplateDesign.writable(cell.text())&&protectedTargets.size()<20)
                        protectedTargets.add("第 "+page+" 张表 "+cell.address());
            }
            var issues=new ArrayList<String>();
            if(!protectedTargets.isEmpty())issues.add("INCOMPLETE_PLAN: "+String.join("、",protectedTargets)+" 是固定内容或公式，请保留");
            var indexes=new HashMap<String,Integer>();
            for(int i=0;i<preview.stages().size();i++)indexes.put(preview.stages().get(i).name(),i);
            var bindings=patch.path("bindings");
            for(int i=0;i<bindings.size()&&issues.size()<24;i++){
                var mark=bindings.path(i);
                if(unseen.contains(mark.path("sheet").asText()+"!"+mark.path("cell").asText()))
                    issues.add("LAYOUT_INVALID: bindings["+i+"] 不在可标注范围内，核对页名、行列上限和合并区域左上角，不可添加模板中没有的区域");
                var stage=indexes.get(mark.path("input").asText());
                if(stage==null){
                    if(preview.error()==null)issues.add("INPUT_NOT_FOUND: 找不到输入表，请核对 bindings["+i+"].input");
                }else if(!preview.stages().get(stage).fields().contains(mark.path("field").asText()))
                    issues.add("FIELD_NOT_FOUND: bindings["+i+"].field 在 stage"+(stage+1)+" 中不存在，请核对实际列名");
            }
            return issues;
        }
        private String coverageProblem(Plan plan,Preview preview,FlowEngine engine)throws IOException{
            if(ws.layout()==null)return null;
            var marks=plan.bindings();
            if(marks.isEmpty())return "请补充模板标注";
            var scan=survey(preview.stages().stream().limit(plan.sources().size()).flatMap(s->s.fields().stream()).toList());
            var existing=Objects.requireNonNullElse(ws.basePlan().bindings(),List.<FlowLayout.Binding>of());
            var byCell=new HashMap<String,FlowLayout.Binding>();
            for(var b:marks)byCell.put(b.sheet()+"!"+b.cell(),b);
            var keptCells=new HashSet<String>();
            for(int i=0;i<hints.size();i++){
                var hint=hints.path(i);
                String sheet=hint.path("sheet").asText();
                var instructions=hint.path("directives").fields();
                while(instructions.hasNext()){
                    var directive=instructions.next();
                    String at=directive.getKey();
                    if(!at.matches("[A-Z]{1,2}[1-9][0-9]{0,2}"))continue;
                    var b=byCell.get(sheet+"!"+at);
                    if("keep".equals(directive.getValue().asText())){
                        if(b!=null&&!existing.contains(b))return "用户要求保留第 "+(i+1)+" 张表 "+at+"，请移除此标注";
                        keptCells.add(sheet+"!"+at);
                    }
                    if("fill".equals(directive.getValue().asText())){
                        if(b==null)return "漏填用户指定的第 "+(i+1)+" 张表 "+at+"，请按原要求补充该格并保留其余标注";
                    }
                }
            }
            // A single scalar can be a complete form. A lone scalar on a detail form
            // is only a probe, unless the request intentionally edits a subset.
            if(!fullLayout&&!imported&&existing.isEmpty()&&scan.regions().stream().anyMatch(TemplateDesign.Region::detail)
                    &&marks.stream().noneMatch(b->"rows".equals(b.mode())))
                return "请一次提交完整方案及模板明细标注";
            if(fullLayout){
                // A structural candidate with no identical column names may be
                // a static section. Surface it for review without forcing data into it.
                for(var region:scan.unmatched()){
                    var addresses=region.targets().keySet().stream().filter(c->!keptCells.contains(region.sheet()+"!"+c)).toList();
                    if(!addresses.isEmpty()&&addresses.stream().noneMatch(c->byCell.containsKey(region.sheet()+"!"+c)))
                        notes.add("第 "+region.page()+" 张表 "+addresses.get(0)+" 起未找到同名源字段，已保留原样，请核对是否需要填写。");
                }
                for(int i=0;i<hints.size();i++){
                    var sheet=hints.path(i);
                    var onSheet=marks.stream().filter(b->b.sheet().equals(sheet.path("sheet").asText())).toList();
                    if(!imported&&!sheet.path("detailTargets").isEmpty()&&onSheet.stream().noneMatch(b->"rows".equals(b.mode())))
                        return "第 "+(i+1)+" 张表缺少逐行明细，请按 detailTargets 补齐";
                    if(!imported&&!sheet.path("valueTargets").isEmpty()&&onSheet.isEmpty())
                        return "第 "+(i+1)+" 张表未标注，请按 valueTargets 补齐";
                }
            }
            if(fullLayout||imported){
                for(var region:scan.regions()){
                    var targets=region.targets().keySet().stream().filter(c->!keptCells.contains(region.sheet()+"!"+c)).toList();
                    if(targets.isEmpty())continue;
                    if(fullLayout&&marks.stream().noneMatch(b->b.sheet().equals(region.sheet())))
                        return "第 "+region.page()+" 张表未填入数据，请核对 "+String.join("、",targets);
                    var missing=new ArrayList<String>();
                    for(var cell:targets){
                        var b=byCell.get(region.sheet()+"!"+cell);
                        if(b==null||region.detail()!=b.mode().equals("rows"))missing.add(cell);
                    }
                    String position="第 "+region.page()+" 张表第 "+region.row()+" 行";
                    if(fullLayout&&region.detail()&&missing.size()==targets.size())
                        return position+" 缺少逐行明细，请核对 "+String.join("、",missing);
                    if(!missing.isEmpty())notes.add(position+" 有候选位置未填，请核对 "+String.join("、",missing)+"。");
                }
            }
            var totals=new HashMap<List<String>,String>();
            for(var b:marks)if("sum".equals(b.mode())||"count".equals(b.mode())){
                var key=List.of(b.sheet(),b.input(),b.field(),b.mode());
                var first=totals.putIfAbsent(key,b.cell());
                if(first!=null&&notes.size()<12)notes.add("同页 "+first+" 和 "+b.cell()+" 使用完全相同的汇总范围，请核对是否会重复计算。");
            }
            var bands=new LinkedHashMap<String,List<FlowLayout.Binding>>();
            int blankValues=0;
            for(var b:marks)if("rows".equals(b.mode())){
                if(preview.stages().stream().anyMatch(s->s.name().equals(b.input())&&s.count()==0))
                    return "明细 "+b.cell()+" 的取值表为 0 行，请检查关联与筛选条件";
                bands.computeIfAbsent(b.sheet()+"!"+b.cell().replaceAll("[A-Z]",""),k->new ArrayList<>()).add(b);
            }else if("first".equals(b.mode())&&plan.split()==null){
                if(!engine.hasValue(b)){
                    blankValues++;
                    notes.add("单值格 "+b.cell()+" 取到空值，请核对取值规则。");
                }else if(engine.hasMultipleValues(b))notes.add("单值格 "+b.cell()+" 对应多个不同值，当前只取第一行，请核对。");
            }
            if(blankValues==marks.size())return "全部单值格取到空值，请核对来源和取值规则";
            for(var band:bands.values()){
                var blank=band.stream().filter(b->!engine.hasValue(b)).map(FlowLayout.Binding::cell).toList();
                if(blank.size()==band.size())return "从 "+blank.get(0)+" 开始的整段明细均为空，请核对关联和取值字段";
                if(!blank.isEmpty())notes.add("明细列 "+String.join("、",blank)+" 全部为空，请核对来源。");
                var repeated=new LinkedHashMap<List<String>,List<String>>();
                for(var b:band)repeated.computeIfAbsent(List.of(b.input(),b.field()),k->new ArrayList<>()).add(b.cell());
                for(var addresses:repeated.values())if(addresses.size()>1&&notes.size()<12)
                    notes.add("同一明细行的 "+String.join("、",addresses)+" 取自同一列，数值会完全相同，请核对列含义。");
            }
            return null;
        }
        // A filter the model actually proposed may have been bypassed. Report the
        // dependency, never silently redirect the split or remove a source row.
        private String splitError(String issue,Plan plan,List<SourceProfiler.SplitCheck> checks){
            if(!issue.startsWith("SPLIT_EMPTY:"))return issue;
            for(var check:checks)if(check.primary()&&check.blankRows()>0){
                for(int i=0;i<plan.steps().size();i++){
                    var step=plan.steps().get(i);
                    if("filter".equals(step.op())&&"notEmpty".equals(step.fn())
                            &&plan.split().input().equals(step.input())&&plan.split().field().equals(step.field()))
                        return "SPLIT_EMPTY: 拆分主表有 "+check.blankRows()+" 行拆分字段为空。第 "+(i+1)
                                +" 步已筛选该列非空，拆分主表仍指向筛选前的表。请按用户要求核对 split.input 是否应引用筛选结果，并逐项核对取值表和 split.keys";
                }
            }
            return issue;
        }
        boolean verified(JsonNode proposal){
            try{return tested!=null&&tested.equals(merge(ws.basePlan(),proposal,imported));}
            catch(Exception e){return false;}
        }
        private FlowLayout layout()throws IOException{
            if(template==null&&ws.layout()!=null){
                template=new FlowLayout(ws.layoutBytes());
            }
            return template;
        }
        JsonNode execute(String name,String arguments){
            JsonNode parsedArgs=null;
            try{
                Object result=switch(name){
                    case "profile_sources"->profile();
                    case "inspect_layout_and_reference"->{
                        var template=layout();
                        if(template!=null&&layoutInfo==null)layoutInfo=ReferenceComparator.layout(template);
                        var info=new LinkedHashMap<String,Object>();
                        info.put("sheets",template==null?List.of():layoutInfo);
                        if(ws.reference()!=null)info.put("reference",ReferenceComparator.inspectReference(ws.referenceFilename(),ws.referenceBytes(),template));
                        yield info;
                    }
                    case "test_plan"->{
                        priorBest=bestVerified;emptyDetails=0;notes.clear();missingSplitFields.clear();
                        tested=null;books=null;comparison=null;lastValidPatch=null;complete=false;
                        parsedArgs=unpack(arguments);
                        yield test(parsedArgs);
                    }
                    case "compare_reference"->{
                        if(ws.reference()==null)yield Map.of("available",false,"reason","用户未上传历史成品");
                        if(books==null)yield Map.of("available",false,"reason","请先成功调用 test_plan");
                        if(comparison!=null)yield comparison;
                        comparison=json.valueToTree(ReferenceComparator.compare(books,ws.referenceFilename(),ws.referenceBytes(),layout()));
                        ((ObjectNode)comparison).put("guidance",comparison.path("readyToPropose").asBoolean()&&complete?
                                "核心结构与金额已对齐，立即停止调用工具，输出最终方案 JSON，在 message 中说明 advisoryNotes。":
                                complete?"仅修复 actionableIssues，不追求 overallMatch。":"请补全模板标注后重新试算。");
                        rank();
                        yield comparison;
                    }
                    default->Map.of("ok",false,"error","UNKNOWN_TOOL");
                };
                JsonNode data=json.valueToTree(result);
                if("test_plan".equals(name)){
                    lastError=data.path("error").asText(null);
                    if(lastError!=null)((ObjectNode)data).put("errorCode",RepairPrompt.errorCode(lastError));
                }
                return data;
            }catch(Exception e){
                // Parser, POI and engine errors can include raw values, paths and filenames.
                String error=safeError(name,e,parsedArgs);
                if("test_plan".equals(name))lastError=error;
                return json.createObjectNode().put("ok",false).put("error",error).put("errorCode",RepairPrompt.errorCode(error));
            }
        }
        private Run run(Plan plan,JsonNode patch,List<List<Upload>> inputs,Map<String,Object> result)throws IOException{
            var engine=new FlowEngine(()->Thread.currentThread().isInterrupted());
            var formulas=new HashMap<String,ObjectNode>();
            for(var item:patch.path("steps"))if(item instanceof ObjectNode obj&&"formula".equals(item.path("op").asText()))
                formulas.put(item.path("name").asText(),obj);
            if(formulas.isEmpty())return new Run(plan,engine,engine.run(plan,inputs));
            // Resolve only the model's own references, using the same spelling rules
            // as initial design and the columns present *after* earlier edits.
            var preview=engine.runWithStepResolver(plan,inputs,()->{},(index,step,left,right)->{
                var edited=formulas.get(step.name());
                if(edited==null||!"formula".equals(step.op())||step.arg()==null||step.arg().length()>2048)return step;
                try{
                    var input=new DesignFields.Input(step.input(),step.input(),left);
                    String resolved=input.expression(step.arg(),"steps["+index+"]");
                    if(resolved.equals(step.arg()))return step;
                    edited.put("arg",resolved);
                    result.put("alignedReferences",true);
                    ObjectNode aligned=json.valueToTree(step);
                    return json.convertValue(aligned.put("arg",resolved),Step.class);
                }catch(DesignProtocol.Invalid missing){
                    // Keep the original formula for the engine's schema-only diagnostic.
                    return step;
                }
            });
            return new Run(result.containsKey("alignedReferences")?merge(ws.basePlan(),patch,imported):plan,engine,preview);
        }
        private Object test(JsonNode patch)throws IOException{
            if(patch instanceof ObjectNode obj)ProposalReferences.removeEchoes(obj,ws.basePlan());
            // A template page can be filled from a step without exporting that
            // page as a separate data table. Apply a user's closed list before
            // trial and return the very same checked selection to the browser.
            if(imported&&!onlyOutputs.isEmpty()){
                var selected=json.createArrayNode();
                for(int i=0;i<onlyOutputs.size();i++){
                    var name=onlyOutputs.get(i);
                    for(var o:patch.path("outputs"))if(name.equals(o.path("sheet").asText()))selected.add(o);
                    if(selected.size()!=i+1)return Map.of("ok",false,"error",
                            "OUTPUT_MISMATCH: 请按 onlyOutputs 提交输出表，第 "+(i+1)+" 张缺失或重名，请逐字使用指定表名");
                }
                var constrained=(ObjectNode)patch.deepCopy();
                constrained.set("outputs",selected);
                patch=constrained;
            }
            var candidate=merge(ws.basePlan(),patch,imported);
            String blocked=RuleProtection.problem(ws.basePlan(),candidate,locks,onlyEdit);
            if(blocked!=null)return Map.of("ok",false,"error",blocked,"protected",true);
            // Files are fixed for this session. Editing a downstream binding cannot
            // repair a missing reference in an unchanged upstream calculation.
            if(failedFormula!=null&&failedFormula.unchanged(candidate))
                return Map.of("ok",false,"repeatedFailure",true,"failedStep",failedFormula.prefix().size(),"error",failedFormula.error());
            failedFormula=null;
            var inputs=ws.inputs();
            var result=new LinkedHashMap<String,Object>();
            result.put("ok",false);
            var run=run(candidate,patch,inputs,result);
            // Re-evaluate the exact edited patch before any coverage or output checks.
            // A second pass can see downstream fields after a failed step was fixed.
            for(int i=0;i<2&&(imported||run.preview.error()!=null);i++){
                var aligned=ProposalReferences.align((ObjectNode)patch,run.plan,run.preview,userRequest);
                if(aligned.equals(patch))break;
                patch=aligned;
                run=run(merge(ws.basePlan(),patch,imported),patch,inputs,result);
                result.put("alignedReferences",true);
            }
            var plan=run.plan;
            if(plan!=candidate){
                blocked=RuleProtection.problem(ws.basePlan(),plan,locks,onlyEdit);
                if(blocked!=null)return Map.of("ok",false,"error",blocked,"protected",true);
            }
            var engine=run.engine;
            var preview=run.preview;
            // Imported stage and output names are often derived from business filenames.
            var stages=new ArrayList<Object>();
            for(var s:preview.stages())stages.add(Map.of("name","stage"+(stages.size()+1),"rowCount",s.count(),"fields",s.fields()));
            var outputs=new ArrayList<Object>();
            for(var o:preview.outputs())outputs.add(Map.of("sheet",outputs.size()+1,"rowCount",o.count()));
            result.put("stages",stages);
            result.put("outputs",outputs);
            var issues=bindingProblems(patch,plan,preview);
            if(!issues.isEmpty())result.put("bindingIssues",issues);
            if((preview.error()!=null||!issues.isEmpty())&&plan.split()!=null)
                result.put("splitChecks",SourceProfiler.splitChecks(engine,plan,preview,ws.layout()!=null));
            if(emptyFilter(plan,preview)){result.put("error","EMPTY_FILTER_0_ROWS");return result;}
            if(preview.error()!=null){
                var schema=patch instanceof ObjectNode o?o:json.createObjectNode();
                int failed=preview.stages().size()-plan.sources().size();
                if(failed>=0&&failed<plan.steps().size()){
                    result.put("failedStep",failed+1);
                    String issue=RepairPrompt.formulaIssue(plan,preview,failed);
                    if(issue!=null){
                        failedFormula=new FailedFormula(List.copyOf(candidate.steps().subList(0,failed+1)),issue);
                        result.put("error",issue);
                        return result;
                    }
                    // A field may exist upstream and disappear at a join or aggregation.
                    // Only search the failed step, not a valid earlier use of the same field.
                    if(preview.error().contains("找不到列「")||preview.error().contains("包含空值或非数字")){
                        schema=json.createObjectNode();
                        var steps=schema.putArray("steps");
                        for(int i=0;i<failed;i++)steps.addNull();
                        steps.add(json.valueToTree(plan.steps().get(failed)));
                    }
                }
                result.put("error",RepairPrompt.description(preview.error(),schema));
                return result;
            }
            if(!issues.isEmpty()){
                result.put("complete",false);
                result.put("error",issues.get(0));
                return result;
            }
            var template=layout();
            // These notes contain aggregate counts only, never raw source notes or filenames.
            for(int i=0;i<plan.steps().size();i++)if("reconcile".equals(plan.steps().get(i).op()))
                notes.addAll(preview.stages().get(plan.sources().size()+i).notes());
            if(imported||analyzeEdit)notes.addAll(ExcelAnalysis.review(plan,preview,engine));
            String missing=coverageProblem(plan,preview,engine);
            if(missing!=null){
                result.put("complete",false);
                result.put("error","INCOMPLETE_PLAN: "+missing);
                if(plan.split()!=null)result.put("splitChecks",SourceProfiler.splitChecks(engine,plan,preview,template!=null));
                return result;
            }
            var snapshots=new ArrayList<WorkbookSnapshot>();
            TrialResult trial=preview;
            if(plan.split()!=null){
                FlowBatch batch;
                try{
                    batch=new FlowBatch(engine,plan,template,n->plan.activeRule()==null?List.of():serials.preview(plan.activeRule(),n));
                }catch(IllegalArgumentException invalid){
                    var issue=safeError("test_plan",invalid,patch);
                    if(!issue.startsWith("SPLIT_"))throw invalid;
                    var checks=SourceProfiler.splitChecks(engine,plan,preview,template!=null);
                    result.put("error",splitError(issue,plan,checks));
                    result.put("splitChecks",checks);
                    if(!notes.isEmpty())result.put("reviewNotes",notes.stream().limit(12).toList());
                    // Keep names local to this session. Only a stage explicitly referenced
                    // by the model may be named in a focused correction request.
                    var referenced=new HashSet<String>();
                    for(var item:patch.path(template!=null?"bindings":"outputs"))referenced.add(item.path("input").asText());
                    for(var check:checks)if(check.missing()&&!check.primary()){
                        var stage=preview.stages().get(check.stage()-1);
                        if(referenced.contains(stage.name()))missingSplitFields.put(stage.name(),stage.fields());
                    }
                    return result;
                }
                var splitTrial=batch.preview(preview,0);
                trial=splitTrial;
                if(template!=null){
                    emptyDetails=batch.filesWithEmptyDetails();
                    int blank=0;
                    for(var b:plan.bindings())if("first".equals(b.mode())){
                        var coverage=batch.headerCoverage(b);
                        if(coverage.empty()==batch.size())blank++;
                        if(coverage.empty()>0)notes.add(coverage.empty()+" 份文件的单值格 "+b.cell()+" 为空，请核对来源。");
                        if(coverage.mixed()>0)notes.add(coverage.mixed()+" 份文件的单值格 "+b.cell()+" 对应多个不同值，只取了首行，请核对分组。");
                    }
                    if(blank==plan.bindings().size()){
                        result.put("error","INCOMPLETE_PLAN: 分文件后全部单值格为空，请核对分组或取值规则");
                        return result;
                    }
                }
                long total=0;
                for(int i=0;i<batch.size();i++){
                    byte[] bytes=batch.workbook(i);
                    if((total+=bytes.length)>256L*1024*1024)throw new IOException("生成的 Excel 合计超过 256 MB");
                    if(ws.reference()!=null)snapshots.add(new WorkbookSnapshot(bytes,splitTrial.files().get(i).name()));
                }
                result.put("splitSummary",Map.of("fileCount",batch.size(),"filesWithEmptyDetails",emptyDetails));
            }else{
                if(plan.activeRule()!=null)engine.serial(serials.preview(plan.activeRule(),1).get(0));
                if(template==null&&!plan.bindings().isEmpty())throw new IllegalArgumentException("请上传标注对应的 Excel 模板");
                snapshots.add(new WorkbookSnapshot(template==null?engine.export():template.fill(engine,plan.bindings())));
            }
            var summary=FlowDataInspector.inspect(plan,template!=null,inputs,engine,trial).summary();
            result.put("diagnosisSummary",Map.of("status",summary.status(),"groups",summary.groups(),
                    "matchedGroups",summary.matchedGroups(),"findingCount",summary.findings().size()));
            result.put("layoutFilled",template!=null);
            if(!notes.isEmpty())result.put("reviewNotes",List.copyOf(notes));
            lastValidPatch=FlowAssistant.validate(json,((ObjectNode)patch.deepCopy()).put("mode","propose").put("message","已通过本地试算验证，请核对建议方案。").toString());
            for(var step:lastValidPatch.path("steps"))
                if(Set.of("filter","if").contains(step.path("op").asText())&&!step.has("constant"))((ObjectNode)step).put("constant",true);
            tested=plan;
            books=snapshots;
            complete="propose".equals(lastValidPatch.path("mode").asText());
            result.put("ok",complete);
            result.put("complete",complete);
            if(!complete)result.put("error","INCOMPLETE_PLAN: 请提交完整方案");
            rank();
            return result;
        }
    }
}
