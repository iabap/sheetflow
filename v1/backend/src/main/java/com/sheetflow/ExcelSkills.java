package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.regex.Pattern;

/** Small evidence reports shared by the model and the review card. No sample data. */
final class ExcelSkills {
    private static final JsonNodeFactory N=JsonNodeFactory.instance;
    private static final Pattern COUNT=Pattern.compile("(?<![\\d.])([1-9][0-9]{0,3})\\s*(?:封|份|个(?:文件|工作簿)|workbooks?\\b|files?\\b)",Pattern.CASE_INSENSITIVE);
    private ExcelSkills(){}

    // An automatic request for a single constant header has no second slot
    // in which to display unrelated source columns or invent a detail band.
    static boolean singleHeader(ObjectNode context){
        if(context.path("targets").size()!=1||context.path("sources").size()!=1||
                context.has("instructions")||context.has("已确认口径")||context.has("onlyOutputs"))return false;
        String label=context.path("targets").elements().next().asText();
        if(!label.startsWith("单值 "))return false;
        String heading=TemplateDesign.key(label.substring(3).replaceFirst("[：:]\\s*$",""));
        var source=context.at("/evidence/sourceFacts/0");
        if(source.path("truncated").asBoolean())return false;
        int matches=0;
        for(var col:source.path("columns")){
            if(!TemplateDesign.key(col.path(0).asText()).equals(heading))continue;
            if(col.path(2).asInt()!=source.path("rowCount").asInt()||col.path(3).asInt()!=1)return false;
            matches++;
        }
        return matches==1;
    }

    // Find parallel headings for which there is no direct source column.
    // Present only the observed titles. The model must determine whether
    // these represent categories, missing inputs or intentionally blank slots.
    static ArrayNode unresolvedHeadings(ObjectNode context){
        var known=new HashSet<String>();
        for(var source:context.path("sources"))for(var column:source.path("columns"))
            known.add(TemplateDesign.key(column.asText()));
        var grouped=new LinkedHashMap<String,Set<String>>();
        var fields=context.path("targets").fields();
        while(fields.hasNext()){
            var e=fields.next();
            String at=e.getKey(),label=e.getValue().asText();
            int end=at.indexOf('!');
            if(end<1||!label.startsWith("单值 ")||!label.contains(" / "))continue;
            String title=label.substring(3).strip();
            String[] parts=title.split(" / ",2);
            if(parts.length!=2||known.contains(TemplateDesign.key(title)))continue;
            boolean total=parts[0].equals("合计");
            String field=total?parts[1]:parts[0];
            if(field.isBlank()||known.contains(TemplateDesign.key(field)))continue;
            String key=at.substring(0,end)+" · "+(total?parts[0]:parts[1]);
            grouped.computeIfAbsent(key,k->new LinkedHashSet<>()).add(field);
        }
        var out=N.arrayNode();
        for(var group:grouped.entrySet()){
            if(out.size()>=4)break;
            if(group.getValue().size()<2)continue;
            var labels=out.addObject().put("section",group.getKey()).putArray("labels");
            group.getValue().stream().limit(6).forEach(labels::add);
        }
        return out;
    }

