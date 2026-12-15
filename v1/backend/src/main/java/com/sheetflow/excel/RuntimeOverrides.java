package com.sheetflow.excel;

import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import java.util.*;

/** Immutable per-run rules. Never part of Plan or the stored workbook. */
public final class RuntimeOverrides {
    private RuntimeOverrides(){}
    private static void check(boolean valid){
        if(!valid)throw new IllegalArgumentException("本次运行清洗规则无效，请检查数据源、表头行和列名映射");
    }
    private static void name(String s){
        check(s!=null&&!s.isBlank()&&s.length()<=80&&s.equals(s.strip())&&s.chars().noneMatch(Character::isISOControl));
    }
    public record SourceOverride(Integer header,Map<String,String> aliases){
        public SourceOverride{
            check(header==null||header>=1&&header<=100);
            check(aliases!=null&&aliases.size()<=64);
            aliases.forEach((from,to)->{name(from);name(to);});
            aliases=Map.copyOf(aliases);
        }
        int row(FlowEngine.Source source){return header==null?source.header():header;}
        List<String> fields(List<String> fields){return fields.stream().map(f->aliases.getOrDefault(f,f)).toList();}
    }
    public record Overrides(Map<String,SourceOverride> sources,boolean cleanNumbers,boolean normalizeKeys,Set<String> excludeGroups){
        public Overrides(Map<String,SourceOverride> sources,boolean cleanNumbers,boolean normalizeKeys){
            this(sources,cleanNumbers,normalizeKeys,Set.of());
        }
        public Overrides(Map<String,SourceOverride> sources,boolean cleanNumbers){this(sources,cleanNumbers,false);}
        public static final Overrides EMPTY=new Overrides(Map.of(),false);
        private static final SourceOverride DEFAULT=new SourceOverride(null,Map.of());
        public Overrides{
            check(sources!=null&&sources.size()<=16);
            sources.forEach((key,value)->{name(key);check(value!=null);});
            sources=Map.copyOf(sources);
            check(excludeGroups!=null&&excludeGroups.size()<=2000);
            excludeGroups.forEach(key->check(validGroupKey(key)));
            excludeGroups=Set.copyOf(excludeGroups);
        }
        SourceOverride forSource(String name){return sources.getOrDefault(name,DEFAULT);}
    }
    static boolean validGroupKey(String key){
        return key!=null&&!key.isEmpty()&&key.length()<=120&&key.chars().noneMatch(Character::isISOControl);
    }
    private static void keys(JsonNode node,Set<String> allowed){
        check(node.isObject());
        node.fieldNames().forEachRemaining(k->check(allowed.contains(k)));
    }
    // Reject scalar coercions (including floating-point headers), duplicate keys and trailing JSON.
    public static Overrides parse(ObjectMapper mapper,String text,FlowEngine.Plan plan){
        if(text==null)return Overrides.EMPTY;
        // Keep the existing budget for the original rules, plus up to 2000 escaped group keys.
        check(text.length()<=16000+2000*(120*6+4));
        try{
            JsonNode root=mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(text);
            check(root!=null);
            keys(root,Set.of("sources","cleanNumbers","normalizeKeys","excludeGroups"));
            var excluded=new LinkedHashSet<String>();
            if(root.has("excludeGroups")){
                var array=root.get("excludeGroups");
                check(array.isArray()&&array.size()<=2000);
                for(var key:array){
                    check(key.isTextual());
                    excluded.add(key.textValue());
                }
                if(text.length()>16000){
                    var originalRules=(com.fasterxml.jackson.databind.node.ObjectNode)root;
                    originalRules.remove("excludeGroups");
                    check(originalRules.toString().length()<=16000);
                }
            }else check(text.length()<=16000);
            check(!root.has("normalizeKeys")||root.get("normalizeKeys").isBoolean());
            check(!root.has("cleanNumbers")||root.get("cleanNumbers").isBoolean());
            check(!root.has("sources")||root.get("sources").isObject());
            var sources=new HashMap<String,SourceOverride>();
            root.path("sources").fields().forEachRemaining(entry->{
                check(plan.sources().stream().anyMatch(s->s.name().equals(entry.getKey())));
                var node=entry.getValue();
                keys(node,Set.of("header","aliases"));
                var header=node.path("header");
                check(!node.hasNonNull("header")||header.isIntegralNumber()&&header.canConvertToInt());
                check(!node.has("aliases")||node.get("aliases").isObject());
                var aliases=new HashMap<String,String>();
                node.path("aliases").fields().forEachRemaining(a->aliases.put(a.getKey(),a.getValue().textValue()));
                sources.put(entry.getKey(),new SourceOverride(node.hasNonNull("header")?header.intValue():null,aliases));
            });
            return new Overrides(sources,root.path("cleanNumbers").asBoolean(),root.path("normalizeKeys").asBoolean(),excluded);
        }catch(IOException e){throw new IllegalArgumentException("清洗规则 JSON 无效");}
    }
}
