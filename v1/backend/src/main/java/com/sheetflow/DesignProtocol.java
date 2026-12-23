package com.sheetflow;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.excel.FlowEngine;

import java.io.IOException;
import java.util.*;

/**
 * Model-facing JSON contract for new workbook designs. All model and engine
 * boundaries use this same small subset of JSON Schema. There are no domain
 * rules or example answers here.
 */
final class DesignProtocol {
    private DesignProtocol(){}
    static final int VERSION=1;
    private static final JsonNodeFactory N=JsonNodeFactory.instance;
    static class Invalid extends Exception {
        final String path,reason;
        final Set<String> affected;
        Invalid(String path,String reason){this(path,reason,Set.of());}
        Invalid(String path,String reason,Collection<String> affected){
            super(path+" · "+reason);this.path=path;this.reason=reason;
            this.affected=Collections.unmodifiableSet(new LinkedHashSet<>(affected));
        }
        String display(){
            var index=java.util.regex.Pattern.compile("^\\$\\.(steps|fills|outputs)\\[(\\d+)]").matcher(path);
            if(index.find()){
                String label=switch(index.group(1)){case "steps"->"步";case "fills"->"处标注";default->"张输出表";};
                return "第 "+(Integer.parseInt(index.group(2))+1)+" "+label+" · "+reason;
            }
            String label=path.startsWith("$.split")?"分文件":path.startsWith("$.fills")?"单元格标注":
                    path.startsWith("$.steps")?"加工步骤":path.startsWith("$.outputs")?"输出表":"";
            return label.isEmpty()?reason:label+" · "+reason;
        }
    }
    // Keep a model reply that cannot be interpreted separate from an Excel
    // calculation that actually ran and failed. Details are for repair only.
    static final class ReplyFormat extends Invalid {
        final String kind;
        ReplyFormat(String path,String kind,String reason){
            super(path,reason);
            this.kind=kind;
        }
    }
    private static ObjectNode type(String name){return N.objectNode().put("type",name);}
    private static ObjectNode text(int max){return type("string").put("minLength",1).put("maxLength",max);}
    private static ObjectNode column(){return text(80);}
    private static ObjectNode list(JsonNode item,int min,int max){
        return type("array").put("minItems",min).put("maxItems",max).set("items",item);
    }
    private static ObjectNode choice(String... values){return choice(List.of(values));}
    private static ObjectNode choice(Collection<String> values){
        var s=type("string");
        var a=s.putArray("enum");
        values.forEach(a::add);
        return s;
    }
    private static ObjectNode version(){
        var s=type("integer");s.putArray("enum").add(VERSION);return s;
    }
    private static ObjectNode object(Object... pairs){
        var s=type("object").put("additionalProperties",false);
        var props=s.putObject("properties");
        var required=s.putArray("required");
        for(int i=0;i<pairs.length;i+=2){
            var name=(String)pairs[i];
            if(name.endsWith("?"))name=name.substring(0,name.length()-1);
            else required.add(name);
            props.set(name,(JsonNode)pairs[i+1]);
        }
        return s;
    }
    // The provider chooses the concrete effect on rows. Persist stable v1 codes on the card.
    private static final Map<String,String> PROCESS=new LinkedHashMap<>();
    static{
        PROCESS.put("直接填表或分文件","direct");
        PROCESS.put("只筛选排序","subset");
        PROCESS.put("各表独立按条件分列或分类合计","independent");
        PROCESS.put("一般逐行计算或补列追加或选列加工","rows");
        PROCESS.put("去重或按组合并行或一对多联表或新增小计行","reshape");
    }
    // Only presentation metadata is disposable, and only in the intent pass.
    // Never remove unknown fields from executable steps, mappings or split rules.
    static void normalizeIntent(ObjectNode intent,boolean closed){
        String selected=PROCESS.get(intent.path("process").asText());
        if(selected!=null)intent.put("process",selected);
        intent.remove(List.of("message","summary","explanation","analysis","reasoning","confidence","notes",
                "mode","understood","generatedBy"));
        QuestionRecommendation.discard(intent);
        var questions=intent.path("questions");
        if(!questions.isArray())return;
        if(closed&&questions.isEmpty())intent.remove("questions");
        for(var item:questions)if(item instanceof ObjectNode question){
            // A provider cannot mark its questions as measured locally or
            // supply control IDs. A disabled recommendation stays disabled.
            question.remove(List.of("id","localEvidence","explanation","confidence"));
            QuestionRecommendation.normalize(question);
        }
    }
    static ObjectNode providerIntent(boolean answered,boolean allowProjection){
        var schema=intent(answered);
        if(!answered){
            var question=(ObjectNode)schema.at("/properties/questions/items");
            question.withArray("required").add("recommendedOption").add("reason");
        }
        ((ObjectNode)schema.get("properties")).set("process",allowProjection?choice(PROCESS.keySet()):
                choice("direct","subset","rows","reshape"));
        return schema;
    }
    static ObjectNode recommendations(Map<String,List<String>> choices){
        var schema=object("version",version());
        choices.forEach((id,options)->{
            ((ObjectNode)schema.get("properties")).set(id,object("reason",text(180),"choice",choice(options)));
            schema.withArray("required").add(id);
        });
        return schema;
    }
    static ObjectNode headerIntent(){
        var schema=intent(true);
        var fields=(ObjectNode)schema.get("properties");
        fields.set("process",choice("direct"));
        fields.set("scope",choice("single"));
        return schema;
    }
    static void reviewGrouping(ObjectNode schema,boolean required){
        var selection=object("choice",choice("keep","countMatch","sharedKey","repeat","custom","unclear"),
                "quote",type("string").put("maxLength",300));
        ((ObjectNode)schema.get("properties")).set("groupChange",selection);
        if(required)schema.withArray("required").add("groupChange");
    }
    static ObjectNode headerDelivery(JsonNode targets,Collection<String> columns){
        var fill=object("at",choice(fieldNames(targets)),"from",choice("S1"),"column",choice(columns),"mode",choice("first"));
        return object("version",version(),"outputs",list(object("sheet",text(31),"from",choice("S1")),0,0),
                "fills",list(fill,1,1));
    }
    static ObjectNode detailHandling(){
        return object("version",version(),"detail",choice("各表独立按条件分列或分类合计","保留一般加工","明确要求改变行数"));
    }
    static ObjectNode groupChoice(JsonNode options){
        var keys=new ArrayList<>(fieldNames(options));
        keys.add("保留原要求");
        return object("version",version(),"group",choice(keys));
    }
    static ObjectNode repairColumn(List<String> columns){
        return object("version",version(),"column",choice(columns));
    }
    static ObjectNode intent(boolean answered){
        var question=object("question",text(240),"options",list(text(100),0,6),"multi?",type("boolean"),
                "recommendedOption?",type("string").put("maxLength",100),"reason?",type("string").put("maxLength",180));
        var spec=object("version",version(),"goal",text(200),"scope",choice("single","split","unknown"),
                "rules",list(text(200),0,12),"process",choice(PROCESS.values()));
        if(!answered){
            ((ObjectNode)spec.path("properties")).set("questions",list(question,0,4));
            spec.withArray("required").add("questions");
        }
        return spec;
    }
    private static ObjectNode columns(){return list(object("column",column(),"as?",column()),0,64);}
    // The model fills named roles. Only the compiler needs to know the engine's
    // positional key order, which is shared with the field resolver below.
    static final List<String> RECONCILE_KEYS=List.of("customer","contract","account","documentType","documentId","documentDate","reversal");
    static final List<String> RECONCILE_MATCH=List.of("matchCustomer","matchContract","group");
    private static Object[] reconciliation(){
        var fields=new ArrayList<Object>(List.of("right",column()));
        for(var roles:List.of(RECONCILE_KEYS,RECONCILE_MATCH,List.of("amount","label","as")))
            for(String role:roles){fields.add(role);fields.add(column());}
        fields.add("policy");fields.add(choice("matched","fallback"));
        return fields.toArray();
    }
    // Operator vocabulary and parameter types are defined once for prompts,
    // constrained decoding and server checks. The compiler has an exhaustive switch.
    enum Op {
        filter, sort, dedup, ffill, pivot, unpivot, group, join, append, select, calc, classify, formula, subtotal, ledger, reconcile;
        Object[] params(){
            var by=list(column(),1,64);
            var comparison=choice(new TreeSet<>(FlowEngine.COMPARISONS));
            var literal=type("string").put("maxLength",1000);
            return switch(this){
                case filter -> new Object[]{"column",column(),"test",comparison,"value?",literal,"otherColumn?",column()};
                case classify -> new Object[]{"column",column(),"test",comparison,"value?",literal,"otherColumn?",column(),
                        "as",column(),"yes",literal,"no",literal};
                case sort -> new Object[]{"column",column(),"order",choice("asc","desc","numAsc","numDesc")};
                case ffill -> new Object[]{"by",by,"anchor?",column()};
                case pivot -> new Object[]{"by",list(column(),1,8),"pivotColumn",column(),"valueColumn?",column(),
                        "aggregate",choice(new TreeSet<>(FlowEngine.AGGREGATIONS)),"prefix?",column()};
                case unpivot -> new Object[]{"by",list(column(),0,16),"columns",by,"attributeName?",column(),
                        "valueName?",column(),"keepBlank?",type("boolean")};
                case dedup -> new Object[]{"by",by,"keep",choice("first","last")};
                case group -> new Object[]{"by",list(column(),0,64),"measures",list(object("column",column(),
                        "aggregate",choice(new TreeSet<>(FlowEngine.AGGREGATIONS)),"as?",column()),1,64)};
                case join -> new Object[]{"right",column(),"on",list(object("left",column(),"right",column()),1,64),
                        "relation",choice("oneToOne","manyToOne","oneToMany","manyToMany")};
                case append -> new Object[]{"right",column()};
                case select -> new Object[]{"columns",columns().put("minItems",1)};
                case calc -> new Object[]{"column",column(),"operator",choice(new TreeSet<>(FlowEngine.CALCULATIONS)),
                        "otherColumn?",column(),"value?",literal,"as",column()};
                case formula -> new Object[]{"expression",text(1000),"as",column()};
                case subtotal -> new Object[]{"by",list(column(),1,8),"amounts",list(column(),1,64),"label",column()};
                case ledger -> new Object[]{"by",by,"amount",column(),"label",column()};
                case reconcile -> reconciliation();
            };
        }
        ObjectNode schema(){
            var fields=new ArrayList<Object>(List.of("op",choice(name()),"name",column(),"from",column()));
            fields.addAll(Arrays.asList(params()));
            return object(fields.toArray());
        }
    }
    static List<String> operations(){return Arrays.stream(Op.values()).map(Enum::name).toList();}
    // The intent sets an upper bound on grain changes before any steps are generated.
    static List<String> operations(String process){
        return switch(process){
            case "direct" -> List.of();
            case "subset" -> List.of("filter","sort");
            case "independent" -> List.of("filter","sort","formula");
            case "rows" -> List.of("filter","sort","select","calc","classify","formula","join","append","ffill");
            case "reshape" -> operations();
            default -> throw new IllegalArgumentException("unknown_process");
        };
    }
    private static JsonNode stepsOf(Collection<String> allowed,String lockedName){
        var options=N.arrayNode();
        for(String name:new LinkedHashSet<>(allowed)){
            var item=Op.valueOf(name).schema();
            var properties=(ObjectNode)item.path("properties");
            if(name.equals("join")&&!allowed.contains("group"))
                properties.set("relation",choice("oneToOne","manyToOne"));
            if(lockedName!=null)properties.set("name",choice(lockedName));
            options.add(item);
        }
        if(options.isEmpty())throw new IllegalArgumentException("empty_operations");
        return options.size()==1?options.get(0):N.objectNode().set("anyOf",options);
    }
    static ObjectNode work(Collection<String> allowed){
        return object("version",version(),"steps",list(stepsOf(allowed,null),1,40));
    }
    // A compact statement for several conditional totals with the same grouping.
    // It is lowered to the existing row formulas and a single group operation.
    static ObjectNode conditionalSum(){
        var predicate=object("column",column(),"test",choice("in","notIn","empty","notEmpty"),"values",list(text(100),0,32));
        var rule=object("when",predicate,"sum",column(),"as",column());
        return object("op",choice("conditional_sum"),"name",column(),"from",column(),
                "group_by",list(column(),0,64),"rules",list(rule,1,39));
    }
    static ObjectNode program(Collection<String> allowed){
        var schema=work(allowed);
        if(allowed.contains("group")&&allowed.contains("formula"))
            ((ArrayNode)schema.at("/properties/steps/items/anyOf")).add(conditionalSum());
        return schema;
    }
    static ObjectNode conditions(JsonNode targets){
        var condition=object("when",column(),"test",choice("empty","notEmpty","in","notIn"),
                "values",list(text(100),0,32),"take",column(),"as",column());
        if(targets!=null){
            ((ObjectNode)condition.get("properties")).set("at",list(choice(fieldNames(targets)),1,targets.size()));
            condition.withArray("required").add("at");
        }
        return list(condition,0,40);
    }
    static ObjectNode reviewConditions(JsonNode targets,JsonNode headers){
        var columns=new LinkedHashSet<String>();
        headers.forEach(c->columns.add(c.asText()));
        var conditions=conditions(targets);
        var fields=(ObjectNode)conditions.at("/items/properties");
        fields.set("when",choice(columns));
        fields.set("take",choice(columns));
        return object("version",version(),"conditions",conditions);
    }
    static ObjectNode projection(Set<String> sources,boolean split,ObjectNode options,JsonNode targets){
        var fields=new ArrayList<Object>(List.of("from",choice(sources)));
        if(split)fields.addAll(options.isEmpty()?List.of("by",column(),"skipBlank",type("boolean")):
                List.of("by?",column(),"skipBlank?",type("boolean")));
        fields.addAll(List.of("conditions",conditions(targets)));
        var tables=list(object(fields.toArray()),1,sources.size());
        if(split&&!options.isEmpty()){
            var keys=new ArrayList<>(fieldNames(options));
            keys.add("custom");
            return object("version",version(),"group",choice(keys),"primary?",choice(sources),"tables",tables);
        }
        return split?object("version",version(),"primary",choice(sources),"tables",tables):
                object("version",version(),"tables",tables);
    }
    static ObjectNode repairStep(Collection<String> allowed,String lockedName){
        return object("version",version(),"step",stepsOf(allowed,lockedName));
    }
    static ObjectNode delivery(Collection<String> stages,boolean hasLayout,boolean split){
        var from=choice(stages);
        var output=object("sheet",text(31),"from",from,"columns?",columns());
        var fields=new ArrayList<Object>(List.of("version",version(),"outputs",list(output,hasLayout?0:1,8)));
        if(hasLayout){
            var fill=object("at",text(40),"from",from,"column",column(),"mode",choice("first","rows","sum","count"));
            fields.add("fills");fields.add(list(fill,1,500));
        }
        if(split){
            fields.add("split");fields.add(object("from",from,"by",column(),
                    "keys?",list(object("from",from,"by",column()),0,56),"pattern?",text(160)));
        }
        return object(fields.toArray());
    }
    static ObjectNode cellMap(Collection<String> sources,JsonNode targets){
        var cells=new ArrayList<Object>();
        targets.fields().forEachRemaining(e->{
            var modes=e.getValue().asText().startsWith("明细")?choice("rows","keep"):choice("first","sum","count","keep");
            cells.add(e.getKey());cells.add(object("mode",modes,"from?",choice(sources),"column?",column()));
        });
        return object("version",version(),"fills",object(cells.toArray()));
    }
    static ObjectNode part(ObjectNode schema,String key){
        return object("version",version(),key,schema.path("properties").get(key).deepCopy());
    }
    static ObjectNode repairOutputSource(Set<String> terminals){
        return object("version",version(),"from",choice(terminals));
    }
    static ObjectNode repairSplitKeys(Set<String> missing,JsonNode tables){
        var keys=object();
        for(String id:missing){
            var columns=new ArrayList<String>();
            tables.path(id).path("columns").forEach(column->columns.add(column.asText()));
            columns.add(""); // No supported mapping.
            ((ObjectNode)keys.get("properties")).set(id,choice(columns));
            keys.withArray("required").add(id);
        }
        return object("version",version(),"keys",keys);
    }
    static ObjectNode repairRowSources(Map<String,List<String>> candidates){
        var rows=new ArrayList<Object>();
        candidates.forEach((row,tables)->{
            var options=new ArrayList<>(tables);
            options.add("");
            rows.add(row);rows.add(choice(options));
        });
        return object("version",version(),"rows",object(rows.toArray()));
    }
    static ObjectNode repairFills(ObjectNode schema,Set<String> affected){
        var part=part(schema,"fills");
        var fills=(ObjectNode)part.at("/properties/fills");
        fills.put("minItems",0).put("maxItems",affected.size());
        ((ObjectNode)fills.at("/items/properties")).set("at",choice(affected));
        return part;
    }
    /** A compact signature is also sent to JSON-only endpoints. */
    static String signature(JsonNode schema){
        if(schema.has("anyOf")){
            var options=new StringJoiner("\n");
            for(var option:schema.path("anyOf"))options.add(signature(option));
            return options.toString();
        }
        if(schema.has("enum")){
            var choices=new StringJoiner("|");
            for(var item:schema.path("enum"))choices.add(item.asText());
            return choices.toString();
        }
        return switch(schema.path("type").asText()){
            case "object" -> {
                var props=new StringJoiner(",","{","}");
                schema.path("properties").fields().forEachRemaining(e->{
                    var name=e.getKey();
                    props.add(name+(contains(schema.path("required"),N.textNode(name))?"":"?")+":"+signature(e.getValue()));
                });
                yield props.toString();
            }
            case "array" -> "["+signature(schema.path("items"))+"]";
            default -> schema.path("type").asText();
        };
    }
    static ObjectNode parse(ObjectMapper json,String content)throws Invalid{
        if(content==null||content.length()>ModelLimits.MAX_REPLY_CHARS)throw new ReplyFormat("$","size","模型输出为空或过长");
        try(var parser=json.createParser(ModelClient.unfence(content))){
            parser.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            var value=json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(parser);
            if(value instanceof ObjectNode obj)return obj;
        }catch(IOException ignored){ /* parser messages can echo arbitrary text */ }
        throw new ReplyFormat("$","parse","只允许一个 JSON 对象，属性不能重复");
    }
    private static boolean contains(JsonNode list,JsonNode value){
        for(var v:list)if(v.equals(value))return true;
        return false;
    }
    static void check(JsonNode value,JsonNode schema,String path)throws Invalid{
        if(schema.has("anyOf")){
            for(var branch:schema.path("anyOf")){
                if(contains(branch.at("/properties/op/enum"),value.path("op"))){
                    check(value,branch,path);
                    return;
                }
            }
            throw new Invalid(path+".op","操作不在本轮允许的操作列表中");
        }
        String type=schema.path("type").asText();
        switch(type){
            case "object" -> {
                if(!value.isObject())throw new ReplyFormat(path,"type","需要一个对象");
                var props=schema.path("properties");
                for(var key:schema.path("required"))if(!value.has(key.asText()))throw new ReplyFormat(path+"."+key.asText(),"missing","缺少必填属性");
                var it=value.fieldNames();
                while(it.hasNext()){
                    var name=it.next();
                    if(!props.has(name))throw new ReplyFormat(path,"extra","只保留本轮要求的内容");
                    check(value.get(name),props.get(name),path+"."+name);
                }
            }
            case "array" -> {
                int min=schema.path("minItems").asInt(),max=schema.path("maxItems").asInt();
                if(!value.isArray()||value.size()<min||value.size()>max)throw new ReplyFormat(path,"array","需要 "+min+" 至 "+max+" 项的数组");
                for(int i=0;i<value.size();i++)check(value.get(i),schema.get("items"),path+"["+i+"]");
            }
            case "string" -> {
                if(!value.isTextual()||value.asText().strip().length()<schema.path("minLength").asInt()
                        ||value.asText().length()>schema.path("maxLength").asInt(Integer.MAX_VALUE))
                    throw new ReplyFormat(path,"text","文本为空、过长或类型不正确");
            }
            case "boolean" -> {if(!value.isBoolean())throw new ReplyFormat(path,"type","需要布尔值");}
            case "integer" -> {if(!value.isIntegralNumber())throw new ReplyFormat(path,"type","需要整数");}
            default -> throw new IllegalStateException("Unsupported schema type");
        }
        if(schema.has("enum")&&!contains(schema.get("enum"),value))throw new ReplyFormat(path,"choice","不在可选值范围内");
    }
    private static Set<String> fieldNames(JsonNode object){
        var names=new LinkedHashSet<String>();
        object.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
