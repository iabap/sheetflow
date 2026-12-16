package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.sheetflow.excel.FlowEngine.Plan;
import java.util.*;

/** Check the effective plan, including upstream changes and explicit deletes.
 * These user-controlled constraints apply to assistant suggestions only. */
final class RuleProtection {
    private RuleProtection(){}
    private static final String LOCKED="LOCKED_RULE: 此修改会影响已锁定的配置或取数范围。如需修改，请先在业务规则中解锁";
    private static final String OUTSIDE="EDIT_SCOPE: 建议还修改了其他配置。请仅修改指定的这一项，或取消单项限制";
    private record Key(String type,String name,String cell) {
        Key(JsonNode rule){this(rule.path("type").asText(),rule.path("name").asText(""),rule.path("cell").asText(""));}
        Key(String type,String name){this(type,name,"");}
    }
    private record Scope(String primary,String field,String mapped,String serialRule){}
    private record Item(Object value,Set<String> parents,Scope scope){
        Item(Object value){this(value,Set.of(),null);}
    }

    // A locked fill depends on the rows reaching that specific table in each file.
    // A mapping on another branch, or a filename edit, need not block the fill.
    private static Item destination(Plan plan,Object value,String input,boolean serial){
        var parents=new HashSet<String>();
        if(!serial&&input!=null)parents.add(input);
        var split=plan.split();
        String rule=serial?plan.activeRule():null;
        if(split==null)return new Item(value,parents,new Scope(null,null,null,rule));
        parents.add(split.input());
        String mapped=serial||Objects.equals(input,split.input())||split.keys()==null
                ?split.field():split.keys().getOrDefault(input,split.field());
        return new Item(value,parents,new Scope(split.input(),split.field(),mapped,rule));
    }
    private static Map<Key,Item> items(Plan plan){
        var items=new LinkedHashMap<Key,Item>();
        for(int i=0;i<plan.sources().size();i++){
            var source=plan.sources().get(i);
            items.put(new Key("source",source.name()),new Item(List.of(i,source)));
        }
        for(var s:plan.steps()){
            var parents=new HashSet<String>();
            parents.add(s.input());
            if("join".equals(s.op())||"append".equals(s.op())||"reconcile".equals(s.op()))parents.add(s.right());
            items.put(new Key("step",s.name()),new Item(s,parents,null));
        }
        for(var o:plan.outputs())items.put(new Key("output",o.sheet()),destination(plan,o,o.input(),false));
        if(plan.bindings()!=null)for(var b:plan.bindings())
            items.put(new Key("binding",b.sheet(),b.cell()),destination(plan,b,b.input(),"serial".equals(b.mode())));
        if(plan.split()!=null){
            var s=plan.split();
            var keys=s.keys()==null?Map.<String,String>of():s.keys();
            var parents=new HashSet<>(keys.keySet());parents.add(s.input());
            items.put(new Key("split",""),new Item(Arrays.asList(s.input(),s.field(),keys,plan.activeRule()),parents,null));
            String pattern=s.pattern()==null||s.pattern().isBlank()?"{序号}_{分组}":s.pattern().strip();
            items.put(new Key("pattern",""),new Item(pattern));
        }
        return items;
    }
    private static boolean changed(Key key,Map<Key,Item> before,Map<Key,Item> after,Set<Key> seen){
        if(!seen.add(key))return false;
        var item=before.get(key);
        if(!Objects.equals(item,after.get(key)))return true;
        if(item!=null)for(String input:item.parents())
            if(changed(new Key("step",input),before,after,seen)||changed(new Key("source",input),before,after,seen))return true;
        return false;
    }
    private static List<Key> retained(Map<Key,Item> items,Map<Key,Item> other,String type){
        return items.keySet().stream().filter(k->type.equals(k.type())&&other.containsKey(k)).toList();
    }
    static String problem(Plan original,Plan proposed,JsonNode locks,JsonNode only){
        boolean scoped=only!=null&&only.isObject();
        if((locks==null||locks.isEmpty())&&!scoped)return null;
        var before=items(original);
        var after=items(proposed);
        // Do not let a second occurrence mask a changed item at the same key.
        int expected=proposed.sources().size()+proposed.steps().size()+proposed.outputs().size()
                +(proposed.bindings()==null?0:proposed.bindings().size())+(proposed.split()==null?0:2);
        if(after.size()!=expected)return scoped?OUTSIDE:LOCKED;
        // Compare surviving positions so an unrelated insertion/deletion is not
        // mistaken for an explicit reorder of a locked step or workbook sheet.
        var moved=new HashSet<Key>();
        for(String type:List.of("step","output")){
            var kept=retained(before,after,type);
            var order=retained(after,before,type);
            for(int i=0;i<kept.size();i++)if(!kept.get(i).equals(order.get(i)))moved.add(kept.get(i));
        }
        if(locks!=null)for(var lock:locks){
            var key=new Key(lock);
            if(moved.contains(key)||changed(key,before,after,new HashSet<>()))return LOCKED;
        }
        if(scoped){
            var target=new Key(only);
            if(!moved.isEmpty()||!Objects.equals(original.sources(),proposed.sources())
                    ||!Objects.equals(original.instructions(),proposed.instructions())
                    ||!Objects.equals(original.serialRule(),proposed.serialRule()))return OUTSIDE;
            // Only direct edits are restricted here. Updating the allowed step may
            // legitimately change its consumers' data, unless they were locked.
            var keys=new HashSet<>(before.keySet());keys.addAll(after.keySet());
            for(var k:keys)if(!k.equals(target)&&(!before.containsKey(k)||!after.containsKey(k)
                    ||!Objects.equals(before.get(k).value(),after.get(k).value())))return OUTSIDE;
        }
        return null;
    }
}
