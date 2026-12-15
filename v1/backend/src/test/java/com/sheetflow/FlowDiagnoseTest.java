package com.sheetflow;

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
@org.springframework.test.context.TestPropertySource(properties="sheetflow.model.allow-private-network=true")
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

    private static final String SPLIT="""
        {"sources":[{"name":"申请","header":1},{"name":"登记","header":1}],
         "steps":[{"name":"完成","op":"filter","input":"申请","field":"状态","fn":"eq","constant":true,"arg":"是"},
                  {"name":"待办","op":"filter","input":"申请","field":"状态","fn":"ne","constant":true,"arg":"是"},
                  {"name":"有效登记","op":"filter","input":"登记","field":"状态","fn":"eq","constant":true,"arg":"是"},
                  {"name":"排序","op":"sort","input":"有效登记","field":"金额","fn":"asc"}],
         "outputs":[{"sheet":"结果","input":"申请"}],
         "bindings":[{"sheet":"结果","cell":"A1","input":"完成","field":"金额","mode":"sum"},
                     {"sheet":"结果","cell":"A2","input":"待办","field":"金额","mode":"sum"},
                     {"sheet":"结果","cell":"A3","input":"排序","field":"金额","mode":"first"},
                     {"sheet":"结果","cell":"A4","input":"有效登记","field":"金额","mode":"sum"}],
         "split":{"input":"申请","field":"编号","pattern":"{名称}_{分组}","keys":{"排序":"标识","有效登记":"标识"}}}
        """;
    private static final String PRIMARY="""
        编号,名称,状态,金额
        A001,甲方私密,是,350.10
        A001,甲方私密,否,149.90
        B002,乙方私密,否,800.00
        120930,丙方私密,是,765.43
        D004,丁方私密,是,50
        """;
    private static final String SECONDARY="""
        标识,状态,金额
        A001,是,500
        B002,否,300
        B002,否,500
        0000120930,是,765.43
        """;
    private void layout()throws Exception{
        try(var book=new XSSFWorkbook();var bytes=new ByteArrayOutputStream()){
            book.createSheet("结果").createRow(0).createCell(0).setCellValue("合计");
            book.write(bytes);
            db.update("UPDATE flow_template SET definition=?,layout_xlsx=? WHERE name='体检'",SPLIT,bytes.toByteArray());
        }
    }
    private JsonNode runSplit(String operation,String main,String ledger,String rules)throws Exception{
        return ok(actor,multipart(path.replace("diagnose",operation))
                .file(new MockMultipartFile("source0","私密清单.csv","text/csv",main.getBytes()))
                .file(new MockMultipartFile("source1","私密流水.csv","text/csv",ledger.getBytes()))
                .param("code","DEMO").param("overrides",rules),null);
    }
    @Test void branchCoverageAndDeduplicationRespectLineage()throws Exception{
        layout();
        var report=runSplit("diagnose",PRIMARY,SECONDARY,"{}");
        assertEquals("WARN",report.path("status").asText(),report.toString());
        assertEquals(2,report.path("issues").size());
        assertEquals("部分分组没有明细",report.at("/issues/0/title").asText());
        assertEquals("有效登记",report.at("/issues/0/location").asText());
        assertTrue(report.at("/issues/0/detail").asText().contains("同时影响下游「排序」"));
        assertEquals("跨表金额勾稽存在差异",report.at("/issues/1/title").asText());
        var overview=report.get("overview");
        assertEquals(1,overview.get("matchedGroups").asInt());
        assertEquals(1,overview.get("reconciledGroups").asInt());
        assertEquals("SOURCE",overview.at("/funnel/0/kind").asText());
        assertEquals("BRANCH",overview.at("/funnel/2/kind").asText());
        assertEquals("3 / 4 组有数据",overview.at("/funnel/2/note").asText());
        assertEquals("2 / 4 组有数据",overview.at("/funnel/3/note").asText());
        assertEquals(-2,overview.at("/funnel/4/delta").asInt());
    }
    @Test void exactReasonsAreLocalAndAlignmentIsOptIn()throws Exception{
        layout();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var request=new AtomicReference<JsonNode>();
        server.createContext("/api/chat",exchange->{
            request.set(json.readTree(exchange.getRequestBody()));
            String reply="""
                    {"status":"WARN","summary":"误报为 5 行，4 组中 3 组匹配。存在三种缺失原因。","issues":[
                     {"severity":"warn","title":"缺失","location":"分组","detail":"检查","suggestion":"先核实筛选条件。"},
                     {"severity":"warn","title":"差异","location":"分组","detail":"核对","suggestion":"按差额核对两侧。"}]}
                    """;
            byte[] response=json.writeValueAsBytes(Map.of("message",Map.of("content",reply)));
            exchange.sendResponseHeaders(200,response.length);
            try(var stream=exchange.getResponseBody()){stream.write(response);}
        });
        server.start();
        try{
            ok(actor,post("/api/models"),Map.of("provider","OLLAMA","modelName","匿名","name","匿名",
                    "baseUrl","http://127.0.0.1:"+server.getAddress().getPort()));
            var report=runSplit("diagnose",PRIMARY,SECONDARY,"{}");
            assertTrue(report.path("aiUsed").asBoolean(),report.toString());
            assertEquals("共 2 份文件、9 行，4 组中 1 组完整匹配，1 组金额勾稽一致。存在三种缺失原因。",report.get("summary").asText());
            var items=report.at("/issues/0/items");
            assertEquals(3,items.size());
            assertEquals("FILTERED_OUT",items.at("/0/category").asText());
            assertEquals("乙方私密_B002",items.at("/0/label").asText());
            assertEquals("原表「登记」有 2 行，在步骤「有效登记」被全部筛除",items.at("/0/detail").asText());
            assertEquals("KEY_FORMAT",items.at("/1/category").asText());
            assertEquals("120930",items.at("/1/key").asText());
            assertEquals("ABSENT_IN_SOURCE",items.at("/2/category").asText());
            assertEquals("原表 0 行",items.at("/2/metric").asText());
            assertEquals("先核实筛选条件。",report.at("/issues/0/suggestion").asText());
            assertEquals("NORMALIZE_KEYS",report.at("/fixes/0/kind").asText());
            assertEquals(4,report.at("/overview/groupCount").asInt());
            for(String secret:List.of("私密","申请","登记","排序","A001","B002","120930","D004","765.43","350.10",".csv",".xlsx"))
                assertFalse(request.get().toString().contains(secret),secret);
            assertEquals("EXCLUDE_GROUPS",report.at("/issues/0/action/kind").asText());
            assertEquals("B002",report.at("/issues/0/action/groupKeys/0").asText());
            assertEquals("EXCLUDE_GROUPS",report.at("/issues/1/action/kind").asText());
            var stats=json.readTree(request.get().at("/messages/1/content").asText());
            for(String secret:List.of("groupKeys","EXCLUDE_GROUPS","action","金额 800","结果!A4"))
                assertFalse(stats.toString().contains(secret));
            assertEquals(9,stats.get("sourceRows").asInt());
            assertEquals(1,stats.get("matchedGroups").asInt());
            assertEquals(1,stats.get("reconciledGroups").asInt());
            for(String k:List.of("filteredOut","formatMismatch","absentInSource"))
                assertEquals(1,stats.at("/findings/0/"+k).asInt());
            assertEquals(3,stats.at("/findings/1/affectedGroups").asInt());
        }finally{server.stop(0);}
        db.update("UPDATE ai_model_config SET enabled=FALSE");
        String align="{\"normalizeKeys\":true}";
        assertTrue(runSplit("trial",PRIMARY,SECONDARY,"{}").get("error").asText().contains("未列出"));
        var fixed=runSplit("diagnose",PRIMARY,SECONDARY,align);
        assertEquals(2,fixed.at("/overview/matchedGroups").asInt());
        assertEquals(2,fixed.at("/overview/reconciledGroups").asInt());
        assertFalse(fixed.toString().contains("KEY_FORMAT"));
        assertTrue(fixed.get("fixes").isEmpty());
        var trial=runSplit("trial",PRIMARY.replace("120930","00120930"),SECONDARY,align);
        assertEquals("丙方私密_00120930.xlsx",trial.at("/files/2/name").asText());
        assertEquals(1,trial.at("/files/2/counts/有效登记").asInt());
        assertFalse(trial.at("/files/2").has("sums"));
        assertThrows(IllegalArgumentException.class,()->com.sheetflow.excel.RuntimeOverrides.parse(
                json,"{\"normalizeKeys\":\"true\"}",null));
    }
    @Test void sumFamiliesReconcileExactlyAndRankByAbsoluteDifference()throws Exception{
        layout();
        String full="标识,状态,金额\nA001,是,500\nB002,是,800\n120930,是,765.43\nD004,是,50\n";
        var clean=runSplit("diagnose",PRIMARY,full,"{}");
        assertEquals("PASS",clean.get("status").asText(),clean.toString());
        assertEquals(4,clean.at("/overview/reconciledGroups").asInt());
        assertTrue(clean.at("/overview/highlights").toString().contains("全部一致"));
        var report=runSplit("diagnose",PRIMARY,full.replace("800","300").replace("500","500.001"),"{}");
        assertEquals(2,report.at("/overview/reconciledGroups").asInt());
        var issue=report.at("/issues/0");
        assertEquals("跨表金额勾稽存在差异",issue.path("title").asText());
        assertEquals("申请·金额（结果!A1、A2） ↔ 登记·金额（结果!A4）",issue.path("location").asText());
        assertTrue(issue.path("detail").asText().contains("500.001"));
        assertEquals("B002",issue.at("/items/0/key").asText());
        assertEquals("金额 800.00 vs 金额 300.00",issue.at("/items/0/detail").asText());
        assertEquals("差额 +500.00",issue.at("/items/0/metric").asText());
        assertEquals("差额 -0.001",issue.at("/items/1/metric").asText());
    }
    @Test void fullCountsAndRankingAreIndependentOfEvidenceLimit()throws Exception{
        layout();
        var main=new StringBuilder("编号,名称,状态,金额\n");
        for(int i=1;i<=65;i++)main.append("K"+i+",名称,是,"+i+"\n");
        var report=runSplit("diagnose",main.toString(),"标识,状态,金额\nK1,是,1\n","{}");
        assertEquals(65,report.at("/overview/groupCount").asInt());
        assertEquals(1,report.at("/overview/reconciledGroups").asInt());
        for(var issue:report.get("issues")){
            assertEquals(50,issue.get("items").size());
            assertEquals(64,issue.at("/action/groupKeys").size());
            assertTrue(issue.get("detail").asText().contains("64 / 65"));
        }
        assertEquals("K65",report.at("/issues/1/items/0/key").asText());
    }

    @Test void multipleSourcesCountEachMismatchedGroupOnlyOnce()throws Exception{
        layout();
        var plan=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(SPLIT);
        plan.withArray("sources").addObject().put("name","复核").put("header",1);
        plan.withArray("bindings").addObject().put("sheet","结果").put("cell","A5")
                .put("input","复核").put("field","金额").put("mode","sum");
        db.update("UPDATE flow_template SET definition=? WHERE name='体检'",plan.toString());
        var report=ok(actor,multipart(path)
                .file(new MockMultipartFile("source0","申请.csv","text/csv",PRIMARY.getBytes()))
                .file(new MockMultipartFile("source1","登记.csv","text/csv",
                        "标识,状态,金额\nA001,是,500\nB002,是,799\n120930,是,765.43\n".getBytes()))
                .file(new MockMultipartFile("source2","复核.csv","text/csv",
                        "编号,金额\nA001,500.00\nB002,750\nD004,50\n".getBytes())).param("code","DEMO"),null);
        assertEquals(2,report.at("/overview/matchedGroups").asInt(),report.toString());
        assertEquals(1,report.at("/overview/reconciledGroups").asInt());
        assertEquals("申请·金额（结果!A1、A2） ↔ 登记·金额（结果!A4）",report.at("/issues/2/location").asText());
        assertEquals("申请·金额（结果!A1、A2） ↔ 复核·金额（结果!A5）",report.at("/issues/3/location").asText());
    }

    @Test void traceThroughUnboundFilterAndRenamedKeyAfterAlignment()throws Exception{
        String plan="""
            {"sources":[{"name":"申请","header":1},{"name":"登记","header":1}],
             "steps":[{"name":"筛选有效行","op":"filter","input":"登记","field":"状态","fn":"eq","arg":"是","constant":true},
                      {"name":"重命名","op":"select","input":"筛选有效行","metrics":[{"field":"标识","as":"编号"}]}],
             "outputs":[{"sheet":"记录","input":"重命名"}],"split":{"input":"申请","field":"编号"}}
            """;
        db.update("UPDATE flow_template SET definition=? WHERE name='体检'",plan);
        String ledger="标识,状态,金额\n0000120930,否,10\nA001,是,5\n00B002,否,100\n";
        var report=runSplit("diagnose",PRIMARY,ledger,"{\"normalizeKeys\":true}");
        assertEquals("ABSENT_IN_SOURCE",report.at("/issues/0/items/0/category").asText());
        assertEquals("原表「登记」有 1 行，在步骤「筛选有效行」被全部筛除",report.at("/issues/0/items/1/detail").asText());
        assertTrue(report.at("/overview/reconciledGroups").isNull());
    }

    @Test void preciseFieldsAmountsAndPartialActionsFilterBothSidesWithoutSaving()throws Exception{
        String plan="""
            {"sources":[{"name":"底稿","header":1},{"name":"登记","header":1}],"steps":[],
             "outputs":[{"sheet":"结果","input":"底稿"}],
             "bindings":[{"sheet":"询证函","cell":"F10","input":"底稿","field":"应收账款余额","mode":"sum"},
                         {"sheet":"往来明细","cell":"E9","input":"登记","field":"总帐金额","mode":"sum"}],
             "split":{"input":"底稿","field":"SAP代码","pattern":"{分组}","keys":{"登记":"客户"}}}
            """;
        try(var book=new XSSFWorkbook();var bytes=new ByteArrayOutputStream()){
            book.createSheet("询证函").createRow(9).createCell(5);
            book.createSheet("往来明细").createRow(8).createCell(4);
            book.write(bytes);
            db.update("UPDATE flow_template SET definition=?,layout_xlsx=? WHERE name='体检'",plan,bytes.toByteArray());
        }
        String main="SAP代码,应收账款余额\nA,412350.39\nB,500\nC,40\n";
        String ledger="客户,总帐金额\nA,1000.01\nC,40\n";
        var report=runSplit("diagnose",main,ledger,"{}");
        var missing=report.at("/issues/0");
        assertTrue(missing.path("detail").asText().contains("按「SAP代码」↔「客户」匹配"),report.toString());
        assertEquals("EXCLUDE_GROUPS",missing.at("/action/kind").asText());
        assertEquals(List.of("B"),json.convertValue(missing.at("/action/groupKeys"),List.class));
        var issue=report.at("/issues/1");
        assertTrue(report.at("/overview/highlights").toString().contains("底稿「应收账款余额」(询证函!F10) vs 登记「总帐金额」(往来明细!E9)"));
        assertEquals("底稿·应收账款余额（询证函!F10） ↔ 登记·总帐金额（往来明细!E9）",issue.get("location").asText());
        assertEquals("共 2 / 3 个分组的「应收账款余额」合计与「总帐金额」合计不一致，累计绝对差额 411,850.38。",issue.get("detail").asText());
        assertEquals("应收账款余额 412,350.39 vs 总帐金额 1,000.01",issue.at("/items/0/detail").asText());
        assertEquals("差额 +411,350.38",issue.at("/items/0/metric").asText());
        assertEquals("EXCLUDE_GROUPS",issue.at("/action/kind").asText());
        String rules=json.writeValueAsString(Map.of("excludeGroups",issue.at("/action/groupKeys")));
        var preview=runSplit("trial",main,ledger,rules);
        assertEquals(1,preview.get("files").size());
        assertEquals("C",preview.at("/files/0/key").asText());
        var fixed=runSplit("diagnose",main,ledger,rules);
        assertEquals("PASS",fixed.path("status").asText());
        assertTrue(fixed.at("/overview/highlights").toString().contains("已手动排除 2 个分组"));
        assertEquals(1,fixed.at("/overview/reconciledGroups").asInt());
        var bytes=send(actor,multipart(path.replace("diagnose","export"))
                .file(new MockMultipartFile("source0","底稿.csv","text/csv",main.getBytes()))
                .file(new MockMultipartFile("source1","登记.csv","text/csv",ledger.getBytes()))
                .param("code","DEMO").param("overrides",rules),null)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try(var zip=new java.util.zip.ZipInputStream(new ByteArrayInputStream(bytes))){
            assertEquals("C.xlsx",zip.getNextEntry().getName());
            assertNull(zip.getNextEntry());
        }
        assertEquals(plan,db.queryForObject("SELECT definition FROM flow_template WHERE name='体检'",String.class));
        assertEquals(3,runSplit("trial",main,ledger,"{}").get("files").size());
    }

    @Test void exclusionsRespectNormalizedKeysAndNeverOfferAnEmptyBatch()throws Exception{
        layout();
        String rules="{\"normalizeKeys\":true,\"excludeGroups\":[\"000120930\",\"120930\",\"B002\",\"D004\"]}";
        var report=runSplit("diagnose",PRIMARY,SECONDARY,rules);
        assertEquals("PASS",report.get("status").asText());
        assertTrue(report.at("/overview/highlights").toString().contains("已手动排除 3 个分组"));
        assertEquals(1,runSplit("trial",PRIMARY,SECONDARY,rules).get("files").size());
        var all=runSplit("trial",PRIMARY,SECONDARY,rules.replace("B002","A001\",\"B002"));
        assertEquals("所有分组均已被排除，请清除排除规则后重试",all.get("error").asText());
        var none=runSplit("diagnose",PRIMARY,"标识,状态,金额\nA001,否,99\n","{}");
        assertEquals(2,none.get("issues").size());
        for(var issue:none.get("issues"))assertTrue(issue.get("action").isNull());
    }

    @Test void exportsAllEvidenceAsSortableNumbersWithoutAllocatingSerialsOrArchiving()throws Exception{
        layout();
        db.update("UPDATE flow_template SET definition=? WHERE name='体检'",SPLIT.replace("\"pattern\":","\"serialRule\":\"LETTER_NO\",\"pattern\":"));
        var main=new StringBuilder("编号,名称,状态,金额\n");
        for(int i=1;i<=65;i++)main.append("K"+i+",名称,是,"+i+"\n");
        var first=new MockMultipartFile("source0","主表.csv","text/csv",main.toString().getBytes());
        var second=new MockMultipartFile("source1","登记.csv","text/csv","标识,状态,金额\nK1,是,1\nK2,是,412350.39\n".getBytes());
        String serial="SELECT current_value FROM serial_rule WHERE code='LETTER_NO'";
        var before=db.queryForObject(serial,Long.class);
        var count=db.queryForObject("SELECT COUNT(*) FROM flow_run",Integer.class);
        send(actor,multipart(path+"/export").file(first).file(second).file("layout",new byte[]{1}).param("code","DEMO"),null)
                .andExpect(status().isBadRequest());
        var response=send(actor,multipart(path+"/export").file(first).file(second).param("code","DEMO")
                .param("overrides","{\"excludeGroups\":[\"K65\"]}"),null).andExpect(status().isOk()).andReturn().getResponse();
        assertEquals("体检核对清单_体检.xlsx",org.springframework.http.ContentDisposition.parse(response.getHeader("Content-Disposition")).getFilename());
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(response.getContentAsByteArray()))){
            assertEquals("体检概览",book.getSheetName(0));
            assertEquals("异常与差异明细",book.getSheetName(1));
            assertEquals(64,book.getSheetAt(0).getRow(1).getCell(4).getNumericCellValue());
            var sheet=book.getSheetAt(1);
            assertEquals(62+63,sheet.getLastRowNum());
            assertEquals("K64",sheet.getRow(62).getCell(2).getStringCellValue());
            assertEquals("K2",sheet.getRow(63).getCell(2).getStringCellValue());
            assertEquals("K3",sheet.getRow(125).getCell(2).getStringCellValue());
            for(int i=0;i<3;i++){
                assertEquals(List.of("左侧合计","右侧合计","差额").get(i),sheet.getRow(0).getCell(i+7).getStringCellValue());
                assertEquals(List.of(2.0,412350.39,-412348.39).get(i),sheet.getRow(63).getCell(i+7).getNumericCellValue());
            }
        }
        assertEquals(before,db.queryForObject(serial,Long.class));
        assertEquals(count,db.queryForObject("SELECT COUNT(*) FROM flow_run",Integer.class));
    }

    @Test void checklistPreservesExcelPrecisionAndSubCentDifferences()throws Exception{
        layout();
        String main="编号,名称,状态,金额\nK1,合成,是,1234567890123456.78\nK2,合成,是,1.000000001\n";
        String ledger="标识,状态,金额\nK1,是,10\nK2,是,1\n";
        var report=runSplit("diagnose",main,ledger,"{}");
        assertEquals("差额 +0.000000001",report.at("/issues/0/items/1/metric").asText());
        var bytes=send(actor,multipart(path+"/export")
                .file(new MockMultipartFile("source0","主表.csv","text/csv",main.getBytes()))
                .file(new MockMultipartFile("source1","流水.csv","text/csv",ledger.getBytes())).param("code","DEMO"),null)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(bytes))){
            var sheet=book.getSheetAt(1);
            assertEquals("1234567890123456.78",sheet.getRow(1).getCell(7).getStringCellValue());
            assertEquals(0.000000001,sheet.getRow(2).getCell(9).getNumericCellValue());
        }
    }
}
