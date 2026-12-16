package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sheetflow.excel.FlowEngine.Plan;
import java.util.*;

/** One optional change to the exact failed proposal. Never remove source rows,
 * modify upstream calculations, or infer a replacement grouping column. */
record BlankSplitRecovery(ObjectNode patch,String description) {
    static BlankSplitRecovery suggest(Plan base,ObjectNode failed,JsonNode issue){
        if(failed==null||issue==null||(base.steps()!=null&&!base.steps().isEmpty())
                ||(base.bindings()!=null&&!base.bindings().isEmpty())||base.split()!=null
                ||failed.hasNonNull("remove")||failed.hasNonNull("stepOrder"))return null;
        int index=issue.path("source").asInt()-1, blanks=issue.path("blankRows").asInt();
        if(index<0||index>=base.sources().size()||blanks<=0||blanks>=issue.path("rowCount").asInt())return null;
        String source=base.sources().get(index).name(),field=issue.path("field").asText();
        var patch=failed.deepCopy();
        if(!(patch.get("split") instanceof ObjectNode split)||field.isBlank())return null;
        boolean primary=source.equals(split.path("input").asText());
        String by=split.path("field").asText();
        if(primary!=issue.path("primary").asBoolean()||!field.equals(primary?by:split.path("keys").path(source).asText(by)))return null;
        if(patch.hasNonNull("steps")&&!patch.get("steps").isArray()||split.hasNonNull("keys")&&!split.get("keys").isObject())return null;
        var steps=patch.withArray("steps");
        String target,action;
        if(issue.path("filterUsable").asBoolean()){
            int step=issue.path("filterStep").asInt();
            var filter=steps.path(step-1);
            if(!"filter".equals(filter.path("op").asText())||!"notEmpty".equals(filter.path("fn").asText())
                    ||!source.equals(filter.path("input").asText())||!field.equals(filter.path("field").asText()))return null;
            target=filter.path("name").asText();
            action="改用第 "+step+" 步已筛选的结果";
        }else if(issue.path("canFilter").asBoolean()&&steps.size()<40){
            var names=new HashSet<String>();
            base.sources().forEach(s->names.add(s.name()));
            steps.forEach(s->names.add(s.path("name").asText()));
            target="分组列非空";
            for(int n=2;names.contains(target);n++)target="分组列非空 "+n;
            steps.addObject().put("name",target).put("op","filter").put("input",source)
                    .put("field",field).put("fn","notEmpty").put("arg","").put("constant",true);
            action="新增非空筛选";
        }else return null;
        if(target.isBlank()||target.equals(source))return null;
        var keys=split.withObject("/keys");
        if(keys.has(target)&&!field.equals(keys.path(target).asText()))return null;
        if(target.equals(split.path("input").asText())&&!field.equals(by))return null;
        // A shared result must keep its own existing grouping, including an implicit default.
        boolean redirected=false;
        for(String section:List.of("bindings","outputs"))for(var item:patch.path(section)){
            if("serial".equals(item.path("mode").asText()))continue;
            var input=item.path("input").asText();
            if(target.equals(input)&&!field.equals(keys.path(target).asText(by)))return null;
            if(source.equals(input)){
                ((ObjectNode)item).put("input",target);
                redirected=true;
            }
        }
        keys.remove(source);
        if(primary)split.put("input",target);
        else if(!redirected)return null;
        else if(!target.equals(split.path("input").asText()))keys.put(target,field);
        return new BlankSplitRecovery(patch,issue.path("table").asText()+"「"+field+"」"+action+
                "，分文件"+(redirected?"和直接取数":"")+"时跳过 "+blanks+" 行分组列为空的记录。");
    }
}