    // A quantity in instructions may be an example. Surface the actual alternatives
    // when it agrees with one key but not the key that connects the two inputs.
    static ObjectNode groupConflict(ObjectNode context){
        var counts=new LinkedHashSet<Integer>();
        for(var turn:context.path("用户要求")){
            var match=COUNT.matcher(turn.asText());
            while(match.find())counts.add(Integer.parseInt(match.group(1)));
        }
        var evidence=context.path("evidence");
        if(counts.isEmpty())for(var candidate:evidence.path("referenceInference").path("groupCandidates"))
            if(candidate.path("verifiedCells").asInt()>0)counts.add(candidate.path("groups").asInt());
        if(counts.size()!=1)return null;
        var linked=DesignProjection.choices(evidence);
        for(var candidate:evidence.path("analysis").path("grouping")){
            if(!counts.contains(candidate.path("groups").asInt()))continue;
            String source=candidate.path("source").asText();
            for(var pair:linked){
                if(!pair.path("primary").asText().equals(source))continue;
                var by=pair.path("by").path(source).asText();
                for(var alternate:evidence.path("analysis").path("grouping")){
                    if(!source.equals(alternate.path("source").asText())||!by.equals(alternate.path("column").asText())
                            ||alternate.path("groups").equals(candidate.path("groups")))continue;
                    var conflict=N.objectNode();
                    conflict.set("countMatch",candidate);
                    conflict.set("sharedKey",alternate);
                    if(context.path("sources").size()==2&&!context.path("targets").isEmpty()&&context.path("targets").size()<=64
                            &&!context.has("onlyOutputs")&&!context.has("mustFill")&&candidate.path("groups").asInt()>alternate.path("groups").asInt()){
                        String other=source.equals("S1")?"S2":"S1";
                        String name=pair.path("by").path(other).asText();
                        String text="按「"+candidate.path("column").asText()+"」分 "+candidate.path("groups").asInt()
                                +" 组，按「"+by+"」匹配 "+other+"「"+name+"」，同一条明细在各对应组重复列出，跳过空键行";
                        if(!name.isBlank()&&text.length()<=100)
                            conflict.putObject("repeat").put("option",text).put("other",other).put("field",name).put("link",by);
                    }
                    return conflict;
                }
            }
        }
        return null;
    }
    static String option(JsonNode key){
        return "按「"+key.path("column").asText()+"」分组（"+key.path("groups").asInt()+" 组）";
    }
    static String question(JsonNode conflict){
        var a=conflict.get("countMatch");var b=conflict.get("sharedKey");
        return a.path("source").asText()+" 的「"+a.path("column").asText()+"」有 "+a.path("groups").asInt()
                +" 组，跨表可匹配的「"+b.path("column").asText()+"」有 "+b.path("groups").asInt()
                +" 组。每份文件按哪一列生成？";
    }
    static void clarifyGrouping(ObjectNode intent,JsonNode conflict){
        if(conflict==null||"single".equals(intent.path("scope").asText()))return;
        var questions=intent.withArray("questions");
        var a=conflict.get("countMatch");var b=conflict.get("sharedKey");
        // A different question's reason may cite both keys as evidence.
        for(var q:questions){
            String prompt=q.path("question").asText()+"\n"+q.path("options");
            if(prompt.contains(a.path("column").asText())&&prompt.contains(b.path("column").asText()))return;
        }
        if(questions.size()>=4)return;
        var q=N.objectNode().put("question",question(conflict));
        q.putArray("options").add(option(a)).add(option(b));
        if(conflict.has("repeat"))q.withArray("options").add(conflict.at("/repeat/option"));
        if(conflict.has("reason")){
            q.set("recommendedOption",conflict.at("/repeat/option"));
            q.set("reason",conflict.get("reason"));
        }
        q.put("localEvidence",true);
        questions.insert(0,q);
    }
    private static void item(ArrayNode list,String name,String status,String summary,List<String> details){
        var skill=list.addObject().put("name",name).put("status",status).put("summary",summary);
        var rows=skill.putArray("details");
        details.stream().distinct().limit(8).forEach(rows::add);
    }
    private static List<String> strings(JsonNode array){
        var list=new ArrayList<String>();
        for(var value:array)if(value.isTextual())list.add(value.asText());
        return list;
    }
    static List<String> differences(JsonNode comparison){
        var notes=new ArrayList<String>();
        int expected=comparison.path("expectedFileCount").asInt(),actual=comparison.path("actualFileCount").asInt();
        if(comparison.has("expectedFileCount")&&expected==0)return List.of("参考成品中没有与模板同名的工作表，无法核对。");
        if(actual!=expected)notes.add("参考成品 "+expected+" 份，本次试算 "+actual+" 份。");
        var files=comparison.path("fileNames");
        int checked=files.path("checked").asInt(),matched=files.path("matched").asInt();
        if(checked>matched)notes.add("参考成品中 "+checked+" 个文件名有 "+matched+" 个能与试算结果一一对应，请核对分组和命名格式。");
        if(comparison.path("uncertainPairs").asInt()>0)
            notes.add(comparison.path("uncertainPairs").asInt()+" 份成品缺少可靠的对应关系，未核对单元格。");
        for(var sheet:comparison.path("sheets")){
            var rows=sheet.path("detailRowDiffs");
            int more=rows.path("moreRowsFiles").asInt(),fewer=rows.path("fewerRowsFiles").asInt();
            String name="第 "+sheet.path("sheet").asInt()+" 张表";
            if(sheet.path("missingSheetFiles").asInt()>0)notes.add(name+"在 "+sheet.path("missingSheetFiles").asInt()+" 份试算文件中缺失。");
            if(more+fewer>0)notes.add(name+"与参考成品相比，"+more+" 份明细行数偏多，"+fewer+" 份偏少。请核对筛选和关联条件。");
            if(sheet.path("subtotalDiffFiles").asInt()>0)notes.add(name+"有 "+sheet.path("subtotalDiffFiles").asInt()+" 份小计行数不同，请核对分组。");
            for(var shift:sheet.path("columnShifts")){
                notes.add(name+"有 "+shift.path("affectedFiles").asInt()+" 份"+("total".equals(shift.path("rowKind").asText())?"合计":"明细")
                        +"可能填错列，参考成品在 "+shift.path("expectedCol").asText()+" 列，试算在 "+shift.path("actualCol").asText()+" 列。");
                break;
            }
            for(var missing:sheet.path("missingCells")){
                String what=switch(missing.path("expectedKind").asText()){case "number"->"数值";case "date"->"日期";default->"文本";};
                notes.add(name+" "+missing.path("cell").asText()+" 有 "+missing.path("missingFiles").asInt()+" 份缺少"+what+"。");
                break;
            }
            for(var extra:sheet.path("extraCells")){
                notes.add(name+" "+extra.path("cell").asText()+" 有 "+extra.path("extraFiles").asInt()+" 份多填了内容。");
                break;
            }
            for(var value:sheet.path("valueMismatches")){
                notes.add(name+" "+value.path("cell").asText()+" 有 "+value.path("diffFiles").asInt()+" 份取值不同，请核对来源列或计算方式。");
                break;
            }
            for(var detail:sheet.path("detailValueDiffs")){
                notes.add(name+"从 "+detail.path("cell").asText()+" 展开的明细中，有 "+detail.path("diffFiles").asInt()+" 份行数相同但内容或顺序不同。");
                break;
            }
        }
        if(notes.size()>10)return List.copyOf(notes.subList(0,10));
        return notes;
    }
    static String describe(JsonNode rule){
        String column="「"+rule.path("column").asText()+"」";
        String action=switch(rule.path("fn").asText()){
            case "sum"->"求和";case "min"->"取最小值";case "max"->"取最大值";
            case "add"->"加";case "sub"->"减";case "mul"->"乘";default->"";
        };
        String how=switch(rule.path("mode").asText()){
            case "first"->"取组内相同的"+column;
            case "sum"->column+"求和";
            case "group"->"按「"+rule.path("groupBy").asText()+"」分组"+(action.isEmpty()?"":"后对"+column+action);
            case "aggregate"->column+action;
            case "calc"->column+action+"「"+rule.path("arg").asText()+"」";
            case "filteredSum"->"「"+rule.path("where").asText()+"」"+("empty".equals(rule.path("fn").asText())?"为空":"非空")+"时对"+column+"求和";
            default->"逐行取"+column;
        };
        return rule.path("at").asText()+" ← "+rule.path("from").asText()+" · "+how+"（"+rule.path("checkedFiles").asInt()+" 份）";
    }
    static ArrayNode report(ObjectNode context,ObjectNode intent,DesignCompiler.Work work,JsonNode result,String error){
        var list=N.arrayNode();
        var evidence=context.path("evidence");
        var analysis=evidence.path("analysis");
        var inputs=new ArrayList<String>();
        for(var source:evidence.path("sourceFacts")){
            String id="S"+source.path("source").asInt();
            inputs.add(id+" · "+source.path("rowCount").asInt()+" 行，"+context.path("sources").path(id).path("columns").size()+" 列");
        }
        int targets=context.path("targets").size();
        item(list,"Excel 结构分析","done",inputs.size()+" 张源表，"+targets+" 处候选位置",inputs);
        var relations=strings(analysis.path("notes"));
        for(var rel:analysis.path("relationships")){
            relations.add(rel.path("left").asText()+" 与 "+rel.path("right").asText()+" 双向匹配率 "
                    +rel.path("leftMatchPct").asDouble()+"% / "+rel.path("rightMatchPct").asDouble()+"%");
        }
        item(list,"数据关系分析","done",analysis.path("grouping").size()+" 个分组候选，"
                +analysis.path("relationships").size()+" 对跨表字段",relations);
        if(evidence.has("referenceInference")){
            var ref=evidence.get("referenceInference");var verified=new ArrayList<String>();
            if(ref.path("partial").asBoolean())verified.add("仅核对了可识别且在处理上限内的区域。");
            if(ref.has("filenameCandidate"))verified.add("文件名与 "+ref.at("/filenameCandidate/pattern").asText()+" 一致（"
                    +ref.at("/filenameCandidate/checkedFiles").asInt()+" 份）。");
            else if(ref.path("matchingFiles").asInt()>1)verified.add("现有证据无法唯一确认文件命名规则。");
            if(ref.path("extraWorkbookCount").asInt()>0)verified.add("另有 "+ref.path("extraWorkbookCount").asInt()+" 份工作簿未匹配模板，未参与推断。");
            if(ref.path("ambiguousProcesses").asInt()>0)verified.add(ref.path("ambiguousProcesses").asInt()+" 处能用多种加工方式得到相同结果，暂不推断。");
            for(var key:ref.path("groupCandidates"))if(key.path("verifiedCells").asInt()>0)verified.add(key.path("from").asText()+" · "+key.path("by").asText()
                    +" 与份数一致，"+key.path("verifiedCells").asInt()+" 处取值吻合");
            for(var match:ref.path("processCandidates"))verified.add(describe(match));
            for(var match:ref.path("mappingCandidates"))verified.add(describe(match));
            boolean review=ref.path("partial").asBoolean()||ref.path("mappingCandidates").isEmpty()||ref.has("ambiguousProcesses")
                    ||ref.path("matchingFiles").asInt()>1&&!ref.has("filenameCandidate");
            item(list,"参考成品逆向分析",review?"review":"done",ref.path("matchingFiles").asInt()+" 份结构匹配，"
                    +ref.path("mappingCandidates").size()+" 条取值候选，"+ref.path("processCandidates").size()+" 条加工候选",verified);
        }
        if(intent!=null){
            var rules=strings(intent.path("rules"));
            if(!context.path("已确认口径").isEmpty())rules.add(0,"已读取 "+context.path("已确认口径").size()+" 条已确认规则。");
            item(list,"用户意图",!intent.path("questions").isEmpty()?"review":"done",intent.path("goal").asText(),rules);
        }
        if(work!=null){
            var stages=new ArrayList<String>();
            for(var stage:work.counts())stages.add(stage.path("name").asText()+" · "+stage.path("rows").asInt()+" 行，"+stage.path("columns").asInt()+" 列");
            item(list,"数据处理", "done",stages.isEmpty()?"直接使用源表":stages.size()+" 步已在本地执行",stages);
        }
        if(result!=null){
            if(targets>0){
                var marks=new ArrayList<String>();
                for(var mark:result.path("bindings"))marks.add(mark.path("sheet").asText()+"!"+mark.path("cell").asText()+" ← "+mark.path("field").asText());
                item(list,"模板映射","done",marks.size()+" 处已标注",marks);
            }
            var notes=strings(result.path("reviewNotes"));
            item(list,"结果验证",notes.isEmpty()?"done":"review",notes.isEmpty()?"本地试算通过":notes.size()+" 项需要核对",notes);
        }
        if(error!=null)item(list,intent==null?"意图校验":work==null?"加工校验":"交付校验","error",error,List.of("保留原草稿，不自动重发。"));
        return list;
    }
}
