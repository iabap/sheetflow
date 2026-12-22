package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.DesignProtocol.Invalid;
import com.sheetflow.excel.FlowEngine.*;
import java.util.*;
import java.util.regex.*;

/** Only column references may be aligned. Never change literals, new column names or data sources. */
final class DesignFields {
    private DesignFields(){}
    private static final Pattern TERMS=Pattern.compile("\"(?:[^\"\\r\\n]|\"\")*\"|\\[([^\\[\\]]+)]");
    // Pivot headers come from data cells. Keep them out of automatic schema
    // disclosures, including later stages that retain or qualify those headers.
    static final class PivotHeaders {
        private final Map<String,Set<String>> hidden=new HashMap<>();
        void observe(Step step,List<String> fields){
            var names=new HashSet<>(hidden.getOrDefault(step.input(),Set.of()));
            if(step.right()!=null)for(String field:hidden.getOrDefault(step.right(),Set.of())){
                names.add(field);names.add(step.right()+"."+field);
            }
            names.retainAll(fields);
            if("pivot".equals(step.op()))names.addAll(fields.subList(step.keys().size(),fields.size()));
            if(!names.isEmpty())hidden.put(step.name(),names);
        }
        List<String> visible(Sample sample){
            var names=hidden.get(sample.name());
            return names==null?sample.fields():sample.fields().stream().filter(f->!names.contains(f)).toList();
        }
        Input protect(Input input){
            var names=hidden.get(input.name());
            if(names==null)return input;
            var local=new LinkedHashMap<String,String>();
            for(String visible:input.columns()){
                String field=input.localColumn(visible);
                if(names.contains(field)){
                    visible="透视结果列"+(local.size()+1);
                    while(input.columns().contains(visible))visible="_"+visible;
                }
                local.put(visible,field);
            }
            return new Input(input.id(),input.name(),List.copyOf(local.keySet()),local);
        }
    }
    static final class Missing extends Invalid {
        final String input,field;
        final List<String> columns;
        Missing(String path,String input,String field,List<String> columns){
            super(path,"取值表「"+input+"」没有列「"+field+"」。可用列为 "+
                    String.join("、",columns.stream().limit(12).toList())+(columns.size()>12?" 等 "+columns.size()+" 列":""));
            this.input=input;this.field=field;this.columns=columns;
        }
        // A spelling repair is not permission to move to another table,
        // change a filter, replace the formula or change aggregation.
        boolean onlyReference(JsonNode before,JsonNode after){
            String pointer=path.substring(path.indexOf(']')+1).replace('.','/').replace('[','/').replace("]","");
            var replacement=after.at(pointer);
            if(!replacement.isTextual())return false;
            var expected=before.deepCopy();
            int last=pointer.lastIndexOf('/');
            var parent=expected.at(pointer.substring(0,last));
            String key=pointer.substring(last+1);
            if("expression".equals(key)){
                var formula=before.path(key).asText();
                var terms=TERMS.matcher(formula);
                var rewritten=new StringBuilder();
                var proposed=TERMS.matcher(replacement.asText());
                while(terms.find()){
                    if(!proposed.find())return false;
                    if(terms.group(1)!=null&&terms.group(1).strip().equals(field)){
                        if(proposed.group(1)==null||!columns.contains(proposed.group(1)))return false;
                        terms.appendReplacement(rewritten,Matcher.quoteReplacement(proposed.group()));
                    }
                }
                if(!terms.appendTail(rewritten).toString().equals(replacement.asText()))return false;
            }
            if(parent instanceof ObjectNode obj)obj.set(key,replacement);
            else if(parent instanceof ArrayNode array)array.set(Integer.parseInt(key),replacement);
            else return false;
            return expected.equals(after);
        }
    }
    record Input(String id,String name,List<String> columns,Map<String,String> localNames){
        Input(String id,String name,List<String> columns){this(id,name,columns,Map.of());}
        Input visible(){return new Input(id,name,columns);}
        String resolve(String raw,String path)throws Invalid{
            return localColumn(visibleColumn(raw,path));
        }
        String localColumn(String visible){return localNames.getOrDefault(visible,visible);}
        String visibleColumn(String raw,String path)throws Invalid{
            String field=raw.strip();
            if(columns.contains(field))return field;
            // A user can explicitly request a known pivot value without us listing it.
            for(var entry:localNames.entrySet())if(entry.getValue().equals(field))return entry.getKey();
            var aligned=ProposalReferences.resolve(columns,field);
            if(columns.contains(aligned))return aligned;
            // A qualified reference can be shortened only when its qualifier
            // identifies this input. Never remove a different table's prefix.
            for(String prefix:List.of(id+".",name+".",id+"!",name+"!")){
                if(!field.startsWith(prefix))continue;
                String candidate=ProposalReferences.resolve(columns,field.substring(prefix.length()));
                if(columns.contains(candidate))return candidate;
            }
            throw new Missing(path,id,field,columns);
        }
        void column(ObjectNode at,String key,String path)throws Invalid{
            if(at.has(key))at.put(key,resolve(at.get(key).asText(),path+"."+key));
        }
        void array(ObjectNode at,String key,String path)throws Invalid{
            if(!(at.get(key) instanceof ArrayNode fields))return;
            for(int i=0;i<fields.size();i++)
                fields.set(i,TextNode.valueOf(resolve(fields.get(i).asText(),path+"."+key+"["+i+"]")));
        }
        String expression(String expression,String path)throws Invalid{
            var result=new StringBuilder();
            var terms=TERMS.matcher(expression);
            while(terms.find())if(terms.group(1)!=null){
                var actual=resolve(terms.group(1),path+".expression");
                terms.appendReplacement(result,Matcher.quoteReplacement("["+actual+"]"));
            }
            return terms.appendTail(result).toString();
        }
    }
    static void prepare(ObjectNode instruction,String path,Input left,Input right)throws Invalid{
        for(String key:List.of("column","otherColumn","amount","label","anchor","pivotColumn","valueColumn"))left.column(instruction,key,path);
        if("reconcile".equals(instruction.path("op").asText())){
            for(String role:DesignProtocol.RECONCILE_KEYS)left.column(instruction,role,path);
            for(String role:DesignProtocol.RECONCILE_MATCH)right.column(instruction,role,path);
        }
        for(String key:List.of("by","amounts"))left.array(instruction,key,path);
        if("unpivot".equals(instruction.path("op").asText())){
            left.array(instruction,"columns",path);
            return;
        }
        for(String key:List.of("columns","measures")){
            JsonNode list=instruction.path(key);
            for(int i=0;i<list.size();i++)left.column((ObjectNode)list.get(i),"column",path+"."+key+"["+i+"]");
        }
        if(instruction.has("expression"))
            instruction.put("expression",left.expression(instruction.get("expression").asText(),path));
        for(int i=0;i<instruction.path("on").size();i++){
            var pair=(ObjectNode)instruction.path("on").get(i);
            left.column(pair,"left",path+".on["+i+"]");
            right.column(pair,"right",path+".on["+i+"]");
        }
    }
}
