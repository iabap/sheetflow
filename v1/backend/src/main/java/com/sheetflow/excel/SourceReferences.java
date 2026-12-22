package com.sheetflow.excel;

import com.sheetflow.excel.FlowEngine.*;
import java.util.*;

/** Positional source references in assistant patches. Resolve before validation
 * and lock checks, never by making extra tables available to the engine. */
public final class SourceReferences {
    private static final String PREFIX="@sf_source_";
    public static String alias(int index){return PREFIX+index;}
    private final Map<String,String> names=new LinkedHashMap<>();

    static SourceReferences forPlan(List<Source> sources,List<Step> steps,List<Output> outputs,
                                    List<FlowLayout.Binding> bindings,FlowBatch.Split split){
        if(sources==null||sources.isEmpty())return null;
        boolean used=steps!=null&&steps.stream().anyMatch(s->s!=null&&(alias(s.input())||alias(s.right())))
                ||outputs!=null&&outputs.stream().anyMatch(o->o!=null&&alias(o.input()))
                ||bindings!=null&&bindings.stream().anyMatch(b->b!=null&&alias(b.input()))
                ||split!=null&&(alias(split.input())||split.keys()!=null&&split.keys().keySet().stream().anyMatch(SourceReferences::alias));
        if(!used)return null;
        var refs=new SourceReferences();
        for(int i=0;i<sources.size();i++){
            var source=sources.get(i);
            if(source!=null)refs.names.put(alias(i+1),source.name());
        }
        // A real table of the same name always wins.
        for(var s:sources)if(s!=null)refs.names.remove(s.name());
        if(steps!=null)for(var s:steps)if(s!=null)refs.names.remove(s.name());
        return refs;
    }
    private static boolean alias(String name){return name!=null&&name.startsWith(PREFIX);}
    private String input(String id){return names.getOrDefault(id,id);}
    private String field(String text){
        if(text==null||!text.contains(PREFIX))return text;
        for(var entry:names.entrySet())text=text.replace(entry.getKey()+".",entry.getValue()+".");
        return text;
    }
    private List<String> fields(List<String> list){return list==null?null:list.stream().map(this::field).toList();}
    private List<Column> columns(List<Column> list){
        return list==null?null:list.stream().map(c->c==null?null:new Column(field(c.field()),field(c.as()),c.fn())).toList();
    }
    Step step(Step s){
        if(s==null)return null;
        return new Step(s.name(),s.op(),input(s.input()),input(s.right()),fields(s.keys()),fields(s.match()),columns(s.metrics()),
                field(s.field()),s.fn(),s.constant()?s.arg():field(s.arg()),s.constant(),field(s.as()),s.yes(),s.no());
    }
    Output output(Output o){return o==null?null:new Output(o.sheet(),input(o.input()),columns(o.columns()));}
    FlowLayout.Binding binding(FlowLayout.Binding b){
        return b==null?null:new FlowLayout.Binding(b.sheet(),b.cell(),input(b.input()),field(b.field()),b.mode(),b.endRow(),b.subtotalRow(),b.replaceFormula());
    }
    FlowBatch.Split split(FlowBatch.Split s){
        if(s==null)return null;
        var keys=new LinkedHashMap<String,String>();
        if(s.keys()!=null)s.keys().forEach((k,v)->{
            if(keys.containsKey(input(k)))throw new IllegalArgumentException("重复分组映射");
            keys.put(input(k),field(v));
        });
        return new FlowBatch.Split(input(s.input()),field(s.field()),field(s.pattern()),s.keys()==null?null:keys,s.serialRule());
    }
}
