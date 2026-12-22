package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.excel.FlowEngine.*;
import java.util.*;
import java.util.regex.Pattern;

/** Resolve only unambiguous references against real trial schemas. Never infer
 * joins, aggregations or filters from a resemblance between business labels. */
final class ProposalReferences {
    private ProposalReferences(){}
    // Some clients echo names where a patch would normally define new sources.
    // Drop a name-only echo only if every source is already in this workspace.
    // Actual header or sheet changes still go through the normal rejection path.
    static void removeEchoes(ObjectNode patch,Plan plan){
        if(!(patch.get("sources") instanceof ArrayNode entries)||entries.isEmpty())return;
        var names=new HashSet<String>();
        plan.sources().forEach(s->names.add(s.name()));
        for(var entry:entries){
            if(entry.isObject()&&entry.size()==1&&entry.has("name"))entry=entry.get("name");
            if(!entry.isTextual()||!names.contains(entry.asText()))return;
        }
        patch.putArray("sources");
    }
    private static String spelling(String s){return TemplateDesign.key(s).replace('帐','账');}
    static String resolve(Collection<String> fields,String supplied){
        if(fields==null||supplied.isBlank()||fields.contains(supplied))return supplied;
        String match=null,expected=spelling(supplied);
        for(String field:fields)if(spelling(field).equals(expected)){
            if(match!=null)return supplied;
            match=field;
        }
        return match==null?supplied:match;
    }
    private static void column(JsonNode node,String key,List<String> fields){
        if(node instanceof ObjectNode obj&&node.path(key).isTextual())
            obj.put(key,resolve(fields,node.path(key).asText()));
        if(node.path(key) instanceof ArrayNode list)for(int i=0;i<list.size();i++)
            if(list.get(i).isTextual())list.set(i,TextNode.valueOf(resolve(fields,list.get(i).asText())));
    }
    // A comparison against an explicitly quoted literal or code can be
    // unambiguous even if the model set constant=false. Unknown words are
    // never reinterpreted as constants, and an existing column always wins.
    private static boolean literal(String arg,String request){
        if(arg.isBlank()||arg.length()>240||request.isBlank())return false;
        if(request.contains("“"+arg+"”")||request.contains("「"+arg+"」")||request.contains("\""+arg+"\""))return true;
        return arg.matches("[A-Z0-9_.+-]+(?:[,，][A-Z0-9_.+-]+)*")&&
                Pattern.compile("(?:等于|不等于|排除|大于|小于|高于|低于|属于|为|[<>=])\\s*"+Pattern.quote(arg)+"(?![a-zA-Z0-9_.+-])").matcher(request).find();
    }
    static ObjectNode align(ObjectNode original,Plan plan,Preview preview,String request){
        var patch=original.deepCopy();
        var fields=new HashMap<String,List<String>>();
        preview.stages().forEach(s->fields.put(s.name(),s.fields()));
        var stages=new LinkedHashSet<String>();
        plan.sources().forEach(s->stages.add(s.name()));
        plan.steps().forEach(s->stages.add(s.name()));
        for(String section:List.of("steps","outputs","bindings"))for(var item:patch.path(section)){
            if(!(item instanceof ObjectNode obj)||!obj.path("input").isTextual())continue;
            String input=resolve(stages,obj.get("input").asText());
            if("bindings".equals(section)&&!stages.contains(input)){
                // A named output only projects columns. It cannot change row order.
                for(var out:plan.outputs())if(input.equals(out.sheet())&&fields.containsKey(out.input())){
                    if(out.columns()!=null)for(var col:out.columns())
                        if(obj.path("field").asText().equals(col.as()))obj.put("field",col.field());
                    input=out.input();
                    break;
                }
            }
            obj.put("input",input);
            var columns=fields.get(input);
            if(columns==null)continue;
            if(!"unpivot".equals(obj.path("op").asText()))column(obj,"field",columns);
            column(obj,"keys",columns);
            for(var col:obj.path("metrics"))column(col,"field",columns);
            for(var col:obj.path("columns"))column(col,"field",columns);
            if(obj.path("right").isTextual())obj.put("right",resolve(stages,obj.path("right").asText()));
            String op=obj.path("op").asText();
            column(obj,"match",Set.of("join","reconcile").contains(op)?fields.get(obj.path("right").asText()):columns);
            if(Set.of("ledger","reconcile","pivot").contains(op)||Set.of("filter","if","calc").contains(op)&&!obj.path("constant").asBoolean(!"calc".equals(op))){
                column(obj,"arg",columns);
                String arg=obj.path("arg").asText("");
                if(Set.of("filter","if").contains(op)&&columns.stream().noneMatch(c->spelling(c).equals(spelling(arg)))&&literal(arg,request))
                    obj.put("constant",true);
            }
        }
        return patch;
    }
}
