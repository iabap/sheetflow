package com.company.confirmation;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.*;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@org.springframework.test.context.TestPropertySource(properties="confirmation.model.allow-private-network=true")
class FlowDiagnoseTest extends PlatformTest {
    private MockHttpSession actor;
    private String path;
    private static final String CONFIG="""
            {"sources":[{"name":"账本","header":1}],"steps":[],
             "outputs":[{"input":"账本","sheet":"结果","columns":[{"field":"总账科目"}]}]}
            """;
    @BeforeEach void setup()throws Exception{
        actor=admin();
        db.update("UPDATE ai_model_config SET enabled=FALSE");
        db.update("INSERT INTO flow_template(subject_id,name,revision,definition,created_by) VALUES(1,'体检',1,?,'trial')",CONFIG);
        path="/api/flows/run/"+db.queryForObject("SELECT id FROM flow_template WHERE name='体检'",Long.class)+"/diagnose";
    }
    private MockMultipartFile data(String field)throws IOException{
        try(var book=new XSSFWorkbook();var bytes=new ByteArrayOutputStream()){
            var sheet=book.createSheet("私密工作表");
            var header=sheet.createRow(0);
            header.createCell(0).setCellValue(field);
            header.createCell(1).setCellValue("金额");
            var row=sheet.createRow(1);
            row.createCell(0).setCellValue("示例私密客户张某");
            row.createCell(1).setCellValue(938421.22);
            book.write(bytes);
            return new MockMultipartFile("source0","客户文件.xlsx",TemplatePreviewApiTest.XLSX,bytes.toByteArray());
        }
    }
    private JsonNode check(String field)throws Exception{
        return ok(actor,multipart(path).file(data(field)).param("code","DEMO"),null);
    }
    @Test void suggestsNearMatchAndRejectsLayoutOverride()throws Exception{
        var report=check("总帐科目");
        assertEquals("ERROR",report.path("status").asText());
        assertEquals("总帐科目",report.at("/fixes/0/actualField").asText());
        assertEquals("总账科目",report.at("/fixes/0/targetField").asText());
        assertTrue(report.at("/issues/0/suggestion").asText().contains("「总帐科目」改为「总账科目」"));
        send(actor,multipart(path).file(file(actor,"layout")).param("code","DEMO"),null).andExpect(status().isBadRequest());
    }
    @Test void wrongHeader()throws Exception{
        db.update("UPDATE flow_template SET definition=? WHERE name='体检'",CONFIG.replace("header\":1","header\":2"));
        var report=check("总账科目");
        assertTrue(report.at("/issues/0/detail").asText().contains("疑似第 1 行"));
        assertTrue(report.at("/issues/0/suggestion").asText().contains("第 2 行"));
    }
    @Test void cleanAndOfflineAsOperator()throws Exception{
        db.update("UPDATE ai_model_config SET enabled=TRUE,base_url='http://127.0.0.1:1'");
        actor=create(actor,"diagnostic","OPERATOR");
        var report=check("总账科目");
        assertEquals("PASS",report.path("status").asText());
        assertFalse(report.get("aiUsed").asBoolean());
        assertEquals("本地规则引擎",report.get("modelName").asText());
        assertTrue(report.get("issues").isEmpty());
    }
    @Test void filterAndNumericIssues()throws Exception{
        var step="""
                {"input":"账本","op":"filter","name":"筛选","field":"金额","fn":"eq","constant":true,"arg":"0"}
                """;
        db.update("UPDATE flow_template SET definition=? WHERE name='体检'",CONFIG.replace("[]","["+step+"]"));
        assertEquals("WARN",check("总账科目").path("status").asText());
        step="""
                {"input":"账本","op":"calc","name":"计算","field":"总账科目","fn":"add","constant":true,"arg":"1","as":"结果"}
                """;
        db.update("UPDATE flow_template SET definition=? WHERE name='体检'",CONFIG.replace("[]","["+step+"]"));
        assertTrue(check("总账科目").at("/issues/0/location").asText().contains("第 2 行"));
    }
    @Test void splitCoverageAndBlankKeys()throws Exception{
        var config="""
                {"sources":[{"name":"主表","header":1},{"name":"明细","header":1}],"steps":[],
                 "outputs":[{"input":"明细","sheet":"结果"}],"split":{"input":"主表","field":"总账科目"}}
                """;
        db.update("UPDATE flow_template SET definition=? WHERE name='体检'",config);
        var main=data("总账科目");
        for(String key:List.of("","未匹配","示例私密客户张某")){
            try(var book=new XSSFWorkbook(main.getInputStream());var bytes=new ByteArrayOutputStream()){
                var sheet=book.getSheetAt(0);
                sheet.getRow(1).getCell(0).setCellValue(key);
                if(!key.isEmpty())sheet.createRow(2).createCell(0).setCellValue("另一个分组");
                book.write(bytes);
                var modified=new MockMultipartFile("source0","主表.xlsx",TemplatePreviewApiTest.XLSX,bytes.toByteArray());
                var detail=new MockMultipartFile("source1","明细.xlsx",TemplatePreviewApiTest.XLSX,main.getBytes());
                var report=ok(actor,multipart(path).file(modified).file(detail).param("code","DEMO"),null);
                if(key.startsWith("示例")){
                    assertEquals("WARN",report.path("status").asText());
                    assertEquals("部分分组没有明细",report.at("/issues/0/title").asText());
                }else{
                    assertEquals("ERROR",report.path("status").asText());
                    assertTrue(report.at("/issues/0/location").asText().contains("第 2 行"));
                    assertTrue(report.at("/issues/0/detail").asText().contains(key.isEmpty()?"空值":"未列出"));
                }
            }
        }
    }
    @Test void aiReceivesOnlyStructuralDataAndBadResponsesFallBack()throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var request=new AtomicReference<JsonNode>();
        var response=new AtomicReference<>("{\"status\":\"PASS\",\"summary\":\"数据完整\",\"issues\":[]}");
        server.createContext("/v1/chat/completions",exchange->{
            request.set(json.readTree(exchange.getRequestBody()));
            byte[] bytes=json.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content",response.get())))));
            exchange.sendResponseHeaders(200,bytes.length);
            try(var stream=exchange.getResponseBody()){stream.write(bytes);}
        });
        server.start();
        try{
            long id=ok(actor,post("/api/models"),Map.of("provider","OPENAI_COMPAT","modelName","体检模型","name","体检",
                    "baseUrl","http://127.0.0.1:"+server.getAddress().getPort()+"/v1")).path("id").asLong();
            var report=ok(actor,multipart(path).file(data("总账科目")).param("code","DEMO").param("modelId",""+id),null);
            assertTrue(report.get("aiUsed").asBoolean());
            assertEquals("数据完整",report.get("summary").asText());
            assertEquals("体检模型",report.get("modelName").asText());
            assertEquals(1,json.readTree(request.get().at("/messages/1/content").asText()).at("/files/0/rows").asInt());
            response.set("""
                    {"status":"ERROR","summary":"需检查列名","issues":[
                     {"severity":"error","title":"缺列","location":"表头","detail":"缺列","suggestion":"对照源系统导出字段。"},
                     {"severity":"error","title":"试算","location":"步骤","detail":"试算失败","suggestion":"重新上传后试算。"}]}
                    """);
            var enhanced=check("总帐科目");
            assertTrue(enhanced.get("aiUsed").asBoolean());
            assertEquals("ALIAS",enhanced.at("/fixes/0/kind").asText());
            assertTrue(enhanced.at("/issues/0/suggestion").asText().contains("总账科目"));
            assertTrue(enhanced.at("/issues/0/suggestion").asText().contains("源系统"));
            for(String malformed:List.of("","{}","{bad","{\"status\":\"PASS\",\"issues\":[{}],\"summary\":\"abc\"}"))
                {response.set(malformed);assertFalse(check("总账科目").get("aiUsed").asBoolean());}
            db.update("UPDATE flow_template SET definition=? WHERE name='体检'",CONFIG.replace("header\":1","header\":2"));
            request.set(null);
            assertEquals("ERROR",check("总账科目").path("status").asText());
            for(String secret:List.of("私密","张某","客户文件","938421"))assertFalse(request.get().toString().contains(secret));
        }finally{server.stop(0);}
    }

    static final String GROUP="""
            {"sources":[{"name":"账本","header":1}],"steps":[{"name":"合计","op":"group","input":"账本",
             "keys":["客户编号","总账科目"],"metrics":[{"field":"金额","as":"合计","fn":"sum"}]}],
             "outputs":[{"sheet":"结果","input":"合计","columns":[]}]}
            """;
    static final String RULES="""
            {"sources":{"账本":{"header":2,"aliases":{"客户编码":"客户编号","总帐科目":"总账科目"}}},"cleanNumbers":true}
            """;
    static MockMultipartFile shifted(String amount){
        String csv="明细清单\n客户编码,总帐科目,金额\nA,01,\""+amount+"\"\nA,01, 300.00 \n";
        return new MockMultipartFile("source0","账.csv","text/csv",csv.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    @Test void combinesHeaderAliasesAndCurrencyWithoutChangingDefinition()throws Exception{
        db.update("UPDATE flow_template SET definition=? WHERE name='体检'",GROUP);
        var file=shifted("\u00a0 ￥ 1,200.50元 ");
        var report=ok(actor,multipart(path).file(file).param("code","DEMO"),null);
        var fixes=report.get("fixes");
        assertEquals(4,fixes.size(),report.toString());
        assertEquals(2,fixes.at("/0/header").asInt());
        assertEquals("客户编号",fixes.at("/1/targetField").asText());
        assertEquals("总账科目",fixes.at("/2/targetField").asText());
        assertEquals("CLEAN_NUMBERS",fixes.at("/3/kind").asText());
        var clean=ok(actor,multipart(path).file(file).param("code","DEMO").param("overrides",RULES),null);
        assertEquals("PASS",clean.path("status").asText(),clean.toString());
        assertTrue(clean.get("fixes").isEmpty());
        var trial=ok(actor,multipart(path.replace("diagnose","trial")).file(file).param("code","DEMO").param("overrides",RULES),null);
        assertEquals("1500.5",trial.at("/outputs/0/rows/0/values/2").asText());
        var bytes=send(actor,multipart(path.replace("diagnose","export")).file(file).param("code","DEMO").param("overrides",RULES),null)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try(var workbook=new XSSFWorkbook(new ByteArrayInputStream(bytes))){
            assertEquals(1500.5,workbook.getSheetAt(0).getRow(1).getCell(2).getNumericCellValue());
        }
        assertEquals(GROUP,db.queryForObject("SELECT definition FROM flow_template WHERE name='体检'",String.class));
        assertEquals("ERROR",ok(actor,multipart(path).file(file).param("code","DEMO"),null).get("status").asText());
    }
    @Test void refusesAmbiguousMappingAndDuplicateTargets()throws Exception{
        db.update("UPDATE flow_template SET definition=? WHERE name='体检'",CONFIG.replace("总账科目","客户编号"));
        var file=new MockMultipartFile("source0","数据.csv","text/csv","客户编码,客户代码\n1,2".getBytes());
        assertTrue(ok(actor,multipart(path).file(file).param("code","DEMO"),null).get("fixes").isEmpty());
        var rules="""
                {"sources":{"账本":{"aliases":{"客户编码":"客户代码"}}}}
                """;
        var trial=ok(actor,multipart(path.replace("diagnose","trial")).file(file).param("code","DEMO").param("overrides",rules),null);
        assertTrue(trial.path("error").asText().contains("重复列"));
    }
    @Test void cleaningNeverTurnsTextOrBlankIntoZero()throws Exception{
        db.update("UPDATE flow_template SET definition=? WHERE name='体检'",GROUP);
        for(String bad:List.of("待定","","￥元","1,23","1- 2")){
            var file=shifted(bad);
            var report=ok(actor,multipart(path).file(file).param("code","DEMO").param("overrides",RULES.replace("true","false")),null);
            assertTrue(report.path("fixes").isEmpty(),report.toString());
            var trial=ok(actor,multipart(path.replace("diagnose","trial")).file(file).param("code","DEMO").param("overrides",RULES),null);
            assertTrue(trial.path("error").asText().contains("非数字"));
        }
    }

    @Test void numericOnlyFixSupportsSignsCurrencyAndNonBreakingSpaces()throws Exception{
        db.update("UPDATE flow_template SET definition=? WHERE name='体检'",GROUP);
        for(String amount:List.of("¥ 1 200.50元","￥+ 1200.5","$1\u00a0200.50","€ 1200.5","£1200.50")){
            var file=new MockMultipartFile("source0","明细.csv","text/csv",
                    ("客户编号,总账科目,金额\nA,1,"+amount+"\nA,1,- 200.5\n").getBytes());
            var report=ok(actor,multipart(path).file(file).param("code","DEMO"),null);
            assertEquals(1,report.path("fixes").size());
            assertEquals("CLEAN_NUMBERS",report.at("/fixes/0/kind").asText());
            var trial=ok(actor,multipart(path.replace("diagnose","trial")).file(file)
                    .param("code","DEMO").param("overrides","{\"cleanNumbers\":true}"),null);
            assertEquals("1000",trial.at("/outputs/0/rows/0/values/2").asText());
        }
    }
}
