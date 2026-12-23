package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ArrayNode;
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
            "inspect_layout_and_reference","分析模板与历史成品","test_plan","试算方案","compare_reference","对比成品差异",
            "inspect_column_profile","检查列类型与空值","inspect_key_relationship","核对关联键匹配率",
            "dry_run_steps","试算加工步骤","inspect_template_sheet","检查模板工作表",
            "inspect_sheet_grid","检查原始表格布局和合并单元格","inspect_stage_sample","读取脱敏样本行");
    private final ObjectMapper json;
    private final SerialService serials;
    AgentTools(ObjectMapper json,SerialService serials){this.json=json.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,DeserializationFeature.FAIL_ON_TRAILING_TOKENS);this.serials=serials;}
    List<Map<String,Object>> toolDefinitions(){return toolDefinitions(false);}
    List<Map<String,Object>> toolDefinitions(boolean allowSampleRows){
        var tools=new ArrayList<Map<String,Object>>();
        TITLES.forEach((name,title)->{
            if(!allowSampleRows&&name.equals("inspect_stage_sample"))return;
            var properties=new LinkedHashMap<String,Object>();
            if(name.equals("test_plan")){
                Map.of("steps","本轮新增或修改的加工步骤","outputs","完整输出表及列映射","bindings","本轮新增或修改的单元格标注").forEach((key,desc)->
                    properties.put(key,Map.of("type","array","items",Map.of("type","object"),"description",desc+"，一次性提交完整补丁，不传 sources")));
                properties.put("remove",Map.of("type","object","description","仅明确删除的 steps 名、outputs 表名、bindings 的 sheet 和 cell、split 布尔值"));
                properties.put("stepOrder",Map.of("type","array","items",Map.of("type","string"),"description","明确调序时提供修改后全部步骤名"));
                properties.put("split",Map.of("type","object","description","拆分主表 input、字段 field 和各表 keys 映射，随完整补丁提交，不传 sources"));
            }
            var required=new ArrayList<String>();
            var source=Map.of("anyOf",List.of(Map.of("type","integer","minimum",1),Map.of("type","string","minLength",1)));
            var keys=Map.of("type","array","items",Map.of("type","string"),"minItems",1,"maxItems",8);
            switch(name){
                case "inspect_sheet_grid" -> {
                    properties.put("source",source);required.add("source");
                    properties.put("startRow",Map.of("type","integer","minimum",1,"maximum",50,"default",1));
                    properties.put("rowCount",Map.of("type","integer","minimum",1,"maximum",25,"default",15));
                }
                case "inspect_stage_sample" -> {
                    properties.put("stage",source);required.add("stage");
                    properties.put("limit",Map.of("type","integer","minimum",1,"maximum",15,"default",10));
                }
                case "inspect_column_profile" -> {
                    properties.put("source",source);
                    properties.put("columns",Map.of("type","array","items",Map.of("type","string"),"minItems",1,"maxItems",32));
                    required.add("source");
                }
                case "inspect_key_relationship" -> {
                    for(String side:List.of("left","right")){
                        properties.put(side+"Source",source);
                        properties.put(side+"Keys",keys);
                    }
                    required.addAll(properties.keySet());
                }
                case "inspect_template_sheet" -> {properties.put("sheet",source);required.add("sheet");}
                case "dry_run_steps" -> {
                    properties.put("steps",Map.of("type","array","items",Map.of("type","object"),"maxItems",40));
                    properties.put("remove",Map.of("type","object","properties",Map.of("steps",Map.of("type","array","items",Map.of("type","string"))),"additionalProperties",false));
                    properties.put("stepOrder",Map.of("type","array","items",Map.of("type","string")));
                    required.add("steps");
                }
            }
            tools.add(Map.of("type","function","function",Map.of("name",name,"description",title,
                    "parameters",Map.of("type","object","properties",properties,"required",required,"additionalProperties",false))));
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
        if(!Set.of("test_plan","dry_run_steps").contains(toolName))return "INVALID_WORKBOOK";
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
            if(comparison==null&&other.comparison!=null)return false;
            if(comparison!=null&&other.comparison==null)return true;
            if(comparison!=null&&other.comparison!=null){
                if(actionableCount!=other.actionableCount)return actionableCount<other.actionableCount;
                if(overallMatch!=other.overallMatch)return overallMatch;
            }
            if(emptyDetails!=other.emptyDetails)return emptyDetails<other.emptyDetails;
            if(coveredSheets!=other.coveredSheets)return coveredSheets>other.coveredSheets;
            if(notes.size()!=other.notes.size())return notes.size()<other.notes.size();
            if(bindingCount!=other.bindingCount)return bindingCount>other.bindingCount;
            return true;
        }
    }
    private record Run(Plan plan,FlowEngine engine,Preview preview){}
    // Local comparison only. Do not serialize the plan or operands in tool feedback.
    record NumericAttempt(List<Step> steps,FlowLayout.Binding binding,FlowBatch.Split split){}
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
        plan.outputs().forEach(o->fed.add(o.input()));
        plan.bindings().stream().filter(b->"rows".equals(b.mode())).forEach(b->fed.add(b.input()));
        return plan.steps().stream().anyMatch(s->"filter".equals(s.op())&&s.constant()&&
                Set.of("eq","ne","in","notIn","contains").contains(s.fn())&&fed.contains(s.name())&&
                counts.getOrDefault(s.input(),0)>0&&counts.getOrDefault(s.name(),-1)==0);
    }
    // Only immutable input analysis is shared. Trials, access decisions and
    // candidate plans always belong to the newly submitted answer.
    record Preparation(SourceProfiler.Profile profile,WorkbookView view,TemplateDesign.Survey survey,
                       JsonNode reference,ObjectNode facts,Set<String> policy,PythonAnalysis.Check check){}
    class Session {
        Preparation preparation(ObjectNode facts){
            return new Preparation(profile,view,survey,referenceInference,facts.deepCopy(),mask==null?Set.of():mask.policy(),pythonCheck);
        }
        void restore(Preparation previous){
            profile=previous.profile();
            view=previous.view();
            survey=previous.survey();
            referenceInference=previous.reference();
        }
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
        // Private snapshots are never part of model feedback. Indices refer to the merged plan.
        Plan attempted;
        ObjectNode attemptedPatch;
        JsonNode lastDryRunPatch;
        JsonNode trialFailure;
        final Set<String> deferredCells=new HashSet<>();
        boolean blocked;
        JsonNode locks,onlyEdit,referenceInference;
        JsonNode lastSplitIssue;
        ObjectNode lastSplitPatch;
        boolean analyzeEdit,confirmedFirst,confirmedRepeat;
        private FailedFormula failedFormula;
        NumericAttempt numericAttempt;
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
        PythonAnalysis.Check pythonCheck;
        boolean pythonUnverified;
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
            this(ws,hints,fullLayout,imported,onlyOutputs,userRequest,false,null);
        }
        private final boolean allowSampleRows;
        private final ModelMask mask;
        Session(AgentWorkspaceService.Workspace ws,JsonNode hints,boolean fullLayout,boolean imported,List<String> onlyOutputs,
                String userRequest,boolean allowSampleRows,ModelMask mask){
            this.allowSampleRows=allowSampleRows;this.mask=mask;
            this.ws=ws;this.hints=hints;this.fullLayout=fullLayout;this.imported=imported;this.onlyOutputs=onlyOutputs;
            this.userRequest=userRequest;disclosures(json.createObjectNode());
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
        private record BindingProblems(List<String> messages,Integer failed){}
        private BindingProblems bindingProblems(JsonNode patch,Plan plan,Preview preview)throws IOException{
            if(ws.layout()==null||patch.path("bindings").isEmpty()||preview.stages().size()<plan.sources().size())
                return new BindingProblems(List.of(),null);
            survey(preview.stages().stream().limit(plan.sources().size()).flatMap(s->s.fields().stream()).toList());
            var existing=Objects.requireNonNullElse(ws.basePlan().bindings(),List.<FlowLayout.Binding>of());
            // Use the same selectable cells as the editor. POI can create new
            // rows beyond this area, but those cannot be reviewed or applied.
            var unseen=new HashSet<String>();
            var merged=new HashMap<String,Integer>();
            for(int i=0;i<plan.bindings().size();i++){
                var b=plan.bindings().get(i);
                String at=b.sheet()+"!"+b.cell();
                merged.put(at,i);
                if(!existing.contains(b))unseen.add(at);
            }
            Integer failed=null;
            var protectedTargets=new ArrayList<String>();
            int page=0;
            for(var sheet:view.sheets()){
                page++;
                for(var line:sheet.lines())for(var cell:line.cells())
                    if(unseen.remove(sheet.name()+"!"+cell.address())&&!TemplateDesign.writable(cell.text())&&protectedTargets.size()<20){
                        if(failed==null)failed=merged.get(sheet.name()+"!"+cell.address());
                        protectedTargets.add("第 "+page+" 张表 "+cell.address());
                    }
            }
            var issues=new ArrayList<String>();
            if(!protectedTargets.isEmpty())issues.add("INCOMPLETE_PLAN: "+String.join("、",protectedTargets)+" 是固定内容或公式，请保留");
            var indexes=new HashMap<String,Integer>();
            for(int i=0;i<preview.stages().size();i++)indexes.put(preview.stages().get(i).name(),i);
            var bindings=patch.path("bindings");
            for(int i=0;i<bindings.size()&&issues.size()<24;i++){
                var mark=bindings.path(i);
                String at=mark.path("sheet").asText()+"!"+mark.path("cell").asText();
                Integer index=merged.get(at);
                int before=issues.size();
                if(unseen.contains(at))
                    issues.add("LAYOUT_INVALID: bindings["+i+"] 不在可标注范围内，核对页名、行列上限和合并区域左上角，不可添加模板中没有的区域");
                // Compare resolved source aliases and remember the merged index, not the patch index.
                var binding=index==null?null:plan.bindings().get(index);
                var stage=indexes.get(binding==null?mark.path("input").asText():binding.input());
                String field=binding==null?mark.path("field").asText():binding.field();
                if(stage==null){
                    if(preview.error()==null)issues.add("INPUT_NOT_FOUND: 找不到输入表，请核对 bindings["+i+"].input");
                }else if(!preview.stages().get(stage).fields().contains(field))
                    issues.add("FIELD_NOT_FOUND: bindings["+i+"].field 在 stage"+(stage+1)+" 中不存在，请核对实际列名");
                if(before==0&&!issues.isEmpty())failed=index;
            }
            return new BindingProblems(issues,failed);
        }
        boolean required(String sheet,String cell){
            for(var hint:hints)if(sheet.equals(hint.path("sheet").asText())&&"fill".equals(hint.path("directives").path(cell).asText()))return true;
            return false;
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
                        if(b==null&&!deferredCells.contains(sheet+"!"+at))return "漏填用户指定的第 "+(i+1)+" 张表 "+at+"，请按原要求补充该格并保留其余标注";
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
        ObjectNode qualityFindings(){
            var issues=json.createObjectNode();
            if(!complete)return issues;
            if(emptyDetails>0)issues.put("filesWithEmptyDetails",emptyDetails);
            var important=notes.stream().filter(n->!confirmedFirst||!n.contains("多个不同值")).filter(n->n.matches(".*(全部为空|多个不同值|重复计算|取到空值|数值会完全相同|关联后|重复计入|同时计入|单值格 .* 为空).*")).limit(12).toList();
            if(!important.isEmpty())issues.set("reviewNotes",json.valueToTree(important));
            if(comparison!=null&&!comparison.path("actionableIssues").isEmpty())
                issues.set("actionableIssues",comparison.get("actionableIssues"));
            return issues;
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
        // The engine and its rows remain local. Never serialize a Run or Sample.
        private Run inspection;
        private Run stages(Plan plan)throws IOException{
            var engine=new FlowEngine(()->Thread.currentThread().isInterrupted());
            // FlowEngine requires a destination. Use an identity projection as in
            // DesignCompiler.work, without evaluating any delivery configuration.
            var check=new Output("check",plan.sources().get(0).name(),List.of());
            var local=new Plan(plan.sources(),plan.steps(),List.of(check),null,List.of());
            return new Run(local,engine,engine.run(local,ws.inputs()));
        }
        private Sample stage(JsonNode id)throws IOException{
            if(inspection==null)inspection=stages(ws.basePlan());
            var list=inspection.preview.stages();
            if(id.isTextual())for(var stage:list)if(stage.name().equals(id.asText()))return stage;
            String index=id.asText().replaceFirst("^(stage|S)","");
            if(!index.matches("[1-9][0-9]?"))throw new IOException();
            return list.get(Integer.parseInt(index)-1);
        }
        private List<String> names(JsonNode list,int limit)throws IOException{
            if(!list.isArray()||list.isEmpty()||list.size()>limit)throw new IOException();
            var result=new ArrayList<String>();
            for(var field:list){
                if(!field.isTextual()||field.asText().isBlank())throw new IOException();
                result.add(field.asText());
            }
            return result;
        }
        private String masked(String text){return mask==null?text:mask.hide(text);}
        private Object grid(JsonNode args)throws IOException{
            var sources=ws.basePlan().sources();
            String id=args.path("source").asText();
            int index=-1;
            for(int i=0;i<sources.size();i++)if(id.equals(sources.get(i).name())){index=i;break;}
            if(index<0&&id.matches("(stage|S)?[1-9][0-9]?"))index=Integer.parseInt(id.replaceFirst("^(stage|S)",""))-1;
            var source=sources.get(index);
            return TabularReader.grid(ws.inputs().get(index).get(0),source,args.path("startRow").asInt(1),
                    Math.min(25,args.path("rowCount").asInt(15)),allowSampleRows,this::masked);
        }
        private Object sample(JsonNode args)throws IOException{
            var sample=stage(args.path("stage"));
            int limit=Math.max(1,Math.min(15,args.path("limit").asInt(10)));
            var rows=sample.rows().stream().limit(limit).map(line->line.values().stream()
                    .map(this::masked).map(v->v.substring(0,Math.min(60,v.length()))).toList()).toList();
            return Map.of("fields",sample.fields().stream().map(this::masked).toList(),"rows",rows,"rowCount",sample.count());
        }
        private Object columns(JsonNode args)throws IOException{
            var source=stage(args.path("source"));
            if(ws.basePlan().sources().stream().noneMatch(s->s.name().equals(source.name())))throw new IOException();
            var fields=args.has("columns")?names(args.path("columns"),32):source.fields().stream().limit(32).toList();
            return Map.of("columns",SourceProfiler.columns(inspection.engine,source,fields),"totalRows",source.count());
        }
        private Object relationship(JsonNode args)throws IOException{
            var left=stage(args.path("leftSource"));
            var right=stage(args.path("rightSource"));
            var a=names(args.path("leftKeys"),8);
            var b=names(args.path("rightKeys"),8);
            if(a.size()!=b.size())throw new IOException();
            return SourceProfiler.relationship(inspection.engine,left,a,right,b);
        }
        private DesignFields.PivotHeaders pivotHeaders(Plan plan,Preview preview){
            var headers=new DesignFields.PivotHeaders();
            if(!allowSampleRows)for(int i=plan.sources().size();i<preview.stages().size();i++)
                headers.observe(plan.steps().get(i-plan.sources().size()),preview.stages().get(i).fields());
            return headers;
        }
        private Object dryRun(JsonNode patch)throws IOException{
            if(!patch.path("steps").isArray()||patch.has("sources")||patch.has("outputs")||patch.has("bindings")||patch.has("split")
                    ||patch.path("remove").size()>(patch.path("remove").has("steps")?1:0))throw new IOException("invalid_template_edit");
            var plan=merge(ws.basePlan(),patch,false);
            String blocked=RuleProtection.problem(ws.basePlan(),plan,locks,onlyEdit);
            if(blocked!=null)return Map.of("ok",false,"protected",true,"error",blocked,"errorCode",RepairPrompt.errorCode(blocked),"failedStep",0);
            inspection=stages(plan);
            var preview=inspection.preview;
            var headers=pivotHeaders(plan,preview);
            var result=json.createObjectNode().put("ok",preview.error()==null);
            var list=result.putArray("stages");
            var counts=new HashMap<String,Integer>();
            int index=0;
            for(var stage:preview.stages()){
                int n=index++-plan.sources().size();
                var step=n<0?null:plan.steps().get(n);
                int before=step==null?stage.count():counts.getOrDefault(step.input(),0);
                counts.put(stage.name(),stage.count());
                var item=list.addObject().put("name","stage"+index).put("rowCount",stage.count()).put("inputRowCount",before)
                        .put("rowDeltaRatio",before==0?0:(double)(stage.count()-before)/before);
                item.set("fields",json.valueToTree(headers.visible(stage)));
                var warnings=item.putArray("warnings");
                if(step!=null&&"filter".equals(step.op())&&stage.count()==0)warnings.add("EMPTY_FILTER_0_ROWS");
                if(step!=null&&"join".equals(step.op())&&stage.count()>1.2*before)warnings.add("JOIN_ROW_AMPLIFICATION");
            }
            if(preview.error()!=null){
                int failed=index-plan.sources().size();
                if(inspection.engine.failedNumber()!=null)result.setAll(stepNumberFailure(inspection,failed));
                else{
                    String error=stepError(plan,preview,failed,patch);
                    result.put("failedStep",Math.max(0,failed+1)).put("error",error).put("errorCode",RepairPrompt.errorCode(error));
                }
            }
            if(preview.error()==null)lastDryRunPatch=stepEdits(patch);
            return result;
        }
        // Strip prose, tool metadata and delivery sections before a patch can leave this session.
        ObjectNode stepEdits(JsonNode patch){
            var edits=json.createObjectNode();
            if(patch.path("steps").isArray())edits.set("steps",patch.get("steps").deepCopy());
            if(patch.has("stepOrder"))edits.set("stepOrder",patch.get("stepOrder"));
            if(patch.at("/remove/steps").isArray())edits.putObject("remove").set("steps",patch.at("/remove/steps"));
            return edits;
        }
        private Plan lastPlan(boolean dry){return dry&&inspection!=null?inspection.plan:attempted;}
        void missingQuestion(ArrayNode questions,boolean dry,JsonNode failure){
            var plan=lastPlan(dry);
            if(plan==null)return;
            int step=failure.path("failedStep").asInt()-1,binding=failure.path("failedBinding").asInt(-1);
            String input,field;
            if(step>=0&&step<plan.steps().size()){
                var item=plan.steps().get(step);
                input=item.input();
                field=item.field();
            }else if(binding>=0&&binding<plan.bindings().size()){
                var item=plan.bindings().get(binding);
                input=item.input();
                field=item.field();
            }else return;
            if(field==null||!field.equals(RepairPrompt.safeName(field)))return;
            // Use the filtered stage catalog, never the raw preview or local table names.
            int n=plan.sources().size();
            String label=null;
            int index=-1;
            for(int i=0;i<n;i++)if(plan.sources().get(i).name().equals(input)){index=i;label="S"+(i+1);}
            for(int i=0;i<plan.steps().size();i++)if(plan.steps().get(i).name().equals(input)){index=n+i;label=input;}
            var columns=new ArrayList<String>();
            for(var col:failure.path("stages").path(index).path("fields"))if(col.isTextual())columns.add(col.asText());
            if(!columns.isEmpty()&&!columns.contains(field))MidflightCheckpoint.missing(questions,label,field,columns,binding>=0);
        }
        ObjectNode verifiedPrefix(boolean dry,JsonNode patch,JsonNode failure){
            var plan=lastPlan(dry);
            if(!dry&&attemptedPatch==null)return json.createObjectNode();
            var edits=stepEdits(dry?patch:attemptedPatch);
            if(plan==null||edits.path("steps").isEmpty())return json.createObjectNode();
            int sources=plan.sources().size();
            int count=Math.min(failure.path("stages").size()-sources,failure.path("failedStep").asInt(Integer.MAX_VALUE)-1);
            var passed=new HashSet<String>();
            for(int i=0;i<count&&i<plan.steps().size();i++){
                var step=plan.steps().get(i);
                if("filter".equals(step.op())&&failure.path("stages").path(sources+i).path("rowCount").asInt()==0)break;
                passed.add(step.name());
            }
            var steps=edits.withArray("steps");
            for(int i=steps.size()-1;i>=0;i--)if(!passed.contains(steps.get(i).path("name").asText()))steps.remove(i);
            if(passed.size()<plan.steps().size())edits.remove("stepOrder");
            return edits;
        }
        private String stepError(Plan plan,Preview preview,int failed,JsonNode patch){
            if(failed>=0&&failed<plan.steps().size()){
                var issue=RepairPrompt.stepIssue(plan,preview,failed);
                if(issue!=null)return issue;
            }
            ObjectNode schema=patch instanceof ObjectNode o?o:json.createObjectNode();
            if(failed>=0&&failed<plan.steps().size()&&preview.error().contains("找不到列「")){
                // A merged plan may have unchanged steps before the patch. Match only the failed step.
                schema=json.createObjectNode();
                var steps=schema.putArray("steps");
                for(int i=0;i<failed;i++)steps.addNull();
                steps.add(json.valueToTree(plan.steps().get(failed)));
            }
            return RepairPrompt.description(preview.error(),schema);
        }
        private ObjectNode stepNumberFailure(Run run,int failed){
            numericAttempt=new NumericAttempt(run.plan.steps().subList(0,failed+1),null,null);
            return RepairPrompt.numberFailure(run.engine,run.preview,failed);
        }
        private ObjectNode sumFailure(Run run,InvalidSum invalid){
            numericAttempt=new NumericAttempt(run.plan.steps(),invalid.binding,run.plan.split());
            return RepairPrompt.sumFailure(run.plan,run.preview,invalid);
        }
        private Object sheet(JsonNode id)throws IOException{
            var pages=structure().sheets();
            int index=id.asInt()-1;
            if(id.isTextual())for(int i=0;i<pages.size();i++)if(pages.get(i).name().equals(id.asText()))index=i;
            var page=pages.get(index);
            var hint=hints.path(index);
            if(!page.name().equals(hint.path("sheet").asText())){
                hint=json.createObjectNode();
                for(var candidate:hints)if(page.name().equals(candidate.path("sheet").asText())){hint=candidate;break;}
            }
            var result=json.createObjectNode().put("sheet",index+1).put("rows",page.lines().size()).put("columns",page.widths().size());
            var labels=result.putObject("labels");
            var directives=result.putObject("directives");
            var detail=result.putArray("detailTargets");
            var values=result.putArray("valueTargets");
            var fixed=result.putArray("fixedCells");
            var formulas=result.putArray("formulaCells");
            var merged=result.putArray("mergedRegions");
            var targets=new HashMap<String,Boolean>();
            for(var region:survey().regions())if(region.page()==index+1)
                region.targets().keySet().forEach(at->targets.put(at,region.detail()));
            var known=new HashSet<String>();
            for(var source:profile().sources())for(var col:source.columns())known.add(col.name());
            for(var line:page.lines())for(var cell:line.cells()){
                String at=cell.address(),text=cell.text().strip();
                if(cell.across()>1||cell.down()>1)merged.addObject().put("cell",at).put("rows",cell.down()).put("columns",cell.across());
                String directive=hint.path("directives").path(at).asText();
                if(Set.of("fill","keep").contains(directive))directives.put(at,directive);
                if(!TemplateDesign.writable(text)){
                    fixed.add(at);
                    if(text.startsWith("="))formulas.add(at);
                    else if(known.contains(text)||text.matches("合计|小计|总计"))labels.put(at,text);
                }else if(!"keep".equals(directive)){
                    if(hint.path("detailTargets").has(at)||Boolean.TRUE.equals(targets.get(at)))detail.add(at);
                    else if(hint.path("valueTargets").has(at)||targets.containsKey(at)||"fill".equals(directive))values.add(at);
                }
            }
            return result;
        }

        private final Map<String,String> privatePrefixes=new LinkedHashMap<>();
        void disclosures(JsonNode state){
            privatePrefixes.clear();
            int i=0;
            for(var source:ws.basePlan().sources()){
                if(!source.name().equals(state.at("/plan/sources/"+i+"/name").asText()))
                    privatePrefixes.put(source.name()+".","S"+(i+1)+".");
                i++;
            }
        }
        // The browser normally supplies all source names. For partial contexts
        // keep local names out of the final SSE patch as well as trial feedback.
        JsonNode publicPatch(JsonNode patch)throws IOException{
            if(privatePrefixes.isEmpty())return patch;
            var aliases=new LinkedHashMap<String,String>();
            int index=0;
            for(var source:ws.basePlan().sources()){
                String alias=SourceReferences.alias(++index);
                if(!privatePrefixes.containsKey(source.name()+"."))continue;
                if(ws.basePlan().sources().stream().anyMatch(s->s.name().equals(alias))
                        ||ws.basePlan().steps().stream().anyMatch(s->s.name().equals(alias)))throw new IOException("alias_conflict");
                for(var step:patch.path("steps"))if(alias.equals(step.path("name").asText()))throw new IOException("alias_conflict");
                aliases.put(source.name(),alias);
            }
            return visible(patch,aliases,"");
        }
        JsonNode delivery(JsonNode patch)throws IOException{
            var result=publicPatch(patch);
            if(result!=patch&&bestVerified!=null&&"propose".equals(patch.path("mode").asText())
                    &&!bestVerified.plan().equals(merge(ws.basePlan(),result,imported)))throw new IOException("alias_conflict");
            return result;
        }
        private JsonNode safeFields(JsonNode data){
            var result=privatePrefixes.isEmpty()?data:visible(data,Map.of(),"");
            // Preserve column positions without echoing a sensitive header via the stage list.
            if(numericAttempt!=null||result.has("error"))for(var stage:result.path("stages")){
                if(stage.path("fields") instanceof com.fasterxml.jackson.databind.node.ArrayNode fields)
                    for(int i=0;i<fields.size();i++){
                        String field=fields.get(i).asText();
                        if(!field.equals(RepairPrompt.safeName(field)))fields.set(i,json.nullNode());
                    }
            }
            return result;
        }
        private JsonNode visible(JsonNode data,Map<String,String> aliases,String key){
            if(data.isTextual()){
                String text=data.asText();
                if("input".equals(key)||"right".equals(key))text=aliases.getOrDefault(text,text);
                if(aliases.isEmpty()){
                    var entries=privatePrefixes.entrySet().stream()
                            .sorted(Comparator.<Map.Entry<String,String>>comparingInt(e->e.getKey().length()).reversed()).toList();
                    for(var e:entries)text=text.replace(e.getKey(),e.getValue());
                }else{
                    var entries=aliases.entrySet().stream()
                            .sorted(Comparator.<Map.Entry<String,String>>comparingInt(e->e.getKey().length()).reversed()).toList();
                    for(var e:entries)text=text.replace(e.getKey()+".",e.getValue()+".");
                }
                return json.getNodeFactory().textNode(text);
            }
            if(data.isObject()){
                var result=json.createObjectNode();
                data.fields().forEachRemaining(e->{
                    var k="keys".equals(key)?aliases.getOrDefault(e.getKey(),e.getKey()):e.getKey();
                    result.set(k,visible(e.getValue(),aliases,e.getKey()));
                });
                return result;
            }
            if(data.isArray()){
                var result=json.createArrayNode();
                data.forEach(item->result.add(visible(item,aliases,key)));
                return result;
            }
            return data;
        }
        JsonNode execute(String name,String arguments){
            numericAttempt=null;
            JsonNode parsedArgs=null;
            try{
                Object result=switch(name){
                    case "profile_sources"->profile();
                    case "inspect_sheet_grid"->grid(unpack(arguments));
                    case "inspect_stage_sample"->allowSampleRows?sample(unpack(arguments)):Map.of("ok",false,"error","UNKNOWN_TOOL");
                    case "inspect_column_profile"->columns(unpack(arguments));
                    case "inspect_key_relationship"->relationship(unpack(arguments));
                    case "inspect_template_sheet"->sheet(unpack(arguments).path("sheet"));
                    case "dry_run_steps"->{parsedArgs=unpack(arguments);yield dryRun(parsedArgs);}
                    case "inspect_layout_and_reference"->{
                        var template=layout();
                        if(template!=null&&layoutInfo==null)layoutInfo=ReferenceComparator.layout(template);
                        var info=new LinkedHashMap<String,Object>();
                        info.put("sheets",template==null?List.of():layoutInfo);
                        if(ws.reference()!=null)info.put("reference",ReferenceComparator.inspectReference(ws.referenceFilename(),ws.referenceBytes(),template));
                        if(ws.reference()!=null&&template!=null){
                            if(referenceInference==null)try{
                                referenceInference=ReferenceInference.infer(ws,profile(),survey(),hints);
                            }catch(IOException|IllegalArgumentException unavailable){
                                referenceInference=json.createObjectNode().put("partial",true);
                            }
                            info.put("referenceInference",referenceInference);
                        }
                        yield info;
                    }
                    case "test_plan"->{
                        lastSplitIssue=null;lastSplitPatch=null;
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
                if(data.path("protected").asBoolean())blocked=true;
                if("test_plan".equals(name)){
                    lastError=data.path("error").asText(null);
                    if(lastError!=null)((ObjectNode)data).put("errorCode",RepairPrompt.errorCode(lastError));
                    if(!data.path("repeatedFailure").asBoolean())trialFailure=lastError==null?null:data;
                }
                return safeFields(data);
            }catch(Exception e){
                // Parser, POI and engine errors can include raw values, paths and filenames.
                String error=safeError(name,e,parsedArgs);
                if("test_plan".equals(name)){
                    lastError=error;
                    if("DO_NOT_MODIFY_SOURCES".equals(RepairPrompt.errorCode(error)))blocked=true;
                }
                var failure=json.createObjectNode().put("ok",false).put("error",error).put("errorCode",RepairPrompt.errorCode(error));
                if("dry_run_steps".equals(name))failure.put("failedStep",0);
                return safeFields(failure);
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
            attempted=null;attemptedPatch=null;trialFailure=null;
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
            attempted=plan;
            attemptedPatch=((ObjectNode)patch).deepCopy();
            var engine=run.engine;
            var preview=run.preview;
            // Imported stage and output names are often derived from business filenames.
            var stages=new ArrayList<Object>();
            var headers=pivotHeaders(plan,preview);
            for(var s:preview.stages())stages.add(Map.of("name","stage"+(stages.size()+1),"rowCount",s.count(),
                    "fields",headers.visible(s)));
            var outputs=new ArrayList<Object>();
            for(var o:preview.outputs())outputs.add(Map.of("sheet",outputs.size()+1,"rowCount",o.count()));
            result.put("stages",stages);
            result.put("outputs",outputs);
            var problems=bindingProblems(patch,plan,preview);
            var issues=problems.messages();
            if(!issues.isEmpty())result.put("bindingIssues",issues);
            if((preview.error()!=null||!issues.isEmpty())&&plan.split()!=null)
                result.put("splitChecks",SourceProfiler.splitChecks(engine,plan,preview,ws.layout()!=null));
            if(emptyFilter(plan,preview)){result.put("error","EMPTY_FILTER_0_ROWS");return result;}
            if(preview.error()!=null){
                int failed=preview.stages().size()-plan.sources().size();
                if(failed>=0&&failed<plan.steps().size()){
                    result.put("failedStep",failed+1);
                    String issue=RepairPrompt.formulaIssue(plan,preview,failed);
                    if(issue!=null){
                        failedFormula=new FailedFormula(List.copyOf(candidate.steps().subList(0,failed+1)),issue);
                        result.put("error",issue);
                        return result;
                    }
                    if(engine.failedNumber()!=null)return json.<ObjectNode>valueToTree(result).setAll(stepNumberFailure(run,failed));
                }
                result.put("error",stepError(plan,preview,failed,patch));
                return result;
            }
            // A model cannot repair a duplicate key by silently authorizing a larger join.
            // Only the user-confirmed shared-detail projection may introduce this expansion.
            if(!confirmedRepeat){
                var rows=new HashMap<String,Integer>();
                preview.stages().forEach(s->rows.put(s.name(),s.count()));
                for(int i=0;i<plan.steps().size();i++){
                    var step=plan.steps().get(i);
                    if("join".equals(step.op())&&"manyToMany".equals(step.fn())
                            &&rows.getOrDefault(step.name(),0)>rows.getOrDefault(step.input(),0)&&!ws.basePlan().steps().contains(step)){
                        result.put("failedStep",i+1);
                        result.put("error","JOIN_CONFIRMATION: 多对多关联会重复明细，需确认分配规则，不能直接放宽关联方式");
                        return result;
                    }
                }
            }
            if(!issues.isEmpty()){
                result.put("complete",false);
                result.put("error",issues.get(0));
                if(problems.failed()!=null)result.put("failedBinding",problems.failed());
                return result;
            }
            var template=layout();
            // These notes contain aggregate counts only, never raw source notes or filenames.
            for(int i=0;i<plan.steps().size();i++)if("reconcile".equals(plan.steps().get(i).op()))
                notes.addAll(preview.stages().get(plan.sources().size()+i).notes());
            if(imported||analyzeEdit)notes.addAll(ExcelAnalysis.review(plan,preview,engine));
            else {
                var counts=new HashMap<String,Integer>();
                for(var stage:preview.stages())counts.put(stage.name(),stage.count());
                for(var step:plan.steps())if("join".equals(step.op())&&counts.get(step.name())>1.2*counts.get(step.input()))
                    notes.add("关联后行数增加超过 20%，请核对重复匹配。");
            }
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
                }catch(InvalidSum invalid){
                    return json.<ObjectNode>valueToTree(result).setAll(sumFailure(run,invalid));
                }catch(IllegalArgumentException invalid){
                    String issue;
                    if(invalid instanceof SplitIssue.EmptyKey empty){
                        // Retain the actual aligned trial privately, never the raw model
                        // arguments. The tool response contains only the measured issue.
                        var detail=empty.issue();
                        lastSplitIssue=json.valueToTree(detail);
                        lastSplitPatch=((ObjectNode)patch).deepCopy();
                        result.put("splitIssue",detail);
                        issue="SPLIT_EMPTY: "+detail.message();
                        if(detail.filterUsable())issue+=detail.primary()?" 请核对 split.input。":" 请核对取值表和 split.keys。";
                    }else issue=safeError("test_plan",invalid,patch);
                    if(!issue.startsWith("SPLIT_"))throw invalid;
                    var checks=SourceProfiler.splitChecks(engine,plan,preview,template!=null);
                    result.put("error",issue);
                    result.put("splitChecks",checks);
                    if(!notes.isEmpty())result.put("reviewNotes",notes.stream().limit(12).toList());
                    // Keep names local to this session. Only a stage explicitly referenced
                    // by the model may be named in a focused correction request.
                    var referenced=new HashSet<String>();
                    for(var item:patch.path(template!=null?"bindings":"outputs"))referenced.add(item.path("input").asText());
                    for(var check:checks)if(check.missing()&&!check.primary()){
                        var stage=preview.stages().get(check.stage()-1);
                        if(referenced.contains(stage.name()))missingSplitFields.put(stage.name(),headers.visible(stage));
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
                try{
                    snapshots.add(new WorkbookSnapshot(template==null?engine.export():template.fill(engine,plan.bindings())));
                }catch(InvalidSum invalid){
                    return json.<ObjectNode>valueToTree(result).setAll(sumFailure(run,invalid));
                }
            }
            if(pythonUnverified)notes.add(0,"Python 未得到可用的独立核算结果，请复核标准步骤的取数口径。");
            if(pythonCheck!=null){
                String comparison=plan.split()==null&&snapshots.size()==1?
                        pythonCheck.compare(snapshots.get(0).bytes()):"不可核对";
                result.put("pythonComparison",comparison);
                if(!"一致".equals(comparison)){
                    String warning="Python 独立核算与第 "+pythonCheck.sheet()+" 表 "+pythonCheck.cell()+" "+comparison+"，请复核口径";
                    notes.add(0,warning);
                }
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
