package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ExecutionException;

/** Local-only recovery. A reduced patch must pass the same export and protection checks as a model edit. */
final class VerifiedFallback {
    interface Trial {
        JsonNode run(ObjectNode patch)throws IOException,InterruptedException,ExecutionException;
    }
    private final AgentTools.Session session;
    private final List<String> pending=new ArrayList<>();

    VerifiedFallback(AgentTools.Session session){this.session=session;}

    static ObjectNode mark(ObjectNode result,List<String> pending){
        var original=result.path("reviewNotes");
        var notes=result.putArray("reviewNotes");
        pending.forEach(notes::add);
        original.forEach(notes::add);
        return result.put("fallback",true).put("message","已先给出经本地试算的保底方案，以下 "+notes.size()+" 项需确认或补充。");
    }
    static String reason(JsonNode issue){
        String code=issue.path("errorCode").asText();
        var advice=RepairPrompt.stepAdvice(code);
        if(advice!=null)return advice;
        return switch(code){
            case "INVALID_NUMBER","GROUP_INVALID_NUMBER" -> issue.at("/numberIssue/cleanableRows").asInt()>0?
                    "数值格式异常，请核对原表或另行开启数值格式清理后复算，本方案未开启清理":
                    "数值中有空白或非数字，请核对取值列和原始记录";
            case "FIELD_NOT_FOUND","FORMULA_MISSING_COLUMN" -> "引用列不存在，请核对上游列名";
            case "INPUT_NOT_FOUND" -> "取值表不存在，请确认来源";
            case "EMPTY_FILTER_0_ROWS" -> "筛选后没有记录，请核对筛选条件";
            case "SUBTOTAL_COLUMNS" -> "小计列冲突，请确认分组、金额和标签列";
            case "LAYOUT_INVALID","INCOMPLETE_PLAN" -> "标注不符合模板要求，请核对可填写区域";
            default -> "试算未通过，请确认取数和计算规则";
        };
    }
    private String position(String sheet,String cell){
        int page=0;
        if(session.ws.layout()!=null)try{
            for(var tab:session.structure().sheets()){
                page++;
                if(tab.name().equals(sheet))return "第 "+page+" 张表 "+cell;
            }
        }catch(IOException ignored){ /* use the address only */ }
        return cell;
    }
    String problem(){
        var issue=session.trialFailure;
        if(issue==null)return "未能核验后续修改，请核对所需的取数和计算规则";
        int index=issue.path("failedBinding").asInt(-1);
        if(session.attempted!=null&&index>=0&&index<session.attempted.bindings().size()){
            var b=session.attempted.bindings().get(index);
            String cell=b.cell().matches("[A-Z]{1,2}[1-9][0-9]{0,2}")?position(b.sheet(),b.cell()):"该位置";
            return cell+" 的标注暂未应用，"+reason(issue);
        }
        int n=issue.path("failedStep").asInt();
        return (n>0?"第 "+n+" 步暂未应用，":"")+reason(issue);
    }

    private ObjectNode reduce(){
        var plan=session.attempted;
        var issue=session.trialFailure;
        if(plan==null||issue==null||session.attemptedPatch.has("remove")||session.attemptedPatch.has("stepOrder"))return null;
        // Never rescue a partial design by accepting an unconfirmed expansion of the source rows.
        for(var step:plan.steps())if("join".equals(step.op())&&Set.of("oneToMany","manyToMany").contains(Objects.toString(step.fn(),"")))return null;
        var patch=session.attemptedPatch.deepCopy();
        int index=issue.path("failedBinding").asInt(-1);
        if(index>=0&&index<plan.bindings().size()){
            var b=plan.bindings().get(index);
            if(!b.cell().matches("[A-Z]{1,2}[1-9][0-9]{0,2}"))return null;
            var cells=patch.withArray("bindings");
            int size=cells.size();
            for(int i=size-1;i>=0;i--){
                var item=cells.get(i);
                if(b.sheet().equals(item.path("sheet").asText())&&b.cell().equals(item.path("cell").asText()))cells.remove(i);
            }
            if(cells.size()!=size-1)return null;
            session.deferredCells.add(b.sheet()+"!"+b.cell());
            pending.add((session.required(b.sheet(),b.cell())?"用户指定位置 ":"位置 ")+position(b.sheet(),b.cell())
                    +" 暂未填入新值，保留原样。"+reason(issue)+"。");
            return patch;
        }
        int failed=issue.path("failedStep").asInt()-1;
        if(failed<0||failed>=plan.steps().size())return null;
        String name=plan.steps().get(failed).name();
        if(session.ws.basePlan().steps().stream().anyMatch(s->s.name().equals(name)))return null;
        // Only an independent branch may disappear. Never redirect a consumer past a failed calculation.
        var steps=patch.withArray("steps");
        int size=steps.size();
        for(int i=size-1;i>=0;i--)if(name.equals(steps.get(i).path("name").asText()))steps.remove(i);
        if(steps.size()!=size-1)return null;
        for(var section:List.of("steps","bindings","outputs"))for(var item:patch.path(section))
            if(name.equals(item.path("input").asText())||name.equals(item.path("right").asText()))return null;
        if(name.equals(patch.at("/split/input").asText()))return null;
        pending.add(problem()+"。");
        return patch;
    }

    List<String> recover(ObjectMapper json,JsonNode state,Trial trial,String failedWork)
            throws IOException,InterruptedException,ExecutionException{
        if(session.blocked||session.bestVerified!=null||session.lastSplitIssue!=null)return null;
        String failure=failedWork==null?problem():failedWork;
        try{
            for(int i=0;i<4;i++){
                var patch=reduce();
                if(patch==null||List.of("steps","bindings","outputs","split").stream().allMatch(k->patch.path(k).isEmpty()))break;
                if(trial.run(patch).path("ok").asBoolean()&&session.complete)return pending;
                if(session.blocked||session.lastSplitIssue!=null)return null;
            }
        }finally{session.deferredCells.clear();}
        // Replay only existing destinations already present in the browser's plan.
        // No fabricated output, private filename, source edit or implicit removal of the template.
        var base=session.ws.basePlan();
        String section=session.ws.layout()==null?"outputs":"bindings";
        JsonNode items=json.valueToTree(section.equals("outputs")?base.outputs():base.bindings());
        if(!items.isArray()||items.isEmpty()||!items.equals(state.path("plan").path(section)))return null;
        var original=json.createObjectNode();
        original.set(section,items);
        if(!trial.run(original).path("ok").asBoolean()||!session.complete||!base.equals(session.bestVerified.plan()))return null;
        return List.of("本次修改均未应用，已按原方案重新试算。"+failure+"。");
    }
}
