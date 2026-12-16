package com.sheetflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sheetflow.excel.*;
import com.sheetflow.excel.FlowEngine.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExcelAnalysisTest {
    private static final List<Source> SOURCES=List.of(new Source("区域机密","",1),new Source("内部目录","",1));
    private static List<List<Upload>> inputs(String... csv){
        return Arrays.stream(csv).map(text->List.of(new Upload("秘密文件.csv",text.getBytes(StandardCharsets.UTF_8)))).toList();
    }
    private static Plan plan(List<Step> steps,String sum){
        return new Plan(SOURCES,steps,List.of(new Output("结果","汇集",List.of())),null,
                sum==null?List.of():List.of(new FlowLayout.Binding("成品","A3","汇集",sum,"sum")));
    }
    private static Step step(String text)throws Exception{return new ObjectMapper().readValue(text,Step.class);}
    private static List<String> audit(Plan plan,String... csv){
        var engine=new FlowEngine();
        var result=engine.run(plan,inputs(csv));
        assertNull(result.error());
        return ExcelAnalysis.review(plan,result,engine);
    }
    @Test void comparesGroupCountsAndMapsTemplateAreasWithoutLeakingData(){
        var csv=inputs("批次编号,工厂代码,成本\n私有批次1,内部甲,818\n私有批次2,内部甲,982\n私有批次3,内部乙,762\n,,2562\n",
                       "地点,工序,成本\n内部甲,私有工序1,188\n内部甲,私有工序2,132\n内部乙,私有工序3,918\n");
        var profile=SourceProfiler.profile(plan(List.of(),null),csv);
        var survey=new TemplateDesign.Survey(List.of(new TemplateDesign.Region(2,"成品",5,"rows",
                Map.of("A5","工序","B5","成本","C5","未公开备注"))),List.of(),false);
        var result=ExcelAnalysis.describe(profile,survey);
        assertEquals("manyToMany",result.at("/relationships/0/nonBlankCardinality").asText());
        assertEquals("possibleFanout",result.at("/relationships/0/risk").asText());
        assertEquals("工厂代码",result.at("/grouping/0/column").asText());
        assertEquals(1,result.at("/grouping/0/blankRows").asInt());
        assertEquals(2,result.at("/grouping/0/groups").asInt());
        assertEquals(1,result.at("/layout/0/unmatched").asInt());
        assertEquals(1,result.at("/layout/0/ambiguous").asInt());
        assertTrue(result.path("notes").toString().contains("「批次编号」3 组"),result.toString());
        for(var privateText:List.of("秘密文件","区域机密","内部目录","成品","私有","内部甲","未公开备注","2562"))
            assertFalse(result.toString().contains(privateText),result.toString());
    }
    @Test void oneEmptyRowIsNotADuplicate(){
        var csv=inputs("编码,数值\n甲,1\n乙,2\n,3\n","料号,属性\n甲,蓝\n乙,绿\n,灰\n");
        var profile=SourceProfiler.profile(plan(List.of(),null),csv);
        var result=ExcelAnalysis.describe(profile,null);
        assertEquals("oneToOne",result.at("/relationships/0/nonBlankCardinality").asText());
        assertTrue(result.at("/grouping/0/uniqueNonBlank").asBoolean());
        assertFalse(result.at("/relationships/0").has("risk"));
    }
    @Test void checksEveryRowEvenWhenFirstThirtyAppearUnique()throws Exception{
        var left=new StringBuilder("ID,数量\n");
        var right=new StringBuilder("编号,数值\n");
        for(int n=0;n<30;n++){
            left.append("A").append(n).append(",1\n");
            right.append("A").append(n).append(",10\n");
        }
        left.append("私有甲,1\n私有甲,2\n私有丙,3\n");
        right.append("私有甲,821\n私有甲,973\n");
        var join=step("""
             {"op":"join","name":"汇集","input":"区域机密","right":"内部目录","keys":["ID"],"match":["编号"],"fn":"manyToMany"}
             """);
        var notes=audit(plan(List.of(join),"数值"),left.toString(),right.toString()).toString();
        for(var message:List.of("33 行增加到 35 行","1 组发生多对多匹配","2 条右表记录被多次匹配","1 行未匹配到右表"))
            assertTrue(notes.contains(message),notes);
        for(var sensitive:List.of("区域机密","内部目录","私有","821","973","秘密文件"))
            assertFalse(notes.contains(sensitive));
    }
    @Test void rightHandLookupDoesNotWarnUntilActuallySummed()throws Exception{
        var join=step("""
             {"op":"join","name":"汇集","input":"区域机密","right":"内部目录","keys":["地点","代码"],"match":["区域","ID"],"fn":"manyToOne"}
             """);
        String left="地点,代码,数量\n东,甲,1\n东,甲,2\n西,甲,3\n",right="区域,ID,数量\n东,甲,8\n西,甲,5\n";
        assertTrue(audit(plan(List.of(join),"数量"),left,right).isEmpty());
        assertTrue(audit(plan(List.of(join),"内部目录.数量"),left,right).get(0).contains("1 条右表记录"));
    }
    @Test void detectsSummingDetailAndInsertedSubtotalsTogether()throws Exception{
        var subtotal=step("""
             {"op":"subtotal","name":"汇集","input":"区域机密","keys":["组"],"field":"说明","match":["数量"]}
             """);
        String left="组,数量,说明\n红,3,甲\n红,4,乙\n蓝,5,丙\n",right="编号,件数\nP,12\n";
        assertTrue(audit(plan(List.of(subtotal),null),left,right).isEmpty());
        assertTrue(audit(plan(List.of(subtotal),"数量"),left,right).get(0).contains("插入 2 行小计"));
    }
    @Test void sumAfterRenameAndSortStillReusesLookupValues()throws Exception{
        var join=step("""
            {"op":"join","name":"补列","input":"区域机密","right":"内部目录","keys":["ID"],"match":["代码"],"fn":"manyToOne"}
            """);
        var select=step("""
            {"op":"select","name":"改名","input":"补列","metrics":[{"field":"用量","as":"实际用量"}]}
            """);
        var sort=step("""
            {"op":"sort","name":"汇集","input":"改名","field":"实际用量","fn":"numAsc"}
            """);
        var notes=audit(plan(List.of(join,select,sort),"实际用量"),"ID,货品\nK,甲\nK,乙\n","代码,用量\nK,10\n");
        assertTrue(notes.toString().contains("1 条右表记录"),notes.toString());
    }
}
