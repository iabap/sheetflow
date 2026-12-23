package com.sheetflow;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.util.*;
import java.util.regex.*;

/** A turn-local dictionary. Only encountered literals get aliases, and only
 * those aliases can be decoded. It is never part of the prompt or saved plan. */
final class ModelMask {
    private final Pattern literals;
    private final Map<String,String> spellings=new HashMap<>();
    private final Map<String,String> aliases=new HashMap<>();
    private final Map<String,String> originals=new HashMap<>();
    private static final Pattern TOKEN=Pattern.compile("SF_[0-9a-f]{16}_");

    ModelMask(List<String> terms){
        // Both forms occur: plain user text and JSON embedded in a longer prompt.
        for(String term:terms){
            spellings.put(term,term);
            spellings.putIfAbsent(escaped(term),term);
            aliases.put(term,"SF_"+UUID.randomUUID().toString().replace("-","").substring(0,16)+"_");
        }
        var words=new ArrayList<>(spellings.keySet());
        words.sort(Comparator.comparingInt(String::length).reversed());
        literals=Pattern.compile(words.isEmpty()?"(?!)":String.join("|",words.stream().map(Pattern::quote).toList()));
    }
    private static String escaped(String s){return new String(JsonStringEncoder.getInstance().quoteAsString(s));}
    Set<String> policy(){return Set.copyOf(aliases.keySet());}
    String hide(String text){
        return literals.matcher(text).replaceAll(hit->{
            String original=spellings.get(hit.group());
            String token=aliases.get(original);
            originals.putIfAbsent(token,original);
            return token;
        });
    }
    // Dynamic names also occur as JSON keys (field catalogs, split keys,
    // enum values and option names). Transform a copy, never the caller's plan.
    private JsonNode hideTree(JsonNode input)throws IOException{
        if(input.isTextual())return TextNode.valueOf(hide(input.textValue()));
        // A numeric identifier may be serialized without quotes. A matching
        // value becomes a string token, never an invented number.
        if(input.isNumber()){
            String original=input.asText(),masked=hide(original);
            return original.equals(masked)?input:TextNode.valueOf(masked);
        }
        if(input.isArray()){
            var array=JsonNodeFactory.instance.arrayNode();
            for(var element:input)array.add(hideTree(element));
            return array;
        }
        if(!input.isObject())return input;
        var object=JsonNodeFactory.instance.objectNode();
        var it=input.fields();
        while(it.hasNext()){
            var entry=it.next();
            String name=hide(entry.getKey());
            if(object.has(name))throw new IOException("masking_conflict");
            object.set(name,hideTree(entry.getValue()));
        }
        return object;
    }
    private String hideContent(ObjectMapper json,String text)throws IOException{
        var stripped=text.stripLeading();
        if(stripped.startsWith("{")||stripped.startsWith("[")){
            JsonNode node;
            try{node=json.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(text);}
            catch(com.fasterxml.jackson.core.JsonProcessingException notJson){return hide(text);}
            if(node!=null)return hideTree(node).toString();
        }
        return hide(text);
    }
    void protect(ObjectMapper json,Map<String,Object> payload)throws IOException{
        ArrayNode messages=json.valueToTree(payload.get("messages"));
        for(var message:messages){
            if(message.path("content").isTextual())
                ((ObjectNode)message).put("content",hideContent(json,message.get("content").textValue()));
            for(var call:message.path("tool_calls")){
                if(!(call.path("function") instanceof ObjectNode fn)||!fn.has("arguments"))continue;
                var args=fn.get("arguments");
                if(args.isTextual())fn.put("arguments",hideContent(json,args.asText()));
                else fn.set("arguments",hideTree(args));
            }
        }
        payload.put("messages",messages);
        // Ollama also receives a per-request JSON schema. Only the property
        // names and enums can be derived from a user's workbook.
        if(payload.get("format") instanceof JsonNode schema)payload.put("format",hideSchema(schema));
        if(payload.containsKey("tools")){
            ArrayNode tools=json.valueToTree(payload.get("tools"));
            for(var tool:tools)if(tool.get("function") instanceof ObjectNode fn){
                if(fn.has("description"))fn.put("description",hide(fn.path("description").asText()));
                if(fn.has("parameters"))fn.set("parameters",hideSchema(fn.get("parameters")));
            }
            payload.put("tools",tools);
        }
    }
    private JsonNode hideSchema(JsonNode value)throws IOException{
        if(value.isArray()){
            var array=JsonNodeFactory.instance.arrayNode();
            for(var v:value)array.add(hideSchema(v));
            return array;
        }
        if(!value.isObject())return value;
        ObjectNode result=value.deepCopy();
        if(value.get("properties") instanceof ObjectNode fields){
            var mapped=result.putObject("properties");
            var it=fields.fields();
            while(it.hasNext()){
                var e=it.next();
                String name=hide(e.getKey());
                if(mapped.has(name))throw new IOException("masking_conflict");
                mapped.set(name,hideSchema(e.getValue()));
            }
        }
        for(String key:List.of("enum","required","description","const"))if(value.has(key))result.set(key,hideTree(value.get(key)));
        for(String key:List.of("items","anyOf","oneOf","allOf","additionalProperties"))if(value.has(key))result.set(key,hideSchema(value.get(key)));
        return result;
    }
    // Replies and tool arguments are JSON text. Never splice unescaped user
    // strings into this language or change the structure of an executable patch.
    String restore(String content){
        return TOKEN.matcher(content).replaceAll(hit->{
            String value=originals.get(hit.group());
            return value==null?hit.group():Matcher.quoteReplacement(escaped(value));
        });
    }
}
