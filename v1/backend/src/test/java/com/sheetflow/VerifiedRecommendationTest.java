package com.sheetflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.excel.*;
import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.ReferenceComparator.WorkbookSnapshot;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class VerifiedRecommendationTest {
    private final ObjectMapper json=new ObjectMapper();
    private static final String INPUT="""
        批号,登记时间,净额,总额,制作者
        1,2026-10-12,5,23,人员甲
        1,,3,19,人员甲
        2,2026-11-01,4,25,人员乙
        3,,7,99,人员乙
        """;
    private static final String CHOICE="按「登记时间」是否为空区分：有时间计入已登记，无时间计入未登记，金额取「净额」";
    private static final String OTHER=CHOICE.replace("净额","总额");
    private ObjectNode question(String text,String... options){
        var q=json.createObjectNode().put("question",text);
        q.set("options",json.valueToTree(options));
        return q;
    }
    private ObjectNode paired(){return question("「已登记」「未登记」两栏分别取 S1 的哪个字段、按什么条件区分？",OTHER,CHOICE);}
    private ObjectNode context(){
        var context=json.createObjectNode();
        context.putObject("targets").put("P1!B3","单值 负责人：")
                .put("P1!C4","单值 已登记 / 统计").put("P1!D4","单值 未登记 / 统计");
        var ref=context.putObject("evidence").putObject("referenceInference").put("matchingFiles",3);
        var processes=ref.putArray("processCandidates");
        for(String fn:List.of("empty","notEmpty"))processes.addObject().put("from","S1").put("by","批号")
                .put("at",fn.equals("empty")?"P1!D4":"P1!C4").put("column","净额").put("where","登记时间")
                .put("mode","filteredSum").put("fn",fn).put("checkedFiles",3);
        ref.putArray("mappingCandidates").addObject().put("from","S1").put("by","批号")
                .put("at","P1!B3").put("column","制作者").put("mode","first").put("checkedFiles",3);
        return context;
    }
    @Test void requiresUniqueCompleteEvidenceForBothSidesAndADirectionalMatch(){
        var context=context();
        var answer=VerifiedRecommendation.find(context,paired());
        assertEquals(CHOICE,answer.option());
        assertTrue(answer.reason().contains("3 份")&&answer.reason().contains("净额")&&answer.reason().contains("登记时间"));
        for(String changed:List.of(CHOICE.replace("登记时间","创建时间"),CHOICE.replace("未登记","已登记"),
                CHOICE.replace("计入已登记","计入未登记").replace("无时间计入未登记","无时间计入已登记"),
                CHOICE.replace("金额取","金额不取"),CHOICE+"，删除其他行")){
            var q=paired();
            q.withArray("options").set(1,TextNode.valueOf(changed));
            assertNull(VerifiedRecommendation.find(context,q),changed);
        }
        assertNull(VerifiedRecommendation.find(context,question("已登记和未登记",CHOICE,CHOICE.replace("金额取","取"))));
        assertNull(VerifiedRecommendation.find(context,question("汇总方式",OTHER,CHOICE)));
        assertNull(VerifiedRecommendation.find(context,question("S2 已登记和未登记",OTHER,CHOICE)));
        assertNull(VerifiedRecommendation.find(context,paired().put("multi",true)));
        assertNull(VerifiedRecommendation.find(context,paired().put("manualOnly",true)));
        assertNull(VerifiedRecommendation.find(json.createObjectNode(),paired()));
        for(String key:List.of("column","where","by","from","fn","mode","checkedFiles")){
            var changed=context();
            ((ObjectNode)changed.at("/evidence/referenceInference/processCandidates/0")).put(key,"其他");
            assertNull(VerifiedRecommendation.find(changed,paired()),key);
        }
        var candidates=(ArrayNode)context.at("/evidence/referenceInference/processCandidates");
        candidates.add(candidates.get(0).deepCopy());
        assertNull(VerifiedRecommendation.find(context,paired()));
        candidates.remove(2);
        candidates.remove(1);
        assertNull(VerifiedRecommendation.find(context,paired()));
    }
    @Test void validatedCardUsesConfirmedReferenceLocallyWithoutRequestingAReview()throws Exception{
        var raw=json.createObjectNode().put("mode","clarify").put("message","核对字段");
        raw.putArray("questions").add(paired());
        var questions=FlowAssistant.validate(json,raw.toString()).path("questions");
        assertFalse(questions.get(0).path("recommended").asBoolean());
        assertFalse(new QuestionReview(context(),questions).needed());
        assertEquals("reference",questions.get(0).path("recommendationSource").asText());
        assertEquals(CHOICE,questions.get(0).path("recommendedOption").asText());
    }
    @Test void directMappingsNeedAnExactLabelAndOneConfirmedColumn(){
        var context=context();
        var q=question("负责人取哪列？","取制作者","取复核者");
        assertEquals("取制作者",VerifiedRecommendation.find(context,q).option());
        assertNull(VerifiedRecommendation.find(context,question("接收人取哪列？","制作者","复核者")));
        assertNull(VerifiedRecommendation.find(context,question("负责人取哪列？","取制作者代码","取复核者")));
        var mappings=(ArrayNode)context.at("/evidence/referenceInference/mappingCandidates");
        mappings.add(((ObjectNode)mappings.get(0).deepCopy()).put("column","复核者"));
        assertNull(VerifiedRecommendation.find(context,q));
    }

    private static byte[] book(String number,String other,String author,int yes,int no)throws IOException{
        try(var wb=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var page=wb.createSheet("核对");
            var top=page.createRow(0);
            var id=top.createCell(4);
            if(number!=null)id.setCellValue(number);
            var second=top.createCell(5);
            if(other!=null)second.setCellValue(other);
            var name=page.createRow(2).createCell(1);
            var row=page.createRow(3);
            var a=row.createCell(2);
            var b=row.createCell(3);
            if(author!=null){
                name.setCellValue(author);
                a.setCellValue(yes);
                b.setCellValue(no);
            }
            wb.write(out);
            return out.toByteArray();
        }
    }
    private ObjectNode infer(String number,boolean conflict,boolean fixed)throws IOException{
        var plan=new Plan(List.of(new Source("表","",1)),List.of(),List.of(),null,List.of());
        var inputs=List.of(List.of(new Upload("data.csv",INPUT.getBytes(StandardCharsets.UTF_8))));
        var files=List.of(new WorkbookSnapshot(book("隐私前缀03",conflict?"冲突01":null,"人员乙",0,7)),
                new WorkbookSnapshot(book(number,conflict?"冲突02":null,"人员甲",5,3)),
                new WorkbookSnapshot(book("隐私前缀02",conflict?"冲突03":null,"人员乙",4,0)));
        return ReferenceEvidence.analyze(book(fixed?"固定内容":null,null,null,0,0),files,
                Map.of("P1!B3",false,"P1!C4",false,"P1!D4",false),plan,inputs,SourceProfiler.profile(plan,inputs));
    }
    @Test void unlabeledNumberedHeaderAlignsShuffledBooksButNeverBecomesATarget()throws Exception{
        var evidence=infer("隐私前缀01",false,false);
        assertEquals(2,evidence.path("processCandidates").size(),evidence::toString);
        assertEquals(1,evidence.path("mappingCandidates").size());
        assertEquals(3,evidence.at("/structure/0/targetCells").asInt());
        for(String secret:List.of("隐私前缀","人员","P1!E1","data.csv"))
            assertFalse(evidence.toString().contains(secret));
        var context=context();
        context.putObject("evidence").set("referenceInference",evidence);
        assertEquals(CHOICE,VerifiedRecommendation.find(context,paired()).option());
        for(var failed:List.of(infer("隐私前缀01",true,false),infer("隐私前缀01",false,true),
                infer("其他前缀01",false,false),infer("隐私前缀02",false,false),infer(null,false,false))){
            assertTrue(failed.path("mappingCandidates").isEmpty(),failed::toString);
            assertTrue(failed.path("processCandidates").isEmpty(),failed::toString);
        }
    }
}
