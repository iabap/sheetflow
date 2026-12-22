package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.DesignProtocol.Invalid;
import com.sheetflow.excel.*;
import com.sheetflow.excel.FlowEngine.*;
import com.sun.net.httpserver.HttpServer;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DesignProtocolTest {
    private static final String HEAD="组,物料,工时,目标,备注\n";
    private static final String FIRST=HEAD+"东,K1,3,1,隐私客户甲\n东,K2,4,3,个人备注\n南,K3,2,2,记录\n";
    private static final String MORE=HEAD+"东,K2,5,3,记录二\n南,K4,0,1,记录三\n";
    private static final String POSTINGS="""
        单位,业务号,科目,类别,单号,日期,冲销,发生额,说明
        U1,K1,17,RV,V1,2026-03-01,,7,应收
        U1,K1,17,SA,V2,2026-03-01,,2,转入
        U1,K1,17,SA,V2,2026-03-01,,-2,转出
        U1,K2,17,RV,V3,2026-03-01,,5,应收
        """;
    private static final String GROUPS="对象,协议,批次\nU1,K1,P1\nU1,K3,P2\n";
    private static final String RECONCILE="""
        {"op":"reconcile","name":"归属明细","from":"S1","right":"S2","customer":"单位","contract":"业务号",
        "account":"科目","documentType":"类别","documentId":"单号","documentDate":"日期","reversal":"冲销",
        "amount":"发生额","label":"说明","matchCustomer":"对象","matchContract":"协议","group":"批次","as":"归属","policy":"matched"}
        """;
    private static final String HINTS="""
        [{"sheet":"登记","detailTargets":{"A2":"物料","B2":"工时"},"valueTargets":{"B3":"总工时"}}]
        """;
    private static final String FILTER="""
        {"op":"filter","name":"有效行","from":"S1","column":"工时","test":"gt","value":"2"}
        """.strip();
    private static final String SORT="""
        {"op":"sort","name":"工时排序","from":"有效行","column":"工时","order":"numDesc"}
        """.strip();
    private static final String INTENT="""
        {"version":1,"goal":"按工时降序导出","rules":["仅保留工时大于2的行"],"scope":"single","process":"subset","questions":[]}
        """;
    private static final String DIRECT="""
        {"version":1,"goal":"保留原始记录","rules":[],"scope":"single","process":"direct","questions":[]}
        """;
    private static final String EXPORT="""
        {"version":1,"outputs":[{"sheet":"排序结果","from":"工时排序"}]}
        """;
    private static final String MARKS="""
        [{"at":"P1!A2","from":"S1","column":"物料","mode":"rows"},
         {"at":"P1!B2","from":"S1","column":"工时","mode":"rows"},
         {"at":"P1!B3","from":"S1","column":"工时","mode":"sum"}]
        """;
    @TempDir Path root;
    final ObjectMapper json=new ObjectMapper();
    final AgentTools tools=new AgentTools(json,null);
    private AgentWorkspaceService.Workspace workspace(boolean layout,String... csv)throws IOException{
        var sources=new ArrayList<Source>();
        var outputs=new ArrayList<Output>();
        var files=new ArrayList<List<AgentWorkspaceService.Stored>>();
        for(int i=0;i<csv.length;i++){
            var name="来源"+(i+1);
            sources.add(new Source(name,"",1));
            outputs.add(new Output(name,name,List.of()));
            var path=Files.writeString(root.resolve(name+".csv"),csv[i]);
            files.add(List.of(new AgentWorkspaceService.Stored("秘密文件.csv",path)));
        }
        Path path=null;
        if(layout){
            path=root.resolve("layout.xlsx");
            try(var book=new XSSFWorkbook();var out=Files.newOutputStream(path)){
                var sheet=book.createSheet("登记");
                var title=sheet.createRow(0);
                title.createCell(0).setCellValue("物料");
                title.createCell(1).setCellValue("工时");
                var line=sheet.createRow(1);
                line.createCell(0);line.createCell(1);
                var total=sheet.createRow(2);
                total.createCell(0).setCellValue("总工时");
                total.createCell(1);
                total.createCell(2).setCellFormula("B3*2");
                book.write(out);
            }
        }
        var base=new Plan(sources,List.of(),outputs,"",List.of());
        return new AgentWorkspaceService.Workspace("session","actor","A",base,files,path,null,null,0,Instant.now(),Instant.now());
    }
    private DesignCompiler compiler(AgentWorkspaceService.Workspace ws)throws IOException{
        return new DesignCompiler(json,ws,ws.layout()==null?null:new FlowLayout(ws.layoutBytes()).structure(),json.readTree(HINTS),List.of());
    }
    private ObjectNode read(String text)throws Invalid{return DesignProtocol.parse(json,text);}
    private String steps(String... items){return "{\"version\":1,\"steps\":["+String.join(",",items)+"]}";}
    private String fill(String marks){return "{\"version\":1,\"outputs\":[],\"fills\":"+marks+"}";}
    private ObjectNode request(AgentWorkspaceService.Workspace ws)throws IOException{
        var req=json.createObjectNode();
        req.putArray("messages").addObject().put("role","user").put("content","按要求处理工时表");
        var state=req.putObject("state").put("imported",true).put("designVersion",1);
        state.set("plan",json.valueToTree(ws.basePlan()));
        if(ws.layout()!=null)state.set("layout",json.readTree(HINTS));
        return req;
    }
    private final List<JsonNode> formats=new ArrayList<>(),contexts=new ArrayList<>();
    // Only the provider reply is supplied. Use real profiling, compilation, trial, SSE and masking.
    private JsonNode run(AgentWorkspaceService.Workspace ws,ObjectNode req,String... replies)throws Exception{
        return run(ws,req,replies,null);
    }
    private JsonNode run(AgentWorkspaceService.Workspace ws,ObjectNode req,String[] replies,String firstDeliveryCsv)throws Exception{
        formats.clear();contexts.clear();
        var client=new ModelClient(json){
            @Override String structured(Model m,List<Map<String,String>> messages,JsonNode schema)throws IOException{
                assertTrue(formats.size()<replies.length,"意外调用模型");
                ReferenceComparatorTest.safe(messages.toString());
                contexts.add(json.readTree(messages.get(1).get("content")));
                // Simulate a value changing between the local compiler and the first full test_plan.
                if(firstDeliveryCsv!=null&&contexts.size()==3)Files.writeString(ws.sources().get(0).get(0).path(),firstDeliveryCsv);
                formats.add(schema);
                return replies[formats.size()-1];
            }
            @Override String chat(Model m,List<Map<String,String>> messages,boolean test){throw new AssertionError("不能回退到旧格式");}
            @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> defs){
                throw new AssertionError("不能调用旧模型流程");
            }
        };
        var events=new StringBuilder();
        new FlowAssistant(json,client,"本机测试",tools).stream(req,ws,events::append);
        ReferenceComparatorTest.safe(events.toString());
        assertEquals(replies.length,formats.size(),events.toString());
        for(String line:events.toString().split("\n"))if(line.startsWith("data: ")){
            var p=json.readTree(line.substring(6)).at("/snapshot/proposal");
            if(p.isObject()){
                assertEquals("本机测试",p.path("generatedBy").asText());
                return p;
            }
        }
        throw new AssertionError("No proposal");
    }
    @Test void missingProjectedOutputIsRecoveredByWorkNotByChangingTheOutput()throws Exception{
        var ws=workspace(false,FIRST);
        var incomplete="""
                {"op":"select","name":"清单","from":"S1","columns":[{"column":"物料"}]}
                """;
        var complete=incomplete.replace("物料\"}","物料\"},{\"column\":\"工时\"}");
        var deliver="""
                {"version":1,"outputs":[{"sheet":"明细","from":"清单","columns":[{"column":"工时"}]}]}
                """;
        var result=run(ws,request(ws),INTENT.replace("subset","rows"),steps(incomplete),deliver,steps(complete),deliver);
        assertEquals("工时",contexts.get(3).at("/deliveryIssue/missingColumn").asText());
        assertEquals("工时",result.at("/outputs/0/columns/0/field").asText(),result.toString());
    }
    @Test void failedDeliveryRevisesWorkOnceAndRefreshesTables()throws Exception{
        var ws=workspace(false,FIRST);
        var empty=steps(FILTER.replace("gt","eq").replace("2","999"),SORT);
        var result=run(ws,request(ws),INTENT,empty,EXPORT,steps(FILTER,SORT),EXPORT);
        assertEquals("propose",result.path("mode").asText(),result.toString());
        assertEquals("EMPTY_FILTER_0_ROWS",contexts.get(3).at("/deliveryIssue/errorCode").asText());
        assertEquals(contexts.get(1).get("intent"),contexts.get(3).get("intent"));
        assertEquals(0,contexts.get(2).at("/tables/工时排序/rows").asInt());
        assertEquals(2,contexts.get(4).at("/tables/工时排序/rows").asInt());
        assertTrue(result.at("/design/corrections").toString().contains("回退"));
        var failed=run(ws,request(ws),INTENT,empty,EXPORT,empty);
        assertTrue(failed.path("fallback").asBoolean(),failed.toString());
        assertTrue(failed.path("steps").isEmpty());
        assertEquals("来源1",failed.at("/outputs/0/input").asText());
        assertTrue(failed.path("reviewNotes").toString().contains("筛选"));
        assertTrue(tools.new Session(ws).execute("test_plan",failed.toString()).path("ok").asBoolean());
    }
    @Test void changedDeliveryFailureCanBacktrackTwice()throws Exception{
        var ws=workspace(false,FIRST);
        var empty=steps(FILTER.replace("gt","eq").replace("2","999"),SORT);
        var selected="""
                {"op":"select","name":"工时排序","from":"S1","columns":[{"column":"物料"}]}
                """;
        var output=EXPORT.replace("工时排序\"","工时排序\",\"columns\":[{\"column\":\"工时\"}]");
        var result=run(ws,request(ws),INTENT.replace("subset","rows"),empty,output,steps(selected),output,steps(FILTER,SORT),output);
        assertEquals("EMPTY_FILTER_0_ROWS",contexts.get(3).at("/deliveryIssue/errorCode").asText());
        assertEquals("FIELD_NOT_FOUND",contexts.get(5).at("/deliveryIssue/errorCode").asText());
        assertEquals("propose",result.path("mode").asText());
        assertFalse(result.has("fallback"));
        assertEquals(2,result.path("steps").size());
    }
    @Test void numericSortRepairReceivesOnlyCountsAtCompileAndAtDelivery()throws Exception{
        var wrong=SORT.replace("\"工时\"","\"备注\"");
        var ws=workspace(false,FIRST);
        var repaired=run(ws,request(ws),INTENT,steps(FILTER,wrong),"{\"version\":1,\"step\":"+SORT+"}",EXPORT);
        assertEquals("工时",repaired.at("/steps/1/field").asText(),repaired.toString());
        assertEquals("INVALID_NUMBER",contexts.get(2).path("errorCode").asText());
        assertEquals(2,contexts.get(2).at("/numberIssue/nonNumericRows").asInt());

        ws=workspace(false,FIRST.replace("隐私客户甲","1").replace("个人备注","2"));
        var revised=run(ws,request(ws),new String[]{INTENT,steps(FILTER,wrong),EXPORT,steps(FILTER,SORT),EXPORT},FIRST);
        var issue=contexts.get(3).path("deliveryIssue");
        assertEquals("INVALID_NUMBER",issue.path("errorCode").asText());
        assertEquals(2,issue.path("failedStep").asInt());
        assertEquals(2,issue.at("/numberIssue/nonNumericRows").asInt());
        assertEquals("工时",revised.at("/steps/1/field").asText(),revised.toString());
        assertEquals("propose",revised.path("mode").asText());
    }
    @Test void badSumRetriesOnlyFillsWhenWorkIsAbsentOrUnchanged()throws Exception{
        var ws=workspace(true,FIRST);
        for(boolean processed:List.of(false,true)){
            var marks=processed?MARKS.replace("S1","工时排序"):MARKS;
            var bad=read(fill(marks));
            ((ObjectNode)bad.at("/fills/2")).put("column","备注");
            var fix="{\"version\":1,\"fills\":"+marks+"}";
            var program=steps(FILTER,SORT);
            var proposal=processed?run(ws,request(ws),INTENT,program,bad.toString(),program,fix)
                    :run(ws,request(ws),DIRECT,bad.toString(),fix);
            var repair=contexts.get(contexts.size()-1);
            if(processed){
                assertEquals(repair.get("numberIssue"),contexts.get(3).at("/deliveryIssue/numberIssue"));
                assertEquals(2,proposal.path("steps").size());
            }
            assertEquals(2,repair.path("failedBinding").asInt());
            assertEquals(processed?2:3,repair.at("/numberIssue/nonNumericRows").asInt());
            assertFalse(formats.get(formats.size()-1).path("properties").has("outputs"));
            assertEquals("propose",proposal.path("mode").asText(),proposal.toString());
            assertEquals("工时",proposal.at("/bindings/2/field").asText());
            assertEquals("sum",proposal.at("/bindings/2/mode").asText());
            if(processed){
                var failed=run(ws,request(ws),INTENT,program,bad.toString(),program,bad.without("outputs").toString());
                assertTrue(failed.path("fallback").asBoolean(),failed.toString());
                assertEquals(2,failed.path("bindings").size());
                assertEquals(2,failed.path("steps").size());
                assertFalse(failed.has("trialError"));
                assertTrue(failed.path("reviewNotes").toString().contains("B3"));
                assertTrue(tools.new Session(ws).execute("test_plan",failed.toString()).path("ok").asBoolean());
            }
        }
    }
    @Test void modelOmissionOfAFailedSumIsStillReportedAsPartial()throws Exception{
        var ws=workspace(true,FIRST);
        var bad=read(fill(MARKS));
        ((ObjectNode)bad.at("/fills/2")).put("column","备注");
        ObjectNode partial=bad.deepCopy().without("outputs");
        partial.withArray("fills").remove(2);
        var result=run(ws,request(ws),DIRECT,bad.toString(),partial.toString());
        assertTrue(result.path("fallback").asBoolean(),result.toString());
        assertTrue(result.path("reviewNotes").toString().contains("B3"));
        assertEquals(2,result.path("bindings").size());
    }
    @Test void secondFillRepairIsAllowedWhenTheFailedColumnChanges()throws Exception{
        var ws=workspace(true,FIRST);
        var bad=read(fill(MARKS));
        ((ObjectNode)bad.at("/fills/2")).put("column","备注");
        var second=bad.deepCopy().without("outputs");
        ((ObjectNode)second.at("/fills/2")).put("column","物料");
        var result=run(ws,request(ws),DIRECT,bad.toString(),second.toString(),read(fill(MARKS)).without("outputs").toString());
        assertEquals("备注",contexts.get(2).at("/numberIssue/field").asText());
        assertEquals("物料",contexts.get(3).at("/numberIssue/field").asText());
        assertEquals("工时",result.at("/bindings/2/field").asText());
        assertFalse(result.path("fallback").asBoolean());
    }
    @Test void requiredUncleanSumIsExplicitlyDeferredWithoutChangingRowsOrRuntimeOptions()throws Exception{
        var ws=workspace(true,FIRST.replace("K1,3,","K1,￥3元,"));
        var req=request(ws);
        ((ObjectNode)req.at("/state/layout/0")).putObject("directives").put("B3","fill");
        var result=run(ws,req,DIRECT,fill(MARKS),read(fill(MARKS)).without("outputs").toString());
        ReferenceComparatorTest.safe(result.toString());
        assertEquals("propose",result.path("mode").asText(),result.toString());
        assertTrue(result.path("fallback").asBoolean());
        assertFalse(result.has("trialError")||result.has("overrides"));
        var notes=result.path("reviewNotes").toString();
        for(String text:List.of("用户指定位置","B3","暂未填入","数值格式清理"))assertTrue(notes.contains(text),notes);
        assertEquals(2,result.path("bindings").size());
        assertTrue(result.at("/design/unfilled").toString().contains("P1!B3"));
        var trial=tools.new Session(ws).execute("test_plan",result.toString());
        assertTrue(trial.path("ok").asBoolean(),trial.toString());
        assertEquals(3,trial.at("/stages/0/rowCount").asInt());
        assertFalse(tools.new Session(ws,req.at("/state/layout"),false,true).execute("test_plan",result.toString()).path("ok").asBoolean());
    }
    @Test void unrepairedNumericSortFallsBackToTestedSourceOutput()throws Exception{
        var ws=workspace(false,FIRST);
        var wrong=SORT.replace("\"工时\"","\"备注\"");
        var p=run(ws,request(ws),INTENT,steps(FILTER,wrong),"{\"version\":1,\"step\":"+wrong+"}");
        assertTrue(p.path("fallback").asBoolean(),p.toString());
        assertTrue(p.path("reviewNotes").toString().contains("第 2 步"));
        assertTrue(p.path("steps").isEmpty());
        var trial=tools.new Session(ws).execute("test_plan",p.toString());
        assertTrue(trial.path("ok").asBoolean());
        assertEquals(3,trial.at("/outputs/0/rowCount").asInt());
    }
    @Test void emptySplitHasALocalVerifiedOptInAndNeverChangesTheKey()throws Exception{
        var ws=workspace(true,"物料,工时,班组\nA,1,甲\nB,2,乙\n合计,3,\n");
        var req=request(ws);
        ((ObjectNode)req.get("state")).put("forcePropose",true);
        var response=run(ws,req,"""
            {"version":1,"goal":"按班组分文件","rules":[],"scope":"split","process":"direct","questions":[]}
            ""","""
            {"version":1,"outputs":[],"fills":%s,"split":{"from":"S1","by":"班组"}}
            """.formatted(MARKS));
        assertEquals("SPLIT_EMPTY",response.path("errorCode").asText(),response::toString);
        assertEquals(1,response.at("/splitIssue/blankRows").asInt());
        assertTrue(response.path("trialError").asText().contains("班组"));
        assertFalse(response.has("steps")||response.has("bindings")||response.path("design").has("groupingIssue"));
        assertFalse(response.path("trialError").asText().contains("SPLIT_")||response.get("design").toString().contains("split.keys"));
        assertTrue(response.path("splitAction").asText().contains("跳过 1 行"),response::toString);
        var suggestion=response.path("splitSuggestion");
        assertEquals("班组",suggestion.at("/split/field").asText());
        assertEquals("notEmpty",suggestion.at("/steps/0/fn").asText());
        assertEquals(suggestion.at("/steps/0/name"),suggestion.at("/split/input"));
        for(var binding:suggestion.path("bindings"))assertEquals(suggestion.at("/split/input"),binding.get("input"));
        var test=tools.new Session(ws,json.readTree(HINTS),false,true).execute("test_plan",suggestion.toString());
        assertEquals(2,test.at("/splitSummary/fileCount").asInt(),test::toString);
    }
    @Test void repairInstructionsAreNotUserMessages(){
        for(String raw:List.of("SPLIT_EMPTY: 不要将其他表的列名加入本表","SPLIT_KEYS: 请在 split.keys 中配置",
                "GROUP_INVALID_NUMBER: steps[0].metrics[1].field","INVALID_NUMBER: bindings[0] 求和列包含空值或非数字",
                "SUBTOTAL_COLUMNS: keys、match、field",
                "invalid_calc_arg: constant:true","SPLIT_UNMATCHED_GROUP: 核对 split.input")){
            var text=FlowAssistant.trialIssue(raw);
            assertFalse(text.matches("(?s).*[A-Za-z_].*")||text.contains("不要将")||text.isBlank(),text);
        }
    }
    @Test void documentedExampleExportsTheExactRowsTotalsAndFileNames()throws Exception{
        var ws=workspace(true,FIRST+"东,K5,1,1,不应导出\n");
        JsonNode example;
        try(var in=getClass().getResourceAsStream("/design-v1/work-hours.json")){
            example=json.readTree(Objects.requireNonNull(in));
        }
        var req=request(ws);
        ((ObjectNode)req.at("/messages/0")).set("content",example.get("request"));
        var p=run(ws,req,example.path("intent").toString(),example.path("work").toString(),example.path("delivery").toString());
        assertEquals("propose",p.path("mode").asText(),p.toString());
        assertEquals(3,p.at("/design/stages/0/rows").asInt());
        var plan=new Plan(ws.basePlan().sources(),Arrays.asList(json.treeToValue(p.get("steps"),Step[].class)),
                ws.basePlan().outputs(),"",Arrays.asList(json.treeToValue(p.get("bindings"),FlowLayout.Binding[].class)),
                json.treeToValue(p.get("split"),FlowBatch.Split.class));
        var engine=new FlowEngine();
        var preview=engine.run(plan,ws.inputs());
        assertNull(preview.error());
        var files=new FlowBatch(engine,plan,new FlowLayout(ws.layoutBytes()));
        assertEquals(2,files.size());
        assertEquals(List.of("东_登记.xlsx","南_登记.xlsx"),files.preview(preview,0).files().stream().map(FlowBatch.FileInfo::name).toList());
        for(int i=0;i<2;i++)try(var book=new XSSFWorkbook(new ByteArrayInputStream(files.workbook(i)))){
            var sheet=book.getSheet("登记");
            assertEquals(i==0?"K2":"K3",sheet.getRow(1).getCell(0).getStringCellValue());
            if(i==0)assertEquals("K1",sheet.getRow(2).getCell(0).getStringCellValue());
            var total=sheet.getRow(i==0?3:2);
            assertEquals(i==0?7:2,total.getCell(1).getNumericCellValue());
            assertEquals(i==0?"B4*2":"B3*2",total.getCell(2).getCellFormula());
        }
    }
    @Test void registryExecutesAllOperationsAndBranchesOnUnrelatedInputs()throws Exception{
        var ws=workspace(false,FIRST,MORE,"代码,别名\nK1,圆环\nK2,灯泡\nK3,绳子\n",POSTINGS,GROUPS);
        var c=compiler(ws);
        var program=read("""
            {"version":1,"steps":[
            {"op":"append","name":"合并","from":"S1","right":"S2"},
            {"op":"filter","name":"有效","from":"合并","column":"工时","test":"gt","value":"0"},
            {"op":"sort","name":"排序","from":"有效","column":"工时","order":"numDesc"},
            {"op":"dedup","name":"每种最大","from":"排序","by":["物料"],"keep":"first"},
            {"op":"join","name":"取名","from":"每种最大","right":"S3","on":[{"left":"物料","right":"代码"}],"relation":"manyToOne"},
            {"op":"calc","name":"求差","from":"取名","column":"工时","operator":"sub","otherColumn":"目标","as":"差额"},
            {"op":"classify","name":"分档","from":"求差","column":"差额","test":"gt","value":"0","as":"档位","yes":"高","no":"低"},
            {"op":"formula","name":"换算","from":"分档","expression":"[工时]*2","as":"折算"},
            {"op":"group","name":"合计","from":"换算","by":["组"],"measures":[{"column":"折算","aggregate":"sum","as":"合计工时"}]},
            {"op":"select","name":"清单","from":"合计","columns":[{"column":"组","as":"区域"},{"column":"合计工时"}]},
            {"op":"subtotal","name":"带小计","from":"换算","by":["组"],"amounts":["工时"],"label":"备注"},
            {"op":"ffill","name":"填充","from":"S1","by":["S1.组"],"anchor":"S1.物料"},
            {"op":"pivot","name":"矩阵","from":"填充","by":["组"],"pivotColumn":"填充.物料","valueColumn":"工时","aggregate":"sum","prefix":"工时"},
            {"op":"unpivot","name":"长表","from":"矩阵","by":["组"],"columns":["矩阵.工时_K1","工时_K2"],"attributeName":"项目","valueName":"小时","keepBlank":true},
            {"op":"ledger","name":"流水","from":"换算","by":["组"],"amount":"工时","label":"备注"}]}
            """);
        program.withArray("steps").add(read(RECONCILE).put("from","S4").put("right","S5"));
        var vocabulary=new HashSet<String>();
        for(var step:program.path("steps"))vocabulary.add(step.path("op").asText());
        assertEquals(Set.copyOf(DesignProtocol.operations()),vocabulary);
        var work=c.work(program,DesignProtocol.operations());
        assertEquals(16,work.counts().size());
        assertEquals(4,work.tables().get("长表").count());
        assertEquals(List.of("组","项目","小时"),work.tables().get("长表").fields());
        assertTrue(DesignProtocol.operations("rows").contains("ffill"));
        assertFalse(DesignProtocol.operations("rows").contains("pivot"));
        assertEquals(1,work.tables().get("归属明细").count());
        assertEquals(5,work.tables().get("合并").count());
        assertEquals(4,work.tables().get("有效").count());
        assertEquals(3,work.tables().get("取名").count());
        assertEquals(5,work.tables().get("带小计").count());
        assertEquals(5,work.tables().get("流水").count());
        assertEquals(List.of("区域","合计工时"),work.tables().get("清单").fields());
        ReferenceComparatorTest.safe(c.tableCatalog(work).toString());
        var patch=c.delivery(work,read("""
            {"version":1,"outputs":[{"sheet":"总览","from":"清单"},{"sheet":"分组","from":"带小计"},{"sheet":"变动","from":"流水"},{"sheet":"归属","from":"归属明细"},{"sheet":"展开结果","from":"长表"}]}
            """),false);
        var engine=new FlowEngine();
        var plan=ws.basePlan();
        var out=new Plan(plan.sources(),Arrays.asList(json.treeToValue(patch.get("steps"),Step[].class)),
                Arrays.asList(json.treeToValue(patch.get("outputs"),Output[].class)),"",List.of());
        var trial=engine.run(out,ws.inputs());
        assertNull(trial.error());
        assertEquals(List.of("东","16"),trial.outputs().get(0).rows().get(0).values());
        assertEquals(List.of("南","4"),trial.outputs().get(0).rows().get(1).values());
        assertEquals("灯泡",trial.outputs().get(1).rows().get(0).values().get(5));
        assertEquals("高",trial.outputs().get(1).rows().get(0).values().get(7));
    }
    @Test void importedDesignResolvesEachSideAndChecksTheActualReconciliation()throws Exception{
        var ws=workspace(false,POSTINGS,GROUPS);
        var req=request(ws);
        ((ObjectNode)req.at("/messages/0")).put("content","按单位清理流水，按协议匹配批次，整批没匹配才保留该单位全部有效流水");
        var intent=read(DIRECT).put("goal","按协议分配流水").put("process","reshape");
        String assignment=RECONCILE.replace("matched","fallback").replace("业务号","S1.业务 号").replace("协议","S2.协 议");
        var p=run(ws,req,intent.toString(),steps(assignment),EXPORT.replace("工时排序","归属明细"));
        assertEquals("propose",p.path("mode").asText(),p.toString());
        assertEquals("reconcile",p.at("/steps/0/op").asText());
        assertEquals("fallback",p.at("/steps/0/fn").asText());
        assertEquals(json.valueToTree(List.of("单位","业务号","科目","类别","单号","日期","冲销")),p.at("/steps/0/keys"));
        assertEquals(json.valueToTree(List.of("对象","协议","批次")),p.at("/steps/0/match"));
        assertEquals(3,p.at("/design/stages/0/rows").asInt());
        var c=compiler(ws);
        var bad=read(steps(RECONCILE.replace("协议","业务号")));
        var missing=assertThrows(DesignFields.Missing.class,()->c.work(bad,DesignProtocol.operations("reshape")));
        assertEquals("S2",missing.input);
        assertEquals(List.of("对象","协议","批次"),missing.columns);
        assertThrows(Invalid.class,()->c.work(read(steps(RECONCILE)),DesignProtocol.operations("rows")));
        assertThrows(Invalid.class,()->c.work(read(steps(RECONCILE.replace("matched","other"))),DesignProtocol.operations()));
    }
    @Test void strictLanguageRejectsExtraKeysTypesReferencesAndConflictingOperands()throws Exception{
        var c=compiler(workspace(false,FIRST));
        for(String invalid:List.of("null","{\"version\":1,\"version\":1}","{} {}","{\"steps\":[]} trailing","[{}]"))
            assertThrows(Invalid.class,()->read(invalid));
        for(String program:List.of(steps(FILTER).replace("version\":1","version\":2"),
                steps(FILTER).replace("\"2\"","2"),steps(FILTER).replace("\"2\"","null"),
                steps(FILTER).replace("filter","untrusted"),steps(FILTER).replace("filter"," filter "),
                steps(FILTER).replace("\"name\"","\"extra\":1,\"name\""),
                steps(FILTER).replace("\"value\"","\"otherColumn\":\"目标\",\"value\""),
                steps(FILTER).replace("\"value\":\"2\"","\"otherColumn\":\"不存在\""),
                steps(FILTER).replace("\"gt\"","\"empty\""),steps(FILTER,FILTER),
                steps(FILTER.replace("S1","有效行")),steps(SORT,FILTER),steps())){
            assertThrows(Invalid.class,()->c.work(read(program),DesignProtocol.operations()),program);
        }
    }
    @Test void processingRangeLimitsBothTheProviderAndLocalInterpreter()throws Exception{
        var c=compiler(workspace(false,FIRST,MORE));
        var group=read(steps("""
            {"op":"group","name":"分组","from":"S1","by":["物料"],"measures":[{"column":"工时","aggregate":"sum"}]}
            """));
        var join=read(steps("""
            {"op":"join","name":"展开","from":"S1","right":"S2","on":[{"left":"组","right":"组"}],"relation":"manyToMany"}
            """));
        for(var scope:List.of("rows","subset")){
            var allowed=DesignProtocol.operations(scope);
            var signature=DesignProtocol.signature(DesignProtocol.work(allowed));
            assertFalse(signature.contains("op:group"));
            assertFalse(signature.contains("manyToMany"));
            assertThrows(Invalid.class,()->c.work(group,allowed));
            assertThrows(Invalid.class,()->c.work(join,allowed));
        }
        var work=c.work(read(steps(FILTER,SORT)),DesignProtocol.operations("subset"));
        assertThrows(Invalid.class,()->c.delivery(work,read(EXPORT.replace("工时排序","有效行")),false));
        assertThrows(Invalid.class,()->c.delivery(work,read(EXPORT.replace("工时排序","S1")),false));
        assertThrows(Invalid.class,()->c.delivery(work,read(EXPORT.replace("工时排序","不存在")),false));
    }
    @Test void protectsExistingCellsAndRowBoundariesEvenWithCorrectJson()throws Exception{
        var ws=workspace(true,FIRST,MORE);
        var c=compiler(ws);
        var work=c.work(read("{}"),List.of());
        var first=c.delivery(work,read(fill(MARKS)),false);
        assertEquals("登记",first.at("/bindings/0/sheet").asText());
        assertEquals("来源1",first.at("/bindings/0/input").asText());
        for(String target:List.of("P1!A1","P1!C3","P4!A2","P1!B2","P1!A999")){
            var e=assertThrows(Invalid.class,()->c.delivery(work,read(fill(MARKS.replace("P1!A2",target))),false));
            assertTrue(e.path.contains("fills"));
        }
        var mixed=read(fill(MARKS));
        ((ObjectNode)mixed.at("/fills/1")).put("from","S2");
        assertThrows(Invalid.class,()->c.delivery(work,mixed,false));
        var duplicate=read(fill(MARKS.replace("物料","工时")));
        assertThrows(Invalid.class,()->c.delivery(work,duplicate,false));
        var absent=read(fill(MARKS));
        absent.putObject("split").put("from","S1").put("by","不在表里");
        assertThrows(Invalid.class,()->c.delivery(work,absent,true));
        var locked=json.readTree(HINTS);
        ((ObjectNode)locked.path(0)).putObject("directives").put("A2","fill").put("B2","keep");
        var required=new DesignCompiler(json,ws,new FlowLayout(ws.layoutBytes()).structure(),locked,List.of("用时"));
        var requested=read(fill(MARKS));
        assertThrows(Invalid.class,()->required.delivery(work,requested,false));
        requested.withArray("outputs").addObject().put("from","S1").put("sheet","用时");
        assertThrows(Invalid.class,()->required.delivery(work,requested,false));
        requested.withArray("fills").remove(1);
        assertEquals(2,required.delivery(work,requested,false).path("bindings").size());
        requested.withArray("fills").remove(0);
        assertThrows(Invalid.class,()->required.delivery(work,requested,false));
    }
    @Test void thirdStepUsesTheRealInputAndKeepsConstantsAliasesAndOtherBranchesIntact()throws Exception{
        var ws=workspace(false,"业务号,入帐金额,计划数\nD,2,1\nB,4,1\n","货号,入账金额\nK1,5\n");
        var c=compiler(ws);
        var program=read("""
            {"version":1,"steps":[
              {"op":"filter","name":"筛选","from":"S1","column":"S1.业务号","test":"ne","value":"入账金额"},
              {"op":"group","name":"汇总","from":"筛选","by":["业 务号"],"measures":[{"column":"入账金额","aggregate":"sum"},{"column":"计划数","aggregate":"max"}]},
              {"op":"calc","name":"差额表","from":"汇总","column":"入账金额","otherColumn":"计划 数","operator":"sub","as":"入账差"},
              {"op":"formula","name":"换算","from":"差额表","expression":"[入 账金额]+[入账差]","as":"测算"}]}
            """);
        var work=c.work(program,DesignProtocol.operations());
        assertEquals("入账金额",program.at("/steps/2/column").asText());
        assertEquals("入账金额",work.steps().at("/0/arg").asText());
        assertEquals("入帐金额",work.instructions().at("/2/column").asText());
        assertEquals("入帐金额",work.steps().at("/2/field").asText());
        assertEquals("计划数",work.steps().at("/2/arg").asText());
        assertEquals("[入帐金额]+[入账差]",work.steps().at("/3/arg").asText());
        assertEquals(2,work.tables().get("换算").count());
        var patch=c.delivery(work,read("""
            {"version":1,"outputs":[{"sheet":"结果","from":"换算","columns":[{"column":"入账金额","as":"入账金额"}]}],
             "split":{"from":"换算","by":"业 务号"}}
            """),true);
        assertEquals("入帐金额",patch.at("/outputs/0/columns/0/field").asText());
        assertEquals("入账金额",patch.at("/outputs/0/columns/0/as").asText());
        assertEquals("业务号",patch.at("/split/field").asText());
        var wrong=assertThrows(DesignFields.Missing.class,()->c.work(read(steps(
                FILTER.replace("工时","S2.入账金额"))),DesignProtocol.operations()));
        assertEquals("S1",wrong.input);
        assertEquals(List.of("业务号","入帐金额","计划数"),wrong.columns);
        var ambiguous=new DesignFields.Input("S1","来源1",List.of("入帐金额","入账金额"));
        assertThrows(DesignFields.Missing.class,()->ambiguous.resolve("入 账金额","$.column"));
        assertEquals("入账金额",ambiguous.resolve("入账金额","$.column"));
    }
    @Test void thirdStepCannotReintroduceFieldsRemovedByAGroup()throws Exception{
        var ws=workspace(false,FIRST);
        String group="""
            {"op":"group","name":"分组","from":"有效行","by":["组"],"measures":[{"column":"工时","aggregate":"sum","as":"合计"}]}
            """;
        String bad=SORT.replace("有效行","分组");
        var p=run(ws,request(ws),INTENT.replace("subset","reshape"),steps(FILTER,group,bad),
                "{\"version\":1,\"step\":"+bad+"}");
        assertTrue(p.path("fallback").asBoolean(),p.toString());
        var issue=p.path("reviewNotes").toString();
        assertTrue(issue.contains("第 3 步")&&issue.contains("引用列不存在"),issue);
        assertFalse(issue.contains("steps["));
        assertTrue(p.path("steps").isEmpty());
        assertEquals("来源1",p.at("/outputs/0/input").asText());
        var actual=contexts.get(2).path("actualInput");
        assertEquals("分组",actual.path("from").asText());
        assertEquals("工时",actual.path("missingColumn").asText());
        assertEquals(List.of("组","合计"),json.convertValue(actual.path("columns"),List.class));
        assertFalse(actual.toString().contains("隐私客户甲"));
    }
    @Test void independentSourceCalculationsPreserveRowsAndRejectJoins()throws Exception{
        var ws=workspace(false,FIRST,MORE);
        var program="""
            {"version":1,"tables":[{"from":"S1","conditions":[
              {"when":"组","test":"in","values":["东"],"take":"工 时","as":"东区"}]}]}
            """;
        var p=run(ws,request(ws),INTENT.replace("subset","各表独立按条件分列或分类合计"),program,EXPORT.replace("工时排序","S1 · 条件列 1"));
        assertEquals("independent",p.at("/design/process").asText());
        assertEquals(3,p.at("/design/stages/0/rows").asInt());
        assertEquals("IF(EXACT([组]&\"\",\"东\"),[工时],0)",p.at("/steps/0/arg").asText());
        assertFalse(DesignProtocol.signature(formats.get(1)).contains("op:join"));
        var plan=new Plan(ws.basePlan().sources(),Arrays.asList(json.treeToValue(p.get("steps"),Step[].class)),
                Arrays.asList(json.treeToValue(p.get("outputs"),Output[].class)),"",List.of());
        var out=new FlowEngine().run(plan,ws.inputs()).outputs().get(0);
        assertEquals(List.of("3","4","0"),out.rows().stream().map(r->r.values().get(5)).toList());
    }
    @Test void repairsOnlyAbsentMappingsAndPreservesAlreadyChosenSplitAndFilename()throws Exception{
        var ws=workspace(false,"批号,类别\nA,甲\nB,乙\n","编号,物料\nA,K1\nB,K3\n","代号,工时\nA,3\nB,4\n");
        var req=request(ws);
        ((ObjectNode)req.at("/messages/0")).put("content","按批号分文件，对应编号和代号，三张表都保留");
        String intent=DIRECT.replace("single","split");
        String spec="""
            {"version":1,"outputs":[{"sheet":"批次","from":"S1"},{"sheet":"物料清单","from":"S2"},{"sheet":"工时表","from":"S3"}],
             "split":{"from":"S1","by":"批号","keys":[{"from":"S2","by":"编号"}],"pattern":"明细_{分组}"}}
            """;
        String fixed="""
            {"version":1,"keys":{"S3":"代号"}}
            """;
        var result=run(ws,req,intent,spec,fixed);
        assertEquals("propose",result.path("mode").asText(),result.toString());
        assertEquals("批号",result.at("/split/field").asText());
        assertEquals("明细_{分组}",result.at("/split/pattern").asText());
        assertEquals("编号",result.at("/split/keys/来源2").asText());
        assertEquals("代号",result.at("/split/keys/来源3").asText());
        assertEquals(1,formats.get(2).at("/properties/keys/properties").size());
        assertEquals("S3",contexts.get(2).at("/missing/0").asText());
        assertFalse(contexts.get(2).has("previous"));
        for(String rejected:List.of(fixed.replace("代号",""),fixed.replace("代号","编号"),fixed.replace("S3","S2"))){
            var failed=run(ws,req,intent,spec,rejected);
            assertTrue(failed.path("trialError").asText().contains("S3"));
            assertFalse(failed.has("split"));
        }
    }
    @Test void independentBindingsAndSplitKeysAreCarriedThroughToTheActualWorkbook()throws Exception{
        var ws=workspace(true,"批号,类别,用量\nD,A,3\nD,a,5\nB,A,4\n,,12\n",
                "编号,物料\nD,K1\nD,K2\nB,K3\n,合计\n");
        var plan="""
              {"version":1,"group":"K1","tables":[
               {"from":"S1","conditions":[{"when":"类别","test":"in","values":["A","B"],"take":"用量","as":"工时","at":["P1!B3"]}]},
               {"from":"S2","conditions":[]}]}
              """;
        var cells="""
            {"version":1,"fills":{"P1!A2":{"mode":"rows","from":"S2","column":"物料"},"P1!B2":{"mode":"keep"}}}
            """;
        var intent=INTENT.replace("subset","independent").replace("single","split");
        var p=run(ws,request(ws),intent,plan,cells);
        assertEquals("propose",p.path("mode").asText(),p.toString());
        assertEquals("批号",p.at("/split/field").asText());
        assertEquals("编号",p.path("split").path("keys").elements().next().asText());
        assertFalse(contexts.get(2).path("targets").has("P1!B3"));
        assertEquals(2,p.path("bindings").size());
        assertEquals(3,p.at("/design/stages/2/rows").asInt());
        assertTrue(p.path("reviewNotes").toString().contains("分组键为空"));
        var executable=new Plan(ws.basePlan().sources(),Arrays.asList(json.treeToValue(p.get("steps"),Step[].class)),
                ws.basePlan().outputs(),"",Arrays.asList(json.treeToValue(p.get("bindings"),FlowLayout.Binding[].class)),
                json.treeToValue(p.get("split"),FlowBatch.Split.class));
        var engine=new FlowEngine();
        assertNull(engine.run(executable,ws.inputs()).error());
        var batch=new FlowBatch(engine,executable,new FlowLayout(ws.layoutBytes()));
        assertEquals(2,batch.size());
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(batch.workbook(0)))){
            assertEquals("K2",book.getSheetAt(0).getRow(2).getCell(0).getStringCellValue());
            assertEquals(3,book.getSheetAt(0).getRow(3).getCell(1).getNumericCellValue());
        }
    }
    @Test void columnRepairCannotChangeFilterOrTamperWithTheExpression()throws Exception{
        var ws=workspace(false,FIRST);
        var p=run(ws,request(ws),INTENT,steps(FILTER.replace("工时","无效列")),
                "{\"version\":1,\"step\":"+FILTER.replace("gt","lt")+"}");
        assertTrue(p.path("trialError").asText().contains("已拦截"),p.toString());
        var m=new DesignFields.Missing("$.steps[0].expression","S1","X",List.of("Y"));
        var before=read("{\"expression\":\"[X]+1\"}");
        assertTrue(m.onlyReference(before,read("{\"expression\":\"[Y]+1\"}")));
        assertFalse(m.onlyReference(before,read("{\"expression\":\"[Y]+100\"}")));
    }
    @Test void typedColumnRepairOnlyChoosesFromTheActiveTableAndRestoresDecision()throws Exception{
        var ws=workspace(true,"类别编码,工时,物料\n01,2,甲\n1,3,乙\n");
        var intent=INTENT.replace("subset","independent");
        var branch="""
            {"version":1,"tables":[{"from":"S1","conditions":[
              {"when":"类别编码","test":"in","values":["01"],"take":"总工时","as":"分类用时","at":["P1!B3"]}]}]}
            """;
        var mapping="""
            {"version":1,"fills":{"P1!A2":{"mode":"rows","from":"S1","column":"物料"},"P1!B2":{"mode":"rows","from":"S1","column":"工时"}}}
            """;
        var p=run(ws,request(ws),intent,branch,"{\"version\":1,\"column\":\"工时\"}",mapping);
        assertEquals("propose",p.path("mode").asText(),p.toString());
        assertEquals("take",contexts.get(2).path("property").asText());
        assertEquals(List.of("类别编码","工时","物料"),json.convertValue(formats.get(2).at("/properties/column/enum"),List.class));
        assertTrue(p.path("reviewNotes").toString().contains("取自「工时」"));
        var req=request(ws);
        ((ObjectNode)req.get("state")).put("forcePropose",true).putObject("decisions").put("supplement","")
                .putArray("items").addObject().put("question","哪种工时？").put("answer","类别编码为 01 的合计工时");
        var corrected=read(branch.replace("总工时","工时"));
        ((ArrayNode)corrected.at("/tables/0/conditions")).removeAll();
        var reply=read(branch.replace("总工时","工时"));
        var rules=json.createObjectNode().put("version",1);
        rules.set("conditions",reply.at("/tables/0/conditions"));
        var result=run(ws,req,intent,corrected.toString(),rules.toString(),mapping);
        assertEquals("propose",result.path("mode").asText(),result.toString());
        assertEquals("类别编码",contexts.get(2).at("/mentioned/0").asText());
        assertEquals(p.get("bindings"),result.get("bindings"));
        assertEquals(p.get("steps"),result.get("steps"));
    }
    @Test void fixesOnlyTheBadSecondInstructionThenUsesMeasuredColumns()throws Exception{
        var ws=workspace(false,FIRST);
        var p=run(ws,request(ws),INTENT,steps(FILTER,SORT.replace("\"工时\"","\"缺列\"")),
                "{\"version\":1,\"step\":"+SORT+"}",EXPORT);
        assertEquals("propose",p.path("mode").asText(),p.toString());
        assertTrue(formats.get(2).at("/properties/step").isObject());
        assertFalse(formats.get(2).path("properties").has("steps"));
        assertEquals(SORT,contexts.get(2).get("failedStep").toString().replace("缺列","工时"));
        assertEquals("第 2 步",p.at("/design/corrections/0").asText());
        assertEquals(2,p.at("/design/stages/1/rows").asInt());
        assertEquals("gt",p.at("/steps/0/fn").asText());
        assertEquals("2",p.at("/steps/0/arg").asText());
        assertEquals("numDesc",p.at("/steps/1/fn").asText());
        assertEquals("有效行",p.at("/steps/1/input").asText());
        assertEquals("工时排序",p.at("/outputs/0/input").asText());
        assertEquals(2,contexts.get(3).at("/tables/工时排序/rows").asInt());
        assertEquals("工时",contexts.get(3).at("/tables/工时排序/columns/2").asText());
        assertEquals(FILTER,contexts.get(3).at("/processing/0").toString());
        assertFalse(contexts.get(3).has("evidence"));
        var plan=new Plan(ws.basePlan().sources(),Arrays.asList(json.treeToValue(p.get("steps"),Step[].class)),
                Arrays.asList(json.treeToValue(p.get("outputs"),Output[].class)),"",List.of());
        var out=new FlowEngine().run(plan,ws.inputs()).outputs().get(0);
        assertEquals(List.of("4","3"),out.rows().stream().map(r->r.values().get(2)).toList());
    }
    @Test void sixthOperationCanBeRepairedWithoutRepeatingOrReplacingTheFirstFive()throws Exception{
        var ws=workspace(false,FIRST);
        String sixth=SORT.replace("有效行","中间4");
        String bad=sixth.replace("\"sort\"","\"invented\"");
        var chain=steps(FILTER,SORT.replace("工时排序","中间1"),SORT.replace("工时排序","中间2").replace("有效行","中间1"),
                SORT.replace("工时排序","中间3").replace("有效行","中间2"),SORT.replace("工时排序","中间4").replace("有效行","中间3"),bad);
        var p=run(ws,request(ws),INTENT,chain,steps(sixth.replace("\"op\":\"sort\"","\"operation\":\"order_by\"")),EXPORT);
        assertEquals("propose",p.path("mode").asText(),p.toString());
        assertEquals(json.valueToTree(List.of("filter","sort")),contexts.get(2).get("allowedOps"));
        assertEquals(6,p.get("steps").size());
        assertEquals("第 6 步",p.at("/design/corrections/0").asText());
        assertEquals("中间4",p.at("/steps/5/input").asText());
        assertEquals("2",p.at("/steps/0/arg").asText());
        for(var invalid:List.of(steps(bad),steps(FILTER,sixth),sixth.replace("工时排序","新名字"))){
            var failed=run(ws,request(ws),INTENT,chain,invalid);
            assertEquals("DESIGN_INVALID",failed.path("errorCode").asText());
            assertTrue(failed.path("trialError").asText().contains("第 6 步"));
            assertEquals("error",failed.at("/design/skills/3/status").asText());
            assertFalse(failed.has("steps"));
        }
    }
    @Test void conditionalTotalsCompileIntoOrdinaryFormulasAndGroupOnlyWhenAllowed()throws Exception{
        var ws=workspace(false,FIRST);
        String macro="""
                {"operation":"conditional_sum","name":"分类工时","from":"S1","group_by":["组"],"rules":[
                    {"when":{"物料":"K1"},"sum":"工时","as":"甲类工时"},
                    {"when":{"column":"物料","test":"in","values":["K2"]},"sum":"工时","as":"乙类工时"}]}
                """;
        var p=run(ws,request(ws),INTENT.replace("subset","reshape"),steps(macro),EXPORT.replace("工时排序","分类工时"));
        assertEquals("propose",p.path("mode").asText(),p.toString());
        assertEquals(3,p.get("steps").size());
        var plan=new Plan(ws.basePlan().sources(),Arrays.asList(json.treeToValue(p.get("steps"),Step[].class)),
                Arrays.asList(json.treeToValue(p.get("outputs"),Output[].class)),"",List.of());
        var rows=new FlowEngine().run(plan,ws.inputs()).outputs().get(0).rows();
        assertEquals(List.of("东","3","4"),rows.get(0).values());
        assertEquals(List.of("南","0","0"),rows.get(1).values());
        assertEquals("DESIGN_INVALID",run(ws,request(ws),INTENT,steps(macro),steps(macro)).path("errorCode").asText());
        var bad=read(steps(macro.replace("\"test\":\"in\"","\"test\":\"empty\"")));
        assertThrows(Invalid.class,()->ExcelProgram.expand(bad,DesignProtocol.operations()));
    }
    @Test void asksAboutObservedGroupingConflictOnUnrelatedFiles()throws Exception{
        var ws=workspace(true,"档案号,编号,物料,工时\nQ1,A,K1,3\nQ2,A,K2,4\nQ3,B,K3,2\n","代号,备注\nA,x\nB,y\n");
        var req=request(ws);
        ((ObjectNode)req.at("/messages/0")).put("content","按组生成 3 份文件");
        var card=run(ws,req,DIRECT.replace("single","split"));
        assertEquals("clarify",card.path("mode").asText(),card.toString());
        assertEquals(3,card.at("/design/skills").size());
        assertEquals("按「档案号」分组（3 组）",card.at("/questions/0/options/0").asText());
        assertEquals("按「编号」分组（2 组）",card.at("/questions/0/options/1").asText());
        assertEquals(card.at("/questions/0/options/2"),card.at("/questions/0/recommendedOption"));
        assertTrue(card.at("/questions/0/reason").asText().contains("多列 1 行"));
        assertTrue(card.path("steps").isEmpty()&&card.path("bindings").isEmpty());
        assertTrue(card.at("/questions/0/localEvidence").asBoolean());
        req.withArray("messages").addObject().put("role","user").put("content","提交回答");
        req.withObject("/state").put("forcePropose",true).putObject("decisions").put("supplement","")
                .putArray("items").addObject().put("question",card.at("/questions/0/question").asText())
                .put("answer",card.at("/questions/0/options/0").asText());
        var incorrect=run(ws,req,DIRECT);
        assertEquals("档案号",contexts.get(0).at("/confirmedKey/column").asText());
        assertTrue(incorrect.path("trialError").asText().contains("档案号"));
        assertFalse(incorrect.has("questions"));
    }
    @Test void repeatedDetailsRequireExplicitChoiceAndUseUniqueGroupKeyPairs()throws Exception{
        var ws=workspace(true,"档案号,编号,目标\nQ1,A,2\nQ1,A,3\nQ2,A,4\nQ3,B,5\n","代号,物料,工时\nA,甲,2\nA,乙,3\nB,丙,4\n");
        var req=request(ws);
        ((ObjectNode)req.at("/messages/0")).put("content","按组生成 3 份文件");
        var card=run(ws,req,DIRECT.replace("single","split"));
        var option=card.at("/questions/0/options/2").asText();
        assertTrue(option.contains("重复列出"),card.toString());
        assertTrue(card.at("/questions/0/recommended").asBoolean());
        assertEquals(option,card.at("/questions/0/recommendedOption").asText());
        assertTrue(card.at("/questions/0/reason").asText().contains("多列 2 行"));
        req.withArray("messages").addObject().put("role","user").put("content","提交回答");
        req.withObject("/state").put("forcePropose",true).putObject("decisions").put("supplement","")
                .putArray("items").addObject().put("question",card.at("/questions/0/question").asText()).put("answer",option);
        var p=run(ws,req,DIRECT.replace("single","split"),"""
                {"version":1,"tables":[{"from":"S1","conditions":[]},{"from":"S2","conditions":[]}]}
                ""","""
                {"version":1,"fills":{"P1!A2":{"mode":"rows","from":"S2","column":"物料"},
                    "P1!B2":{"mode":"rows","from":"S2","column":"工时"},"P1!B3":{"mode":"sum","from":"S2","column":"工时"}}}
                """);
        assertEquals("propose",p.path("mode").asText(),p.toString());
        assertTrue(p.path("reviewNotes").toString().contains("跨文件相加会重复计入"));
        var plan=new Plan(ws.basePlan().sources(),Arrays.asList(json.treeToValue(p.get("steps"),Step[].class)),
                ws.basePlan().outputs(),"",Arrays.asList(json.treeToValue(p.get("bindings"),FlowLayout.Binding[].class)),
                json.treeToValue(p.get("split"),FlowBatch.Split.class));
        var engine=new FlowEngine();
        assertNull(engine.run(plan,ws.inputs()).error());
        var files=new FlowBatch(engine,plan,new FlowLayout(ws.layoutBytes()));
        assertEquals(3,files.size());
        for(int i=0;i<3;i++)try(var book=new XSSFWorkbook(new ByteArrayInputStream(files.workbook(i)))){
            var sheet=book.getSheetAt(0);
            assertEquals(i<2?5:4,sheet.getRow(i<2?3:2).getCell(1).getNumericCellValue());
        }
    }
    @Test void correctionsReplaceTheOriginalGroupingWithoutLosingPriorRequirements()throws Exception{
        var ws=workspace(true,"档案号,编号,目标\nQ1,A,2\nQ1,A,3\nQ2,A,4\nQ3,B,5\n","代号,物料,工时\nA,甲,2\nA,乙,3\nB,丙,4\n");
        var req=request(ws);
        ((ObjectNode)req.at("/messages/0")).put("content","按组生成 3 份文件");
        String intent=INTENT.replace("subset","independent").replace("single","split");
        var card=run(ws,req,intent);
        var q=card.at("/questions/0");
        req.withArray("messages").addObject().put("role","user").put("content","提交回答");
        var submitted=req.withObject("/state").put("forcePropose",true).putObject("decisions").put("supplement","");
        var answer=submitted.putArray("items").addObject().put("question",q.get("question").asText())
                .put("answer",q.at("/options/0").asText());
        String unlinked="""
                {"version":1,"primary":"S1","tables":[{"from":"S1","by":"档案号","skipBlank":true,"conditions":[]},
                    {"from":"S2","by":"代号","skipBlank":true,"conditions":[]}]}
                """;
        String tables="""
                {"version":1,"tables":[{"from":"S1","conditions":[]},{"from":"S2","conditions":[]}]}
                """;
        String cells="""
                {"version":1,"fills":{"P1!A2":{"mode":"rows","from":"S2","column":"物料"},
                    "P1!B2":{"mode":"rows","from":"S2","column":"工时"},"P1!B3":{"mode":"sum","from":"S2","column":"工时"}}}
                """;
        var blocked=run(ws,req,intent,unlinked,cells);
        assertFalse(blocked.has("bindings"));
        assertEquals(q.at("/options/2"),blocked.at("/design/groupingIssue/recommendedOption"),blocked.toString());
        String latest="改按编号分 2 份";
        submitted.put("supplement","物料逐行展示\n"+latest).put("latestSupplement",latest);
        var changed=read(intent);
        var change=changed.putObject("groupChange").put("choice","sharedKey").put("quote",latest);
        var linked=run(ws,req,changed.toString(),tables,cells);
        assertEquals("propose",linked.path("mode").asText(),linked.toString());
        assertEquals("编号",linked.at("/split/field").asText());
        assertEquals(q.at("/options/1"),linked.at("/design/updatedGroup/answer"));
        assertEquals(latest,contexts.get(0).at("/groupReview/correction").asText());
        assertEquals(q.at("/options/1"),contexts.get(1).at("/已确认口径/0/answer"));
        assertTrue(contexts.get(1).path("用户要求").toString().contains("物料逐行展示"));
        assertTrue(contexts.get(1).has("verifiedLink"));
        assertFalse(linked.path("steps").toString().contains("manyToMany"));

        String cancel="取消分文件，合成一份";
        submitted.put("supplement",cancel).remove("latestSupplement");
        change.put("choice","custom").put("quote",cancel);
        var single=run(ws,req,changed.deepCopy().put("scope","single").toString(),tables,cells);
        assertEquals("propose",single.path("mode").asText(),single.toString());
        assertFalse(single.has("split"));
        assertEquals(cancel,contexts.get(1).at("/已确认口径/0/answer").asText());
        assertEquals(cancel,single.at("/design/updatedGroup/answer").asText());

        String repeat="对应的每组都列出相同明细";
        submitted.put("supplement",repeat).remove("latestSupplement");
        change.put("choice","repeat").put("quote",repeat);
        var shared=run(ws,req,changed.toString(),tables,cells);
        assertEquals("档案号",shared.at("/split/field").asText(),shared.toString());
        assertTrue(shared.path("steps").toString().contains("manyToMany"));
        assertEquals(q.at("/options/2"),shared.at("/design/updatedGroup/answer"));

        for(var text:List.of("不要重复列出明细","按编号匹配","不要"+repeat)){
            submitted.put("supplement",text);
            var refused=run(ws,req,changed.toString());
            assertTrue(refused.at("/design/groupingIssue/options").isArray());
            assertFalse(refused.has("steps")||refused.has("split"));
        }
        String clicked=q.at("/options/1").asText();
        answer.put("answer",clicked);
        submitted.put("groupChoice",clicked).put("supplement",repeat);
        var replaced=run(ws,req,intent,tables,cells);
        assertEquals("编号",replaced.at("/split/field").asText());
        assertFalse(contexts.get(0).has("groupReview"));
        answer.put("answer",q.at("/options/2").asText()+"、物料逐行展示");
        submitted.put("supplement","").remove("groupChoice");
        var extra=run(ws,req,intent,tables,cells);
        assertEquals("物料逐行展示",contexts.get(0).at("/groupReview/correction").asText());
        assertTrue(extra.path("steps").toString().contains("manyToMany"));
    }
    @Test void neverRecommendsRepeatingWhenTheUserForbidsItOrAnIdentifierIsAmbiguous()throws Exception{
        for(boolean forbid:List.of(true,false)){
            var ws=workspace(true,"档案号,编号,物料,工时\nQ1,A,K1,3\nQ2,A,K2,4\nQ3,B,K3,2\n"+(forbid?"":"Q1,B,K4,3\n"),
                    "代号,备注\nA,x\nB,y\n");
            var req=request(ws);
            ((ObjectNode)req.at("/messages/0")).put("content","按组生成 3 份文件"+(forbid?"，不要重复明细":""));
            var card=run(ws,req,DIRECT.replace("single","split"));
            assertFalse(card.at("/questions/0/recommended").asBoolean(true));
            assertFalse(card.at("/questions/0").has("recommendedOption"));
        }
    }
    @Test void showsCountsAndMissingAddressesFromTheReferenceComparison()throws Exception{
        var comparison=read("""
            {"expectedFileCount":8,"actualFileCount":6,"sheets":[{"sheet":2,"detailRowDiffs":{"moreRowsFiles":2,"fewerRowsFiles":1},
            "missingCells":[{"cell":"C9","expectedKind":"number","missingFiles":3}]}]}
            """);
        var notes=ExcelSkills.differences(comparison);
        assertTrue(notes.get(0).contains("8 份，本次试算 6 份"));
        assertTrue(notes.get(1).contains("2 份明细行数偏多，1 份偏少"));
        assertTrue(notes.get(2).contains("C9 有 3 份缺少数值"));
    }
    @Test void closeTheQuestionRoundOnlyForOneCompleteConstantHeader()throws Exception{
        var facts=read("""
           {"sources":{"S1":{}},"targets":{"P1!A2":"单值 地区："},
            "evidence":{"sourceFacts":[{"rowCount":4,"columns":[["地区","text",4,1],["货号","text",4,4]]}]}}
           """);
        assertTrue(ExcelSkills.singleHeader(facts));
        var stats=(ArrayNode)facts.at("/evidence/sourceFacts/0/columns/0");
        stats.set(3,IntNode.valueOf(2));
        assertFalse(ExcelSkills.singleHeader(facts));
        stats.set(3,IntNode.valueOf(1));
        stats.set(2,IntNode.valueOf(3));
        assertFalse(ExcelSkills.singleHeader(facts));
        stats.set(2,IntNode.valueOf(4));
        facts.withObject("/targets").put("P1!B2","明细 货号");
        assertFalse(ExcelSkills.singleHeader(facts));
    }
    @Test void checksPairedTitlesWithinOnePageAndColumnAndSkipsUnsubstantiatedCopies()throws Exception{
        var facts=json.createObjectNode();
        var targets=facts.putObject("targets").put("P1!A2","明细 货号").put("P1!B2","明细 规格")
                .put("P1!C2","明细 早班").put("P1!C3","单值 合计 / 早班")
                .put("P1!D2","明细 晚班").put("P1!D3","单值 合计 / 晚班").put("P2!C2","明细 早班")
                .put("P1!E2","明细 设备");
        var headings=ExcelSkills.unresolvedHeadings(facts);
        assertEquals("[\"早班\",\"晚班\"]",headings.at("/0/labels").toString());
        facts.putObject("sources").putObject("S1").putArray("columns").add("早班");
        assertTrue(ExcelSkills.unresolvedHeadings(facts).isEmpty());
        var bound=read("""
            {"P1!C3":{"from":"S1","mode":"sum","column":"分类数量"}}
            """);
        var projection=new DesignProjection(null,Map.of("S1","数据"),null,bound,new ArrayList<>());
        projection.pairConditionCells(targets);
        assertFalse(bound.has("P2!C2"));
        assertEquals("rows",bound.at("/P1!C2/mode").asText());
        assertEquals("sum",bound.at("/P1!C3/mode").asText());
        var cells=read("""
            {"version":1,"fills":{"P1!A2":{"from":"S1","mode":"rows","column":"货号"},
              "P1!B2":{"from":"S1","mode":"rows","column":"货号"},"P1!D2":{"from":"S1","mode":"rows","column":"分类数量"},
              "P1!E2":{"from":"S1","mode":"rows","column":"设备"}}}
            """);
        var fields=List.of("货号","分类数量");
        var table=new DesignCompiler.Stage("数据",fields,2,new DesignFields.Input("S1","数据",fields));
        projection.expand(cells,targets,new DesignCompiler.Work(json.createArrayNode(),Map.of("数据",table),json.createArrayNode(),null));
        assertEquals(3,cells.get("fills").size());
        assertTrue(projection.notes().toString().contains("P1!B2"));
        assertTrue(projection.notes().toString().contains("P1!D2"));
        assertTrue(projection.notes().toString().contains("P1!E2"));
    }
    @Test void refusesToReplaceTheWholeProgramDuringRepairOrRetryIndefinitely()throws Exception{
        var ws=workspace(false,FIRST);
        var bad=SORT.replace("\"工时\"","\"缺列\"");
        for(var repair:List.of(steps(FILTER,SORT),"{\"version\":1,\"step\":"+SORT.replace("工时排序","替换步骤")+"}",
                "{\"version\":1,\"step\":"+bad+"}")){
            var p=run(ws,request(ws),INTENT,steps(FILTER,bad),repair);
            if(repair.contains("缺列")){
                assertTrue(p.path("fallback").asBoolean(),p.toString());
                assertTrue(p.path("steps").isEmpty());
                assertEquals("来源1",p.at("/outputs/0/input").asText());
                assertTrue(p.path("reviewNotes").toString().contains("第 2 步"));
            }else{
                assertEquals("DESIGN_INVALID",p.path("errorCode").asText());
                assertTrue(p.path("trialError").asText().contains("第 2 步"),p.toString());
                assertFalse(p.has("steps")||p.has("outputs"));
            }
        }
    }
    @Test void aSingleOutputCannotBypassTheLastStageAndOnlyItsSourceCanBeRepaired()throws Exception{
        var ws=workspace(false,FIRST);
        var p=run(ws,request(ws),INTENT,steps(FILTER,SORT),EXPORT.replace("工时排序","有效行"),
                "{\"version\":1,\"from\":\"工时排序\"}");
        assertEquals("propose",p.path("mode").asText(),p.toString());
        assertEquals("工时排序",p.at("/outputs/0/input").asText());
        assertEquals("排序结果",p.at("/outputs/0/sheet").asText());
        assertEquals("输出表的取值来源",p.at("/design/corrections/0").asText());
        assertEquals("[\"工时排序\"]",contexts.get(2).get("terminalSteps").toString());
        assertEquals(2,formats.get(3).get("properties").size());
        assertEquals("[\"工时排序\"]",formats.get(3).at("/properties/from/enum").toString());
    }
    @Test void fixesOnlyTheMarksWithTheSplitLocked()throws Exception{
        var ws=workspace(true,FIRST);
        var delivery=read(fill(MARKS.replace("P1!A2","P1!A1")));
        delivery.putObject("split").put("from","S1").put("by","组");
        var p=run(ws,request(ws),DIRECT.replace("single","split"),delivery.toString(),"{\"version\":1,\"fills\":"+MARKS+"}");
        assertEquals("propose",p.path("mode").asText(),p.toString());
        assertEquals("组",p.at("/split/field").asText());
        assertEquals("单元格标注",p.at("/design/corrections/0").asText());
        assertEquals(3,p.path("bindings").size());
        assertEquals(2,formats.get(2).path("properties").size());
        assertFalse(formats.get(2).path("properties").has("split"));
        assertFalse(formats.get(2).path("properties").has("outputs"));
    }
    @Test void detailRowUsesTheLatestReferencedColumnExtensionWithoutRegeneratingMarks()throws Exception{
        var ws=workspace(true,FIRST);
        var delivery=read(fill(MARKS));
        ((ObjectNode)delivery.at("/fills/0")).put("column","S1.物 料");
        ((ObjectNode)delivery.at("/fills/1")).put("from","换算").put("column","换算工时");
        var program=steps("""
            {"op":"calc","name":"求差","from":"S1","column":"工时","operator":"sub","otherColumn":"目标","as":"差额"}
            ""","""
            {"op":"formula","name":"换算","from":"求差","expression":"[差额]*2","as":"换算工时"}
            """);
        var p=run(ws,request(ws),DIRECT.replace("direct","rows"),program,delivery.toString());
        assertEquals("propose",p.path("mode").asText(),p::toString);
        assertEquals("换算",p.at("/bindings/0/input").asText());
        assertEquals("物料",p.at("/bindings/0/field").asText());
        assertEquals("换算",p.at("/bindings/1/input").asText());
        assertEquals("换算工时",p.at("/bindings/1/field").asText());
        assertEquals("来源1",p.at("/bindings/2/input").asText());
        assertTrue(p.at("/design/corrections/0").asText().contains("换算"));
    }
    @Test void confirmationLetterTwelfthMarkUsesLedgerRowsButNetTotalRetainsOriginalMovements()throws Exception{
        var ws=workspace(true,"客户,合同号,凭证日期,文本,总帐金额\nA,K1,2026-01-01,发货,10\nA,K1,2026-02-01,回款,-3\n",
                "客户名称,询证函编号,合同号,合同金额,收款合计,应收账款余额,已开票金额,未开票金额\n甲,001,K1,10,3,7,8,2\n");
        try(var template=getClass().getResourceAsStream("/templates/master.xlsx")){
            Files.copy(template,ws.layout(),StandardCopyOption.REPLACE_EXISTING);
        }
        var req=request(ws);
        ((ObjectNode)req.get("state")).remove("layout");
        var program=steps("""
            {"op":"ledger","name":"合同流水","from":"S1","by":["客户","合同号"],"amount":"总帐金额","label":"文本"}
            """);
        var delivery=read(fill("[]"));
        var marks=delivery.withArray("fills");
        marks.addObject().put("at","P1!B3").put("from","S2").put("column","客户名称").put("mode","first");
        marks.addObject().put("at","P1!F2").put("from","S2").put("column","询证函编号").put("mode","first");
        marks.addObject().put("at","P3!E9").put("from","S1").put("column","总帐金额").put("mode","sum");
        var equipment=List.of("合同号","合同金额","收款合计","应收账款余额","已开票金额","未开票金额");
        for(int i=0;i<equipment.size();i++)marks.addObject().put("at","P2!"+"ACDEFG".charAt(i)+"8")
                .put("from","S2").put("column",equipment.get(i)).put("mode","rows");
        var ledger=List.of("凭证日期","文本","借方","贷方","滚动余额");
        for(int i=0;i<ledger.size();i++)marks.addObject().put("at","P3!"+"ABCDE".charAt(i)+"8")
                .put("from",i<2?"S1":"合同流水").put("column",ledger.get(i)).put("mode","rows");
        var p=run(ws,req,DIRECT.replace("direct","reshape"),program,delivery.toString(),"""
            {"version":1,"rows":{"P3!8":"合同流水"}}
            """);
        assertEquals("propose",p.path("mode").asText(),p::toString);
        assertEquals("[\"合同流水\"]",contexts.get(3).at("/candidates/P3!8").toString());
        assertEquals("来源1",p.at("/bindings/2/input").asText());
        for(int i=3;i<14;i++)assertEquals(i<9?"来源2":"合同流水",p.at("/bindings/"+i+"/input").asText());
    }
    @Test void mixedSourcesAreRepairedOncePerPageWithoutTouchingTotalsOrSplit()throws Exception{
        var ws=workspace(true,FIRST,MORE);
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ws.layoutBytes()))){
            book.cloneSheet(0);
            try(var out=Files.newOutputStream(ws.layout())){book.write(out);}
        }
        var delivery=read(fill(MARKS));
        delivery.putObject("split").put("from","S1").put("by","组");
        var marks=delivery.withArray("fills");
        ((ObjectNode)marks.get(0)).put("at","p1!$a$2").put("from","S2");
        marks.addObject().put("at","P2!A2").put("from","S1").put("column","物料").put("mode","rows");
        marks.addObject().put("at","P2!B2").put("from","S2").put("column","工时").put("mode","rows");
        var p=run(ws,request(ws),DIRECT.replace("single","split"),
                "{\"version\":1,\"detail\":\"保留一般加工\"}",delivery.toString(),"""
            {"version":1,"rows":{"P1!2":"S1","P2!2":"S2"}}
            """);
        assertEquals("propose",p.path("mode").asText(),p::toString);
        var repair=contexts.get(3);
        assertFalse(repair.has("previous"));
        assertFalse(repair.path("targets").has("P1!B3"));
        assertEquals(2,repair.path("conflictingRows").size());
        assertFalse(formats.get(3).path("properties").has("fills"));
        assertEquals("组",p.at("/split/field").asText());
        assertEquals(5,p.path("bindings").size());
        for(int i=0;i<5;i++)assertEquals(i<3?"来源1":"来源2",p.at("/bindings/"+i+"/input").asText());
        assertEquals("sum",p.at("/bindings/2/mode").asText());
    }
    @Test void ambiguousOrUnsupportedDetailSourcesFailWithAddressesAndNoPartialPatch()throws Exception{
        var ws=workspace(true,FIRST,FIRST);
        var delivery=read(fill(MARKS));
        ((ObjectNode)delivery.at("/fills/1")).put("from","S2");
        for(String answer:List.of("{\"version\":1,\"rows\":{\"P1!2\":\"\"}}",
                "{\"version\":1,\"rows\":{\"P1!2\":\"S3\"}}",fill(MARKS))){
            var p=run(ws,request(ws),DIRECT,delivery.toString(),answer);
            assertEquals("DESIGN_INVALID",p.path("errorCode").asText());
            assertFalse(p.has("bindings"));
            for(String text:List.of("P1!A2","P1!B2","S1","S2","关联"))
                assertTrue(p.path("trialError").asText().contains(text),p::toString);
        }
        var separate=workspace(true,"物料\nK1\n","工时\n2\n");
        delivery.withArray("fills").remove(2);
        var p=run(separate,request(separate),DIRECT,delivery.toString());
        assertTrue(p.path("trialError").asText().contains("P1!B2"),p::toString);
        assertFalse(p.has("bindings"));
    }
    @Test void aConflictCanOnlyRewriteTheTwoAffectedCells()throws Exception{
        var ws=workspace(true,FIRST);
        var repeated=fill(MARKS.replace("物料","工时"));
        var fix=read(fill(MARKS));
        fix.remove("outputs");
        var original=fix.withArray("fills").remove(2);
        var p=run(ws,request(ws),DIRECT,repeated,fix.toString());
        assertEquals("propose",p.path("mode").asText(),p.toString());
        assertEquals("[\"P1!A2\",\"P1!B2\"]",formats.get(2).at("/properties/fills/items/properties/at/enum").toString());
        assertEquals(3,p.path("bindings").size());
        assertEquals("B3",p.at("/bindings/0/cell").asText());
        assertEquals("sum",p.at("/bindings/0/mode").asText());
        assertEquals("物料",p.at("/bindings/1/field").asText());
        fix.withArray("fills").set(0,original);
        var failed=run(ws,request(ws),DIRECT,repeated,fix.toString());
        assertEquals("DESIGN_INVALID",failed.path("errorCode").asText());
        assertFalse(failed.has("bindings"));
    }
    @Test void omissionsAreDerivedFromActualBindingsAndUserDirectives()throws Exception{
        var ws=workspace(true,FIRST);
        var req=request(ws);
        ((ObjectNode)req.at("/state/layout/0")).putObject("directives").put("B3","keep");
        var partial=read(fill(MARKS));
        partial.withArray("fills").remove(2);
        var p=run(ws,req,DIRECT,partial.toString());
        assertEquals("P1!B3",p.at("/design/unfilled/0/at").asText());
        assertEquals("P1!B3",contexts.get(1).at("/mustKeep/0").asText());
        assertEquals(2,p.path("bindings").size());
        assertTrue(p.path("reviewNotes").isEmpty());
        assertFalse(formats.get(0).path("properties").has("omit"));
        var goal=read(DIRECT);
        goal.putArray("omit").addObject().put("at","P1!A2").put("reason","放弃该格");
        var failed=run(ws,req,goal.toString());
        assertEquals("DESIGN_INVALID",failed.path("errorCode").asText());
    }
    @Test void intentPresentationMetadataDoesNotBlockOrAuthorizeARecommendation()throws Exception{
        var ws=workspace(true,FIRST);
        var goal=read(DIRECT).put("message","附加说明").put("confidence",0.9).put("reason","模型解释");
        var question=goal.withArray("questions").addObject().put("question","如何分文件？")
                .put("localEvidence",true).put("id","untrusted").put("recommended",true)
                .put("recommendedOption","按组").put("reason","组有2个不同值");
        question.putArray("options").add("合并").add("按组");
        var card=run(ws,request(ws),goal.toString());
        assertEquals("clarify",card.path("mode").asText());
        assertEquals("按组",card.at("/questions/0/recommendedOption").asText());
        assertFalse(card.at("/questions/0/localEvidence").asBoolean());
        assertFalse(card.toString().contains("untrusted")||card.toString().contains("附加说明"));
        question.put("recommended",false);
        assertFalse(run(ws,request(ws),goal.toString()).at("/questions/0/recommended").asBoolean(true));
        goal.withArray("questions").removeAll();
        var result=run(ws,request(ws),goal.toString(),fill(MARKS));
        assertEquals("propose",result.path("mode").asText());
        assertFalse(contexts.get(1).path("intent").has("confidence"));
    }
    @Test void fourQuestionsKeepTheirOwnSupportedRecommendationsInOneCall()throws Exception{
        var ws=workspace(true,FIRST);
        var intent=read(DIRECT);
        intent.set("questions",json.readTree("""
            [{"question":"按什么分文件？","options":["按「组」分组（2 组）","按物料分组（3 组）"],
              "recommended_option":"按组分组","recommended_reason":"组有两个不同值，符合两份文件的要求"},
             {"question":"备注如何处理？","options":["保留","忽略"],"recommended":false,
              "recommendedOption":"保留","reason":"备注列非空"},
             {"question":"填哪一列？","options":["工时","目标"],"recommendedOptions":["工 时"],"recommendedReason":"模板和源表均有工时列"},
             {"question":"物料怎样展示？","options":["按行","合并"],"multi":true,"localEvidence":true,
              "recommendation":{"option":"按行","reason":"模板预留了物料明细行"}}]
            """));
        var card=run(ws,request(ws),intent.toString());
        assertEquals(1,formats.size());
        var q=card.path("questions");
        assertEquals(4,q.size());
        for(int index:new int[]{0,2,3}){
            assertTrue(q.get(index).path("recommended").asBoolean(),q.toString());
            assertEquals(q.get(index).at("/options/0"),q.get(index).get("recommendedOption"));
            assertFalse(q.get(index).path("reason").asText().isBlank());
        }
        assertFalse(q.get(1).path("recommended").asBoolean(true));
        assertFalse(q.get(1).has("reason"));
        assertFalse(q.get(3).has("localEvidence"));
        assertTrue(q.get(3).path("multi").asBoolean());
    }
    @Test void measuredGroupingPreservesTheOtherQuestionsAndTheirEvidence()throws Exception{
        var ws=workspace(true,"档案号,编号,物料,工时\nQ1,A,K1,3\nQ2,A,K2,4\nQ3,B,K3,2\n","代号,备注\nA,x\nB,y\n");
        var req=request(ws);
        ((ObjectNode)req.at("/messages/0")).put("content","按组生成 3 份文件");
        var intent=read(DIRECT).put("scope","split");
        intent.set("questions",json.readTree("""
            [{"question":"物料取哪张表？","options":["S1","S2"],"recommended":"Ｓ１","reason":"只有 S1 同时含物料、档案号和编号列"},
             {"question":"工时如何展示？","options":["合计","按行"],"recommendedOption":"","reason":""},
             {"question":"备注来源？","options":["S1","S2"],"recommendedOption":"S2","reason":"只有 S2 有备注列"}]
            """));
        var card=run(ws,req,intent.toString());
        assertEquals(4,card.path("questions").size());
        assertTrue(card.at("/questions/0/localEvidence").asBoolean());
        assertTrue(card.at("/questions/0/recommended").asBoolean());
        assertEquals("S1",card.at("/questions/1/recommendedOption").asText());
        assertFalse(card.at("/questions/2/recommended").asBoolean(true));
        assertEquals("S2",card.at("/questions/3/recommendedOption").asText());
        assertFalse(card.at("/questions/3/localEvidence").asBoolean());
    }
    @Test void reviewUsesParentHeadingAndUniqueFieldRatherThanTheOptionPosition()throws Exception{
        var ws=workspace(true,"档案号,编号,物料,工时,计划工时,剩余工时,状态\nQ1,A,K1,3,10,7,一\nQ2,A,K2,4,12,8,一\nQ3,B,K3,2,10,8,二\n","代号,备注\nA,x\nB,y\n");
        var request=request(ws);
        request.withObject("/state").put("reviewMissing",true);
        request.withObject("/state/layout/0/valueTargets").put("B3","阶段甲 / 工序 / 待完成工作");
        ((ObjectNode)request.at("/messages/0")).put("content","按组生成 3 份文件");
        for(boolean reverse:List.of(false,true)){
            var goal=read(DIRECT).put("scope","split");
            var q=goal.withArray("questions").addObject().put("question","阶段甲取什么列？");
            var correct="按状态分类，汇总剩余工时";
            var other="按状态分类，汇总计划工时";
            q.putArray("options").add(reverse?correct:other).add(reverse?other:correct);
            q.put("reason","").put("recommendedOption","");
            goal.withArray("questions").addObject().put("question","单价如何计算？").put("recommended",false)
                    .putArray("options").add("单价").add("总价");
            var response=run(ws,request,goal.toString(),"""
                    {"version":1,"Q2":{"reason":"待完成工作指的是剩余工时。","choice":"剩余工时"}}
                    """);
            assertTrue(response.at("/questions/0/localEvidence").asBoolean());
            assertTrue(response.at("/questions/0/recommended").asBoolean());
            assertEquals(correct,response.at("/questions/1/recommendedOption").asText(),response::toString);
            assertEquals("comparison",response.at("/questions/1/recommendationSource").asText());
            assertTrue(response.at("/questions/2/manualOnly").asBoolean());
            assertEquals(1,contexts.get(1).path("questions").size());
            assertEquals("待完成工作",contexts.get(1).at("/questions/Q2/相关标题/0/上级指标").asText());
            assertFalse(contexts.get(1).toString().contains("K1"));
            assertEquals(3,formats.get(1).at("/properties/Q2/properties/choice/enum").size());
        }
    }
    @Test void optionalReviewDoesNotEraseValidAnswersOrAcceptInvalidReviewItems()throws Exception{
        var ws=workspace(true,FIRST);
        var req=request(ws);
        req.withObject("/state").put("reviewMissing",true);
        var goal=read(DIRECT);
        goal.set("questions",json.readTree("""
            [{"question":"如何区分？","options":["按组","按目标"],"recommendedOption":"按组","reason":"组有两个不同值"},
             {"question":"工时怎么展示？","options":["逐行","合计"]},
             {"question":"备注如何取？","options":["取第一行","留空"]}]
            """));
        var card=run(ws,req,goal.toString(),"""
            {"version":1,"Q2":{"choice":"A","reason":"模板每一行都有物料和工时"},"Q3":{"choice":"C","reason":"不在备选之中"}}
            """);
        assertEquals("按组",card.at("/questions/0/recommendedOption").asText());
        assertEquals("逐行",card.at("/questions/1/recommendedOption").asText());
        assertFalse(card.at("/questions/2/recommended").asBoolean());
        assertFalse(contexts.get(1).path("questions").has("Q1"));
        assertEquals(2,contexts.get(1).path("questions").size());
        var bad=run(ws,req,goal.toString(),"provider unavailable");
        assertEquals("clarify",bad.path("mode").asText());
        assertEquals("按组",bad.at("/questions/0/recommendedOption").asText());
        assertFalse(bad.at("/questions/1/recommended").asBoolean());
        assertFalse(bad.has("trialError"));
        assertFalse(bad.toString().contains("provider unavailable"));
    }
    @Test void incompatibleRepliesAreBoundedAndDoNotMasqueradeAsSpreadsheetErrors()throws Exception{
        var ws=workspace(true,FIRST);
        var invalid=read(DIRECT).put("unknownMapping","不能传回的内容").toString();
        for(var failed:List.of(run(ws,request(ws),invalid,invalid),
                run(ws,request(ws),"not json","{\"version\":1}"),
                run(ws,request(ws),DIRECT,read(fill(MARKS)).put("extra",42).toString()))){
            assertEquals("modelReply",failed.path("failureKind").asText());
            assertFalse(failed.has("trialError")||failed.has("steps")||failed.has("bindings"));
            assertFalse(failed.path("design").has("skills"));
            assertFalse(failed.path("message").asText().matches(".*(JSON|version|questions|属性|试算失败).*"));
            assertFalse(failed.toString().contains("不能传回的内容"));
        }
    }
    @Test void compatibleProviderReshapesAnInvalidIntentUsingOnlyTheOriginalFacts()throws Exception{
        var ws=workspace(true,FIRST);
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var received=new java.util.concurrent.CopyOnWriteArrayList<JsonNode>();
        var responses=List.of(read(DIRECT).put("extraRule","不要回传的内容").toString(),DIRECT,fill(MARKS));
        server.createContext("/chat/completions",exchange->{
            var body=json.readTree(exchange.getRequestBody());
            received.add(body);
            String reply=responses.get(received.size()-1);
            byte[] bytes=json.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content",reply)))));
            exchange.sendResponseHeaders(200,bytes.length);
            try(var stream=exchange.getResponseBody()){stream.write(bytes);}
        });
        server.start();
        try{
            var client=new ModelClient(json,null,null,new UrlSafety(true)){
                @Override Model active(long id,String fallback){
                    return new Model("OPENAI_COMPAT","http://127.0.0.1:"+server.getAddress().getPort(),"test-model",null);
                }
            };
            var events=new StringBuilder();
            new FlowAssistant(json,client,"unused",tools).stream(request(ws),ws,events::append);
            assertEquals(3,received.size());
            assertEquals(received.get(0).at("/messages/1"),received.get(1).at("/messages/1"));
            assertNotEquals(received.get(0).at("/messages/0"),received.get(1).at("/messages/0"));
            for(var body:received){
                assertEquals("test-model",body.path("model").asText());
                assertEquals("json_object",body.at("/response_format/type").asText());
                ReferenceComparatorTest.safe(body.toString());
                assertFalse(body.toString().contains("不要回传的内容"));
            }
            assertTrue(events.toString().contains("\"mode\":\"propose\""));
            assertFalse(events.toString().contains("trialError"));
        }finally{server.stop(0);}
    }
    @Test void closedUnknownScopeOffersOnlyFileScope()throws Exception{
        var ws=workspace(false,FIRST);
        var req=request(ws);
        req.withObject("/state").put("forcePropose",true).putArray("confirmed").add("保留明细");
        var intent=read(DIRECT).put("scope","unknown");
        intent.remove("questions");
        var card=run(ws,req,intent.toString());
        assertEquals("clarify",card.path("mode").asText(),card.toString());
        assertFalse(card.has("trialError"));
        assertEquals(1,card.path("questions").size());
        var q=card.at("/questions/0");
        assertEquals("q_scope",q.path("id").asText());
        assertFalse(q.path("multi").asBoolean(true));
        assertEquals("全部合并到一个 Excel 工作簿",q.at("/options/0").asText());
        assertEquals("按「组」每组单独生成一份文件",q.at("/options/1").asText());
        assertTrue(q.path("options").size()<=5);
    }
    @Test void asksOneBatchAndDoesNotAskAgainAfterAnswers()throws Exception{
        var ws=workspace(true,FIRST);
        var req=request(ws);
        var q=read(DIRECT);
        q.put("scope","unknown").withArray("questions").addObject().put("question","如何分文件？")
                .put("recommendedOption","按组").put("reason","组有2个不同值").putArray("options").add("合并").add("按组");
        var card=run(ws,req,q.toString());
        assertEquals("clarify",card.path("mode").asText());
        assertEquals("按组",card.at("/questions/0/recommendedOption").asText());
        assertTrue(card.path("steps").isEmpty());
        req.withObject("/state").put("forcePropose",true).putArray("confirmed").add("如何分文件？ 合并");
        var p=run(ws,req,read(DIRECT).without("questions").toString(),fill(MARKS));
        assertFalse(formats.get(0).path("properties").has("questions"));
        assertEquals("propose",p.path("mode").asText(),p.toString());
        assertEquals(3,p.path("bindings").size());
        assertFalse(p.has("split"));
        assertEquals("如何分文件？ 合并",contexts.get(0).at("/已确认口径/0").asText());
        var echoed=run(ws,req,DIRECT,fill(MARKS));
        assertEquals("propose",echoed.path("mode").asText(),echoed.toString());
        assertFalse(contexts.get(1).path("intent").has("questions"));
        var malformed=read(DIRECT).putNull("questions");
        assertEquals("DESIGN_INVALID",run(ws,req,malformed.toString()).path("errorCode").asText());
        q.put("scope","single");
        var blocked=run(ws,req,q.toString());
        assertEquals("DESIGN_INVALID",blocked.path("errorCode").asText());
        assertFalse(blocked.has("questions")||blocked.has("bindings"));
    }
    @Test void inspectCachesLocalEvidenceAndOpenIntentAsksBeforeExcludingRows()throws Exception{
        var original=workspace(true,"物料,工时,标记,客户名称\nK1,7,X,隐私客户甲\nK2,58291.73,,HT-X773\nK3,13,X,个人备注\n");
        var path=root.resolve("秘密文件.xlsx");
        try(var b=new XSSFWorkbook();var out=Files.newOutputStream(path)){
            var sheet=b.createSheet("登记");
            sheet.createRow(0).createCell(0).setCellValue("物料");
            var a=sheet.createRow(1);a.createCell(0).setCellValue("K1");a.createCell(1).setCellValue(7);
            var c=sheet.createRow(2);c.createCell(0).setCellValue("K3");c.createCell(1).setCellValue(13);
            var total=sheet.createRow(3);total.createCell(0).setCellValue("总工时");total.createCell(1).setCellValue(20);
            b.write(out);
        }
        var ws=new AgentWorkspaceService.Workspace("session","actor","A",original.basePlan(),original.sources(),
                original.layout(),"secret@example.com.xlsx",path,1,Instant.now(),Instant.now());
        var session=tools.new Session(ws,json.readTree(HINTS),false);
        assertNull(session.referenceInference);
        var info=session.execute("inspect_layout_and_reference","{}");
        ReferenceComparatorTest.safe(info.toString());
        assertTrue(info.has("reference"));
        var cached=session.referenceInference;
        assertEquals("notEmpty",info.at("/referenceInference/filterCandidates/0/fn").asText(),info.toString());
        assertEquals(info,session.execute("inspect_layout_and_reference","{}"));
        assertSame(cached,session.referenceInference);

        var req=request(ws);
        var card=run(ws,req,DIRECT);
        assertEquals("clarify",card.path("mode").asText(),card.toString());
        assertTrue(card.path("steps").isEmpty());
        assertEquals("保留全部数据",card.at("/questions/0/options/0").asText());
        assertTrue(card.at("/questions/0/recommendedOption").asText().contains("排除 1 行"));
        assertTrue(card.at("/questions/0/reason").asText().contains("保留 2 行"));
        assertTrue(card.at("/design/skills").toString().contains("1 条筛选"));
        assertEquals(cached,contexts.get(0).at("/evidence/referenceInference"));

        req.withArray("messages").addObject().put("role","user").put("content","提交回答");
        req.withObject("/state").put("forcePropose",true).putObject("decisions").put("supplement","")
                .putArray("items").addObject().put("question",card.at("/questions/0/question").asText())
                .put("answer",card.at("/questions/0/recommendedOption").asText());
        String filter="""
                {"op":"filter","name":"有效行","from":"S1","column":"标记","test":"notEmpty"}
                """;
        var proposal=run(ws,req,INTENT.replace("仅保留工时大于2的行","标记非空").replace("按工时降序导出","筛选后填表"),
                steps(filter),fill(MARKS.replace("S1","有效行")));
        assertEquals("propose",proposal.path("mode").asText(),proposal.toString());
        assertTrue(proposal.path("questions").isEmpty());
        assertEquals("notEmpty",proposal.at("/steps/0/fn").asText());
    }
    @Test void localDiscrepanciesListCompetingFormulasAndOfferBlankWithoutChoosingForUser()throws Exception{
        var context=read("""
            {"evidence":{"referenceInference":{"ambiguousCandidates":[{"at":"P1!B2","options":[
              {"from":"S1","column":"工时","mode":"calc","fn":"sub","arg":"目标","checkedFiles":1},
              {"from":"S1","column":"工时","mode":"calc","fn":"sub","arg":"预计","checkedFiles":1}]}],
              "unexplainedTargets":[{"at":"P1!C2","detail":true,"expectedKind":"number"}]}}}
            """);
        var intent=read(DIRECT);
        ExcelSkills.clarifyReference(intent,context);
        var card=FlowAssistant.validate(json,intent.put("mode","clarify").put("message","请确认").toString());
        assertTrue(card.at("/questions/0/options/0").asText().contains("减「目标」"));
        assertTrue(card.at("/questions/0/options/1").asText().contains("减「预计」"));
        assertFalse(card.at("/questions/0/recommended").asBoolean());
        assertTrue(card.at("/questions/1/question").asText().contains("P1!C2"));
        assertEquals("留空",card.at("/questions/1/options/0").asText());
    }
}
