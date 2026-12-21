package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sheetflow.excel.*;
import com.sheetflow.excel.FlowEngine.*;
import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TemplateDesignTest {
    @TempDir Path root;
    private final ObjectMapper json=new ObjectMapper();
    private final AgentTools tools=new AgentTools(json,null);
    private static void line(org.apache.poi.ss.usermodel.Sheet sheet,int row,String... entries){
        var line=sheet.createRow(row-1);
        for(int i=0;i<entries.length;i++)if(entries[i]!=null){
            var c=line.createCell(i);
            if(entries[i].startsWith("="))c.setCellFormula(entries[i].substring(1));
            else c.setCellValue(entries[i]);
        }
    }
    private AgentWorkspaceService.Workspace workspace(Consumer<XSSFWorkbook> fill,String... csv)throws IOException{
        var sources=new ArrayList<Source>();
        var outputs=new ArrayList<Output>();
        var files=new ArrayList<List<AgentWorkspaceService.Stored>>();
        for(int i=0;i<csv.length;i++){
            String name="来源"+(i+1);
            sources.add(new Source(name,"",1));
            outputs.add(new Output(name,name,List.of()));
            var path=Files.writeString(root.resolve(name+".csv"),csv[i]);
            files.add(List.of(new AgentWorkspaceService.Stored("秘密文件.csv",path)));
        }
        var layout=root.resolve("layout.xlsx");
        try(var book=new XSSFWorkbook();var out=Files.newOutputStream(layout)){
            fill.accept(book);
            book.write(out);
        }
        var plan=new Plan(sources,List.of(),outputs,"",List.of());
        return new AgentWorkspaceService.Workspace("session","actor","A",plan,files,layout,null,null,0,Instant.now(),Instant.now());
    }
    private ObjectNode request(AgentWorkspaceService.Workspace ws){
        var request=json.createObjectNode();
        request.putArray("messages").addObject().put("role","user").put("content","按模板填写");
        var state=request.putObject("state").put("imported",true).put("fullLayout",true);
        state.set("plan",json.valueToTree(ws.basePlan()));
        return request;
    }
    private JsonNode ask(AgentWorkspaceService.Workspace ws,JsonNode request,ModelClient client)throws IOException{
        var events=new StringBuilder();
        new FlowAssistant(json,client,"test-planner",tools).stream(request,ws,events::append);
        ReferenceComparatorTest.safe(events.toString());
        for(String line:events.toString().split("\\n"))if(line.startsWith("data: ")){
            var snapshot=json.readTree(line.substring(6)).path("snapshot");
            if(snapshot.has("proposal"))return snapshot.get("proposal");
        }
        throw new AssertionError("Missing proposal");
    }
    // Responses are supplied at the model boundary. The real workspace, profiling,
    // prompt, trial, formula evaluation and coverage checks are exercised in every case.
    private JsonNode reply(AgentWorkspaceService.Workspace ws,JsonNode request,ObjectNode answer,String... evidence)throws IOException{
        var client=new ModelClient(json){
            int calls;
            @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                calls++;
                String input=messages.toString();
                ReferenceComparatorTest.safe(input);
                for(var expected:List.of("sourceFacts","candidateRegions","fieldMatches"))assertTrue(input.contains(expected),input);
                for(var expected:evidence)assertTrue(input.contains(expected),input);
                assertFalse(input.contains("useExample")||input.contains("已发货合同"),input);
                return new ChatTurn(answer.toString(),List.of(),false);
            }
            @Override String chat(Model m,List<Map<String,String>> messages,boolean test){throw new AssertionError("Unexpected model retry");}
        };
        var result=ask(ws,request,client);
        assertEquals(1,client.calls);
        assertEquals("test-planner",result.path("generatedBy").asText(),result.toString());
        return result;
    }
    private ObjectNode proposed(String sheet,String input,String... targets){
        var answer=json.createObjectNode().put("mode","propose").put("message","模型建议");
        var marks=answer.putArray("bindings");
        for(String item:targets){
            String[] parts=item.split(" ");
            marks.addObject().put("sheet",sheet).put("cell",parts[0]).put("input",input)
                    .put("field",parts[1]).put("mode",parts.length>2?parts[2]:"rows");
        }
        return answer;
    }
    private ObjectNode question(String label,String... options){
        var answer=json.createObjectNode().put("mode","clarify").put("message","请核对");
        answer.putArray("questions").addObject().put("id","choice").put("recommended",false)
                .put("question",label).set("options",json.valueToTree(options));
        return answer;
    }
    private ObjectNode answered(AgentWorkspaceService.Workspace ws,String choice){
        var req=request(ws);
        req.withObject("/state").put("forcePropose",true).putArray("confirmed").add(choice);
        req.withArray("/messages").addObject().put("role","user").put("content",choice);
        return req;
    }
    private void fixture(AgentWorkspaceService.Workspace ws,String file)throws IOException{
        Files.write(Files.createDirectories(Path.of("target/ui-fixtures")).resolve(file+".xlsx"),ws.layoutBytes());
    }
    @Test void singleMergedValueAndStaticInstructionPageAreComplete()throws IOException{
        var ws=workspace(b->{
            var s=b.createSheet("调拨单");
            line(s,3,"仓库：","","");
            s.addMergedRegion(CellRangeAddress.valueOf("B3:C3"));
            line(b.createSheet("说明"),1,"本页为操作说明");
        },"仓库,品名\n隐私客户甲,苹果\n隐私客户甲,梨");
        fixture(ws,"design-form");
        var result=reply(ws,request(ws),proposed("调拨单","来源1","B3 仓库 first"),
                "[1,\"B3\",1,\"仓库\"]");
        assertEquals("propose",result.path("mode").asText(),result.toString());
        assertEquals(1,result.path("bindings").size());
        assertEquals("B3",result.at("/bindings/0/cell").asText());
        assertEquals("first",result.at("/bindings/0/mode").asText());
        assertTrue(result.path("reviewNotes").isEmpty());
    }
    @Test void multipleSourcesAndRepeatedBandsPreserveFormulasAndTotals()throws Exception{
        var ws=workspace(b->{
            var s=b.createSheet("工时与零件");
            line(s,1,"调度明细");
            line(s,3,"ＩＤ","工 时");
            line(s,5,"合计","");
            line(s,8,"零件","数量","计算");
            line(s,9,"","","=B9*2");
            line(s,10,"合计","=SUM(B9:B9)");
            line(b.createSheet("抬头"),2,"{{负责人}}");
        },"id,工时,负责人\nAA,2,隐私客户甲\nBB,3,隐私客户甲","零件,数量\n弹簧,6\n齿轮,10");
        var suggestion=proposed("工时与零件","来源1","A4 id","B4 工时","B5 工时 sum");
        suggestion.withArray("/bindings").addAll(proposed("工时与零件","来源2","A9 零件","B9 数量").withArray("/bindings"))
                .addAll(proposed("抬头","来源1","A2 负责人 first").withArray("/bindings"));
        var result=reply(ws,request(ws),suggestion,"[1,\"A4\",1,\"id\"]","[1,\"B4\",1,\"工时\"]","[1,\"B9\",2,\"数量\"]");
        assertEquals("propose",result.path("mode").asText(),result.toString());
        var bindings=json.readerForListOf(FlowLayout.Binding.class).<List<FlowLayout.Binding>>readValue(result.path("bindings"));
        assertEquals(List.of("A4","B4","B5","A9","B9","A2"),bindings.stream().map(FlowLayout.Binding::cell).toList());
        assertEquals("sum",bindings.get(2).mode());
        assertEquals("来源2",bindings.get(3).input());
        var engine=new FlowEngine();
        engine.run(ws.basePlan(),ws.inputs());
        var filled=new FlowLayout(ws.layoutBytes()).fill(engine,bindings);
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(filled))){
            var sheet=book.getSheetAt(0);
            assertEquals(5,sheet.getRow(5).getCell(1).getNumericCellValue());
            assertEquals("齿轮",sheet.getRow(10).getCell(0).getStringCellValue());
            assertEquals(20,sheet.getRow(10).getCell(2).getNumericCellValue());
            assertEquals(16,sheet.getRow(11).getCell(1).getNumericCellValue());
            assertEquals("隐私客户甲",book.getSheetAt(1).getRow(1).getCell(0).getStringCellValue());
        }
    }
    @Test void variableHeaderBeyondSampleAsksOnceAndHonorsEitherChoice()throws Exception{
        var ws=workspace(b->{
            var s=b.createSheet("费用明细");
            line(s,1,"部门：","");
            line(s,3,"事项","费用");
        },"部门,事项,费用\n"+"开发,培训,1\n".repeat(34)+"销售,会议,80");
        fixture(ws,"design-scope");
        var card=reply(ws,request(ws),question("部门有 2 个不同值，怎样汇报？","分部门生成","同一份取首行"),
                "[\"部门\",\"text\",35,2]");
        assertFalse(card.has("localDesign"));
        assertEquals(1,card.path("questions").size());
        assertTrue(card.at("/questions/0/question").asText().contains("2 个不同值"));
        for(int choice=0;choice<=1;choice++){
            String selected=card.at("/questions/0/options/"+choice).asText();
            var suggestion=proposed("费用明细","来源1","B1 部门 first","A4 事项","B4 费用");
            if(choice==0)suggestion.putObject("split").put("input","来源1").put("field","部门");
            suggestion.putArray("understood").add(selected);
            var result=reply(ws,answered(ws,selected),suggestion,"已确认口径",selected);
            assertEquals("propose",result.path("mode").asText(),result.toString());
            assertEquals(choice==0,result.hasNonNull("split"));
            if(choice==0)assertEquals("部门",result.at("/split/field").asText());
            assertEquals(selected,result.at("/understood/0").asText());
        }
    }
    @Test void equivalentSourcesRequireAnExplicitChoiceAndSubtotalsFollowThatSource()throws Exception{
        var ws=workspace(b->{
            var s=b.createSheet("清单");
            line(s,1,"货号","数量");
            line(s,3,"合计","");
        },"货号,数量,产地\nA,2,广东","货号,数量,负责人\nA,3,甲\nB,4,乙");
        var card=reply(ws,request(ws),question("清单取哪张表？","第一组","第二组"),
                "[1,\"A2\",1,\"货号\"]","[1,\"A2\",2,\"货号\"]");
        fixture(ws,"design-sources");
        var q=card.at("/questions/0");
        assertFalse(q.path("recommended").asBoolean(true),card.toString());
        assertEquals(1,card.path("questions").size());
        var result=reply(ws,answered(ws,q.at("/options/1").asText()),
                proposed("清单","来源2","A2 货号","B2 数量","B3 数量 sum"),"第二组","已确认口径");
        assertEquals(3,result.path("bindings").size(),result.toString());
        for(var binding:result.path("bindings"))assertEquals("来源2",binding.path("input").asText());
    }
    @Test void repeatedFormHeadersMustBeConsistentWithinEverySuggestedGroup()throws Exception{
        Consumer<XSSFWorkbook> form=b->{
            var s=b.createSheet("派工单");
            line(s,1,"工单号：","","班组：","");
            line(s,3,"工序","工时");
        };
        String schema="工单号,班组,工序,工时\n";
        var ws=workspace(form,schema+"O1,甲,清点,1\nO1,甲,装车,2\nO2,乙,卸货,1\nO3,乙,包装,1");
        fixture(ws,"design-headers");
        var card=reply(ws,request(ws),question("有多组抬头，如何生成？","按工单号拆分为 3 份"),
                "headerCombinations","\"distinctCount\":3","[\"工单号\",\"班组\"]");
        assertEquals(1,card.path("questions").size(),card.toString());
        var options=card.at("/questions/0/options");
        assertEquals(1,options.size(),options.toString());
        var suggestion=proposed("派工单","来源1","B1 工单号 first","D1 班组 first","A4 工序","B4 工时");
        suggestion.putObject("split").put("input","来源1").put("field","工单号");
        var result=reply(ws,answered(ws,options.get(0).asText()),suggestion,"按工单号拆分为 3 份");
        assertEquals("工单号",result.at("/split/field").asText(),result.toString());
        assertTrue(result.path("reviewNotes").isEmpty());
        // The distinct counts are both two, but each key mixes two possible headings.
        var crossed=workspace(form,schema+"O1,甲,清点,1\nO1,乙,装车,2\nO2,甲,卸货,1\nO2,乙,包装,1");
        var session=tools.new Session(crossed);
        assertEquals(4,TemplateDesign.evidence(crossed,session.profile(),session.survey()).headerCombinations().get("distinctCount"));
        var forced=session.execute("test_plan",result.toString());
        assertTrue(forced.path("reviewNotes").toString().contains("2 份文件的单值格 D1 对应多个不同值"),forced.toString());
    }
    @Test void emptyDetailRowsAreDetectedPerFileEvenWhenTheSourceHasRows()throws Exception{
        var ws=workspace(b->line(b.createSheet("明细"),1,"任务","备注"),
                "分区,任务,备注\nA,清点,加急\nB,,");
        var result=tools.new Session(ws).execute("test_plan","""
                {"split":{"input":"来源1","field":"分区","keys":{}},
                 "bindings":[{"sheet":"明细","cell":"A2","input":"来源1","field":"任务","mode":"rows"},
                             {"sheet":"明细","cell":"B2","input":"来源1","field":"备注","mode":"rows"}]}
                """);
        assertEquals(2,result.at("/splitSummary/fileCount").asInt(),result.toString());
        assertEquals(1,result.at("/splitSummary/filesWithEmptyDetails").asInt(),result.toString());
    }
    @Test void actualCoverageAndUniquenessAreMeasuredBeforeTheModelDesignsALookup()throws Exception{
        for(String lookup:List.of("A,甲\nB,乙","a,甲\nB,乙","A,甲\nB,乙\nB,丙","A,甲\nB,乙\n,丙")){
            var ws=workspace(b->{
                var s=b.createSheet("库存");
                line(s,4,"货号","名称","数量");
                line(s,6,"合计","","");
            },"货号,数量\nA,2\nA,4\nB,1","货号,名称\n"+lookup);
            var session=tools.new Session(ws);
            var keys=session.profile().joins().stream().filter(j->j.leftKeys().equals(List.of("货号"))&&j.rightKeys().equals(j.leftKeys())).findFirst().orElseThrow();
            assertEquals(lookup.equals("A,甲\nB,乙"),keys.leftMatchRate()==100&&keys.rightUnique());
            if(!lookup.equals("A,甲\nB,乙"))continue;
            fixture(ws,"design-lookup");
            var card=reply(ws,request(ws),question("库存是否补充目录信息？","保留 3 行并按货号补充名称","只填货号与数量"),
                    "possibleJoins","\"leftMatchRate\":100.0","\"rightUnique\":true");
            var suggestion=proposed("库存","补列","A5 货号","B5 名称","C5 数量","C6 数量 sum");
            var join=suggestion.putArray("steps").addObject().put("op","join").put("name","补列")
                    .put("input","来源1").put("right","来源2").put("fn","manyToOne");
            join.putArray("keys").add("货号");
            join.putArray("match").add("货号");
            var proposal=reply(ws,answered(ws,card.at("/questions/0/options/0").asText()),suggestion,"保留 3 行并按货号补充名称");
            assertEquals("manyToOne",proposal.at("/steps/0/fn").asText(),proposal.toString());
            assertEquals(4,proposal.path("bindings").size());
            var verified=session.execute("test_plan",proposal.toString());
            assertTrue(verified.path("ok").asBoolean(),verified.toString());
            assertEquals(3,verified.at("/stages/2/rowCount").asInt());
        }
    }
    @Test void splitFeedbackLocatesEachProblemWithoutExposingFilesOrRows()throws Exception{
        var ws=workspace(b->line(b.createSheet("排班"),1,"姓名","工时"),
                "班组,员工\nA,隐私客户甲\n,个人备注","组号,姓名,工时\nA,隐私客户甲,2");
        var suggestion=proposed("排班","来源2","A2 姓名","B2 工时");
        var split=suggestion.putObject("split").put("input","来源1").put("field","班组");
        split.putObject("keys").put("来源2","HT-X773");
        var trial=tools.new Session(ws).execute("test_plan",suggestion.toString());
        ReferenceComparatorTest.safe(trial.toString());
        assertFalse(trial.path("ok").asBoolean());
        assertEquals("SPLIT_EMPTY",trial.path("errorCode").asText(),trial.toString());
        assertEquals(1,trial.at("/splitChecks/0/stage").asInt());
        assertTrue(trial.at("/splitChecks/0/primary").asBoolean());
        assertEquals(1,trial.at("/splitChecks/0/blankRows").asInt());
        assertEquals(2,trial.at("/splitChecks/1/stage").asInt());
        assertTrue(trial.at("/splitChecks/1/missing").asBoolean());
    }
    @Test void splitBypassingAnExistingFilterIsReportedAndNeverRewrittenLocally()throws Exception{
        var ws=workspace(b->line(b.createSheet("日报"),1,"组别","件数","复核数"),
                "组别,件数\n甲,2\n,58291.73\n乙,3");
        var patch=proposed("日报","有效行","A2 组别","B2 件数","C2 件数");
        patch.putArray("steps").addObject().put("name","有效行").put("op","filter")
                .put("input","来源1").put("field","组别").put("fn","notEmpty");
        var split=patch.putObject("split").put("input","来源1").put("field","组别");
        var session=tools.new Session(ws);
        var trial=session.execute("test_plan",patch.toString());
        ReferenceComparatorTest.safe(trial.toString());
        assertEquals("SPLIT_EMPTY",trial.path("errorCode").asText(),trial.toString());
        assertTrue(trial.path("error").asText().contains("第 1 步"));
        assertTrue(trial.path("error").asText().contains("split.input"));
        assertTrue(trial.path("reviewNotes").toString().contains("B2、C2"));
        assertNull(session.bestVerified);
        split.put("input","有效行");
        var corrected=session.execute("test_plan",patch.toString());
        assertTrue(corrected.path("ok").asBoolean(),corrected.toString());
        assertEquals(2,corrected.at("/splitSummary/fileCount").asInt());
        assertTrue(corrected.path("reviewNotes").toString().contains("B2、C2"));
        assertEquals(3,session.bestVerified.plan().bindings().size());
    }
    @Test void onlyTheModelCanCorrectAnExplicitMappingAndTheResultMustPassTrial()throws Exception{
        var ws=workspace(b->line(b.createSheet("排班"),1,"姓名","工时"),
                "班组,员工\nA,隐私客户甲","组号,姓名,工时\nA,隐私客户甲,2");
        var suggestion=proposed("排班","来源2","A2 姓名","B2 工时");
        suggestion.putObject("split").put("input","来源1").put("field","班组");
        for(String supplied:List.of("组号","bare","extra","姓名","HT-X773","")){
            var client=new ModelClient(json){
                int focused;
                @Override ChatTurn chatWithTools(Model m,List<Map<String,Object>> messages,List<Map<String,Object>> tools){
                    return new ChatTurn(suggestion.toString(),List.of(),false);
                }
                @Override String chat(Model m,List<Map<String,String>> messages,boolean test){
                    focused++;
                    String prompt=messages.toString();
                    ReferenceComparatorTest.safe(prompt);
                    assertTrue(prompt.contains("按班组分文件")&&prompt.contains("来源2")&&prompt.contains("组号"));
                    if(supplied.equals("bare"))return json.createObjectNode().put("来源2","组号").toString();
                    if(supplied.equals("extra"))return json.createObjectNode().put("来源2","组号").put("来源1","班组").toString();
                    return supplied.isEmpty()?"{}":json.createObjectNode().set("keys",json.createObjectNode().put("来源2",supplied)).toString();
                }
            };
            var result=ask(ws,answered(ws,"按班组分文件"),client);
            assertEquals(Set.of("组号","bare","姓名").contains(supplied)?1:2,client.focused,supplied);
            if(Set.of("组号","bare").contains(supplied)){
                assertEquals("组号",result.at("/split/keys/来源2").asText(),result.toString());
                assertEquals(suggestion.get("bindings"),result.get("bindings"));
            }else{
                assertFalse(result.has("bindings"),result.toString());
                assertTrue(result.has("trialError"),result.toString());
            }
        }
    }
    @Test void multipleProtectedCellsAreReportedTogetherWithoutDisclosingTheirText()throws Exception{
        var ws=workspace(b->{
            var page=b.createSheet("工时");
            line(page,1,"隐私客户甲","秘密文件");
            line(page,3,"工号","工时");
        },"工号,工时\nA,4");
        var suggestion=proposed("工时","来源1","A1 工号 first","B1 工时 sum","A4 工号","B4 工时");
        var trial=tools.new Session(ws).execute("test_plan",suggestion.toString());
        ReferenceComparatorTest.safe(trial.toString());
        assertFalse(trial.path("ok").asBoolean());
        assertTrue(trial.path("error").asText().contains("A1")&&trial.path("error").asText().contains("B1"));
    }
    @Test void feedbackCombinesIndependentBindingAndSplitErrorsEvenWhenAStepFails()throws Exception{
        var ws=workspace(b->{
            var sheet=b.createSheet("日报");
            line(sheet,1,"隐私客户甲");
            line(sheet,3,"单号","件数");
        },"分区,单号,数量\nA,S1,3\n,S2,5");
        var suggestion=proposed("日报","来源1","A1 单号 first","A4 HT-X773","B4 件数");
        suggestion.putObject("split").put("input","来源1").put("field","分区");
        suggestion.putArray("steps").addObject().put("name","排序").put("op","sort")
                .put("input","来源1").put("field","秘密文件").put("fn","asc");
        var trial=tools.new Session(ws).execute("test_plan",suggestion.toString());
        ReferenceComparatorTest.safe(trial.toString());
        assertFalse(trial.path("ok").asBoolean());
        assertEquals(1,trial.path("failedStep").asInt());
        assertTrue(trial.at("/bindingIssues/0").asText().contains("A1"));
        assertTrue(trial.at("/bindingIssues/1").asText().contains("bindings[1].field"));
        assertTrue(trial.at("/bindingIssues/2").asText().contains("bindings[2].field"));
        assertEquals(1,trial.at("/splitChecks/0/blankRows").asInt());
    }
    @Test void modelCannotAddRowsOutsideTheEditorOrWriteInsideAMergedCell()throws Exception{
        var ws=workspace(b->{
            var sheet=b.createSheet("发料");
            line(sheet,3,"库位：","","");
            sheet.addMergedRegion(CellRangeAddress.valueOf("B3:C3"));
        },"库位,品名\n甲,隐私客户甲");
        var session=tools.new Session(ws);
        var patch=proposed("发料","来源1","B3 库位 first","C3 库位 first","A5 库位","B5 品名");
        var trial=session.execute("test_plan",patch.toString());
        ReferenceComparatorTest.safe(trial.toString());
        assertFalse(trial.path("ok").asBoolean());
        assertEquals("LAYOUT_INVALID",trial.path("errorCode").asText());
        assertEquals(3,trial.path("bindingIssues").size());
        for(int i=1;i<4;i++)assertTrue(trial.at("/bindingIssues/"+(i-1)).asText().contains("bindings["+i+"]"));
        assertNull(session.bestVerified);
        assertTrue(session.execute("test_plan",proposed("发料","来源1","B3 库位 first").toString()).path("ok").asBoolean());
    }
    @Test void overlappingSubtotalColumnsGetAnActionableTrialErrorWithoutChoosingTheRule()throws Exception{
        var ws=workspace(b->{
            var sheet=b.createSheet("进度");
            line(sheet,1,"项目","时长");
            line(sheet,3,"合计","");
        },"项目,时长\n隐私客户甲,3");
        var session=tools.new Session(ws);
        var patch=proposed("进度","汇总","A2 项目","B2 时长","B3 时长 sum");
        var subtotal=patch.putArray("steps").addObject().put("name","汇总").put("input","来源1")
                .put("op","subtotal").put("field","项目");
        subtotal.putArray("keys").add("项目");
        subtotal.putArray("match").add("时长");
        var trial=session.execute("test_plan",patch.toString());
        ReferenceComparatorTest.safe(trial.toString());
        assertEquals("SUBTOTAL_COLUMNS",trial.path("errorCode").asText());
        assertTrue(trial.path("error").asText().contains("mode=sum"));
        assertNull(session.bestVerified);
        var corrected=proposed("进度","来源1","A2 项目","B2 时长","B3 时长 sum");
        assertTrue(session.execute("test_plan",corrected.toString()).path("ok").asBoolean());
    }
    @Test void missingCalcArgumentsDoNotTurnIntoAnUnknownColumnError()throws Exception{
        var ws=workspace(b->line(b.createSheet("日报"),1,"组别","时长"),"组别,时长\nA,3");
        var session=tools.new Session(ws);
        var suggestion=proposed("日报","统计","A2 组别","B2 数量");
        var calc=suggestion.putArray("steps").addObject().put("name","统计").put("op","calc")
                .put("input","来源1").put("field","时长").put("fn","coalesce").put("as","数量");
        assertEquals("INVALID_CALC_ARG",session.execute("test_plan",suggestion.toString()).path("errorCode").asText());
        calc.put("fn","if");
        assertEquals("INVALID_CALC_FN",session.execute("test_plan",suggestion.toString()).path("errorCode").asText());
    }
    @Test void numericFailureIdentifiesOnlyTheFailedMetricWithoutSendingBadValues()throws Exception{
        var ws=workspace(b->line(b.createSheet("日报"),1,"组别","时长"),
                "组别,时长\nA,3\nB,隐私客户甲");
        var suggestion=proposed("日报","汇总","A2 组别","B2 总时长");
        var steps=suggestion.putArray("steps");
        steps.addObject().put("name","有效组").put("op","filter").put("input","来源1")
                .put("fn","notEmpty").put("field","组别");
        var group=steps.addObject().put("name","汇总").put("op","group").put("input","有效组");
        group.putArray("keys").add("组别");
        var metrics=group.putArray("metrics");
        metrics.addObject().put("field","时长").put("fn","first").put("as","首条");
        metrics.addObject().put("field","时长").put("fn","sum").put("as","总时长");
        var trial=tools.new Session(ws).execute("test_plan",suggestion.toString());
        ReferenceComparatorTest.safe(trial.toString());
        assertFalse(trial.path("ok").asBoolean());
        assertEquals("GROUP_INVALID_NUMBER",trial.path("errorCode").asText(),trial.toString());
        assertTrue(trial.path("error").asText().contains("steps[1].metrics[1].field"));
        assertEquals(1,trial.at("/numberIssue/nonNumericRows").asInt(),trial.toString());
        assertEquals(0,trial.at("/numberIssue/cleanableRows").asInt(),trial.toString());
    }
    @Test void bindingSumAndCleanableNumberFailuresExposeAnonymousStatsForSelfCorrection()throws Exception{
        var ws=workspace(b->{
            var s=b.createSheet("日报");
            line(s,1,"组别","金额");
            line(s,3,"合计","");
        },"组别,金额\nA,¥100\nB,\nC,隐私客户甲");
        var suggestion=proposed("日报","来源1","A2 组别","B3 金额 sum");
        var trial=tools.new Session(ws).execute("test_plan",suggestion.toString());
        ReferenceComparatorTest.safe(trial.toString());
        assertFalse(trial.path("ok").asBoolean());
        assertEquals("INVALID_NUMBER",trial.path("errorCode").asText(),trial.toString());
        assertEquals(1,trial.path("failedBinding").asInt(),trial.toString());
        assertTrue(trial.path("error").asText().contains("bindings[1]"),trial.toString());
        assertEquals(3,trial.at("/numberIssue/totalRows").asInt(),trial.toString());
        assertEquals(1,trial.at("/numberIssue/blankRows").asInt(),trial.toString());
        assertEquals(2,trial.at("/numberIssue/nonNumericRows").asInt(),trial.toString());
        assertEquals(1,trial.at("/numberIssue/cleanableRows").asInt(),trial.toString());
    }
    @Test void nonGroupStepNumericFailureExposesExactFieldAndAnonymousCounts()throws Exception{
        var ws=workspace(b->line(b.createSheet("日报"),1,"组别","金额"),
                "组别,金额\nA,10\nB,\nC,隐私客户甲");
        var suggestion=proposed("日报","调整","A2 组别","B2 调整后");
        var calc=suggestion.putArray("steps").addObject().put("name","调整").put("op","calc")
                .put("input","来源1").put("field","金额").put("fn","add").put("arg","1").put("constant",true).put("as","调整后");
        var trial=tools.new Session(ws).execute("test_plan",suggestion.toString());
        ReferenceComparatorTest.safe(trial.toString());
        assertFalse(trial.path("ok").asBoolean());
        assertEquals("INVALID_NUMBER",trial.path("errorCode").asText(),trial.toString());
        assertEquals(1,trial.path("failedStep").asInt(),trial.toString());
        assertTrue(trial.path("error").asText().contains("steps[0].field"),trial.toString());
        assertEquals(3,trial.at("/numberIssue/totalRows").asInt(),trial.toString());
        assertEquals(1,trial.at("/numberIssue/blankRows").asInt(),trial.toString());
        assertEquals(1,trial.at("/numberIssue/nonNumericRows").asInt(),trial.toString());
        assertEquals(0,trial.at("/numberIssue/cleanableRows").asInt(),trial.toString());
        calc.put("arg","secret@example.com");
        var argTrial=tools.new Session(ws).execute("test_plan",suggestion.toString());
        ReferenceComparatorTest.safe(argTrial.toString());
        assertEquals("INVALID_NUMBER",argTrial.path("errorCode").asText(),argTrial.toString());
        assertTrue(argTrial.path("error").asText().contains("steps[0].arg"));
        assertFalse(argTrial.has("numberIssue"),"固定值不能冒充列统计");
    }
    @Test void mergedPlanUsesActualOperandEvenWhenAColumnIsNamedComparisonValue()throws Exception{
        var original=workspace(b->line(b.createSheet("日报"),1,"组别","金额"),
                "组别,金额,比较值,摘要\nA,1,隐私客户甲,说明\nB,2,3,记录");
        var base=json.valueToTree(original.basePlan());
        ((ObjectNode)base).putArray("steps").addObject().put("name","前置").put("input","来源1")
                .put("op","sort").put("field","比较值").put("fn","asc");
        var ws=new AgentWorkspaceService.Workspace("id","actor","A",json.treeToValue(base,Plan.class),
                original.sources(),original.layout(),null,null,0,Instant.now(),Instant.now());
        for(String op:List.of("filter","if","calc","ledger","subtotal","sort")){
            var patch=json.createObjectNode();
            var step=patch.putArray("steps").addObject().put("name","计算").put("input","前置").put("op",op);
            String path=switch(op){
                case "filter","if","calc" -> {
                    step.put("field","金额").put("arg","比较值").put("constant",false).put("fn",op.equals("calc")?"add":"gt");
                    if(!op.equals("filter"))step.put("as","结果");
                    if(op.equals("if"))step.put("yes","是").put("no","否");
                    yield "arg";
                }
                case "subtotal" -> {
                    step.put("field","摘要").putArray("keys").add("组别");
                    step.putArray("match").add("金额").add("比较值");
                    yield "match[1]";
                }
                case "ledger" -> {
                    step.put("field","比较值").put("arg","摘要").putArray("keys").add("组别");
                    yield "field";
                }
                default -> {step.put("field","比较值").put("fn","numAsc");yield "field";}
            };
            for(String tool:List.of("dry_run_steps","test_plan")){
                var trial=tools.new Session(ws).execute(tool,patch.toString());
                ReferenceComparatorTest.safe(trial.toString());
                assertEquals("INVALID_NUMBER",trial.path("errorCode").asText(),op+trial);
                assertEquals(2,trial.path("failedStep").asInt());
                assertTrue(trial.path("error").asText().contains("steps[1]."+path),trial.toString());
                assertEquals(2,trial.at("/numberIssue/stage").asInt());
                assertEquals("比较值",trial.at("/numberIssue/field").asText());
                assertEquals(1,trial.at("/numberIssue/nonNumericRows").asInt());
            }
            if(op.equals("filter")){
                step.put("constant",true);
                var trial=tools.new Session(ws).execute("dry_run_steps",patch.toString());
                ReferenceComparatorTest.safe(trial.toString());
                assertTrue(trial.path("error").asText().contains("steps[1].arg"));
                assertFalse(trial.has("numberIssue"));
            }
        }
    }
    @Test void sensitiveHeadersUseColumnPositionsAndLegacyDiagnosticsNeverEchoErrorFragments()throws Exception{
        var ws=workspace(b->line(b.createSheet("明细"),1,"金额"),
                "金额,secret@example.com,秘密文件.xlsx\n1,隐私客户甲,13912345678");
        var patch=json.createObjectNode();
        var steps=patch.putArray("steps");
        steps.addObject().put("op","sort").put("name","排序").put("input","来源1")
                .put("field","secret@example.com").put("fn","numDesc");
        var trial=tools.new Session(ws).execute("dry_run_steps",patch.toString());
        ReferenceComparatorTest.safe(trial.toString());
        assertFalse(trial.path("numberIssue").has("field"));
        assertEquals(2,trial.at("/numberIssue/column").asInt());

        steps.addObject().put("op","calc").put("name","核算").put("field","金额").put("arg","secret@example.com");
        var legacy=RepairPrompt.description("核算 · 秘密文件「金额」包含空值或非数字 · 「secret@example.com」包含空值或非数字",patch);
        ReferenceComparatorTest.safe(legacy);
        assertTrue(legacy.contains("steps[1].arg"),legacy);
    }
    @Test void inheritedSameNameSumsIdentifyActualBindingAndFailingPartition()throws Exception{
        var original=workspace(b->line(b.createSheet("日报"),1,"金额","金额二"),
                "组,金额\nA,1\nHT-X773,2","组,金额\nA,5\nHT-X773,隐私客户甲\nHT-X773,￥3");
        var bindings=List.of(new FlowLayout.Binding("日报","A2","来源1","金额","sum"),
                new FlowLayout.Binding("日报","B2","来源2","金额","sum"));
        var base=new Plan(original.basePlan().sources(),List.of(),original.basePlan().outputs(),"",bindings);
        var ws=new AgentWorkspaceService.Workspace("id","actor","A",base,original.sources(),original.layout(),
                null,null,0,Instant.now(),Instant.now());
        for(boolean split:List.of(false,true)){
            var patch=json.createObjectNode();
            patch.putArray("outputs").addObject().put("sheet","来源1").put("input","来源1");
            if(split)patch.putObject("split").put("input","来源1").put("field","组");
            var trial=tools.new Session(ws).execute("test_plan",patch.toString());
            ReferenceComparatorTest.safe(trial.toString());
            assertEquals("INVALID_NUMBER",trial.path("errorCode").asText(),trial.toString());
            assertEquals(1,trial.path("failedBinding").asInt());
            assertTrue(trial.path("error").asText().contains("bindings[1]"));
            assertEquals(2,trial.at("/numberIssue/stage").asInt());
            assertEquals(split?2:3,trial.at("/numberIssue/totalRows").asInt());
            assertEquals(2,trial.at("/numberIssue/nonNumericRows").asInt());
            assertEquals(1,trial.at("/numberIssue/cleanableRows").asInt());
        }
    }
    @Test void identicalTotalsAreFlaggedForReviewWithoutAssumingACategoryFilter()throws Exception{
        var ws=workspace(b->{
            var sheet=b.createSheet("核对");
            line(sheet,1,"计划：","");
            line(sheet,2,"实际：","");
        },"类别,工时\nA,2\nB,3");
        var proposal=proposed("核对","来源1","B1 工时 sum","B2 工时 sum");
        var session=tools.new Session(ws);
        var trial=session.execute("test_plan",proposal.toString());
        assertTrue(trial.path("ok").asBoolean(),trial.toString());
        assertTrue(trial.path("reviewNotes").toString().contains("B1 和 B2"));
        assertTrue(session.bestVerified.plan().steps().isEmpty());
    }
    @Test void sameSimpleLayoutCanProduceDifferentModelRepliesOrNoReply()throws Exception{
        var ws=workspace(b->line(b.createSheet("清点"),1,"{{库存}}"),"库存\n5");
        var request=request(ws);
        request.withObject("/state").put("autoDesign",true).putObject("designAnswers").put("scope","过期答案");
        for(String mode:List.of("sum","first")){
            var plan=proposed("清点","来源1","A1 库存 "+mode).put("generatedBy","forged");
            var response=reply(ws,request,plan);
            assertEquals(mode,response.at("/bindings/0/mode").asText());
            assertEquals("test-planner",response.path("generatedBy").asText());
        }
        var unavailable=new ModelClient(json){
            @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> definitions)throws IOException{
                throw new java.net.ConnectException();
            }
        };
        var failure=ask(ws,request,unavailable);
        assertTrue(failure.path("message").asText().contains("无法连接"),failure.toString());
        for(String key:List.of("generatedBy","questions","bindings","steps","split"))assertFalse(failure.has(key));
    }
    @Test void complexIntentUsesSanitizedObservationsAndIsNeverOverriddenByALocalDraft()throws Exception{
        var ws=workspace(b->line(b.createSheet("库存"),2,"货号","数量"),"货号,数量,负责人\nA,2,隐私客户甲\nB,1,隐私客户甲");
        var req=request(ws);
        ((ObjectNode)req.at("/messages/0")).put("content","只保留数量大于1的行");
        var client=new ModelClient(json){
            int count;
            @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                count++;
                String prompt=messages.toString();
                ReferenceComparatorTest.safe(prompt);
                assertFalse(prompt.contains("询证函"),prompt);
                assertFalse(prompt.contains("SAP代码"),prompt);
                assertTrue(prompt.contains("sourceFacts"));
                assertTrue(prompt.contains("candidateRegions"));
                assertTrue(prompt.contains("A3"));
                assertTrue(prompt.contains("只保留数量大于1的行"));
                return new ChatTurn("""
                        {"mode":"propose","message":"筛选库存",
                         "steps":[{"op":"filter","input":"来源1","name":"筛选","field":"数量","fn":"gt","arg":"1","constant":true}],
                         "bindings":[{"sheet":"库存","cell":"A3","input":"筛选","field":"货号","mode":"rows"},
                                     {"sheet":"库存","cell":"B3","input":"筛选","field":"数量","mode":"rows"}]}
                        """,List.of(),false);
            }
        };
        var result=ask(ws,req,client);
        assertEquals(1,client.count);
        assertEquals("gt",result.at("/steps/0/fn").asText(),result.toString());
    }
    @Test void forcedClarificationCanOnlyRetryInternallyOnceIncludingLegacyModels()throws Exception{
        var ws=workspace(b->line(b.createSheet("表单"),1,"{{仓库}}"),"仓库,品名\n甲,电机\n乙,导线");
        for(boolean legacy:List.of(true,false)){
            var req=request(ws);
            req.withObject("/state").put("forcePropose",true).putArray("confirmed").add("按仓库分别生成");
            var client=new ModelClient(json){
                int calls;
                String repeat(String prompt){
                    assertTrue(prompt.contains("按仓库分别生成"));
                    if(++calls==2)assertTrue(prompt.contains("用户已经作答"),prompt);
                    return """
                        {"mode":"clarify","message":"重复问题","questions":[{"id":"x","question":"要分文件吗？","options":["要","不要"]}]}
                        """;
                }
                @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                    return legacy?new ChatTurn("",List.of(),true):new ChatTurn(repeat(messages.toString()),List.of(),false);
                }
                @Override String chat(Model model,List<Map<String,String>> messages,boolean test){return repeat(messages.toString());}
            };
            var result=ask(ws,req,client);
            assertEquals(2,client.calls);
            assertTrue(result.path("questions").isEmpty());
            assertTrue(result.path("message").asText().contains("草稿未修改"));
            assertFalse(result.toString().contains("重复问题"));
        }
    }
    @Test void malformedFormatGetsTwoPrivateRetriesAndSourceNameEchoesAreHarmless()throws Exception{
        var ws=workspace(b->line(b.createSheet("抬头"),1,"{{仓库}}"),"仓库,品名\n甲,电机");
        var req=request(ws);
        req.withObject("/state").put("forcePropose",true);
        for(boolean validSecond:List.of(false,true)){
            var client=new ModelClient(json){
                int calls;
                @Override ChatTurn chatWithTools(Model model,List<Map<String,Object>> messages,List<Map<String,Object>> definitions){
                    calls++;
                    return new ChatTurn("{\"sources\":[\"隐私客户甲\"],\"steps\":[{}]}",List.of(),false);
                }
                @Override String chat(Model model,List<Map<String,String>> messages,boolean test){
                    calls++;
                    assertTrue(messages.toString().contains("上一份答复未通过格式检查"));
                    assertFalse(messages.toString().contains("隐私客户甲"));
                    return validSecond?"""
                            {"sources":["来源1"],"bindings":[{"sheet":"抬头","cell":"A1","input":"来源1","field":"仓库","mode":"first"}]}
                            """:"not JSON";
                }
            };
            var result=ask(ws,req,client);
            assertEquals(validSecond?2:3,client.calls);
            assertTrue(result.path("questions").isEmpty());
            assertTrue(result.path("sources").isEmpty());
            assertEquals(validSecond,result.path("mode").asText().equals("propose"));
            assertEquals(validSecond?1:0,result.path("bindings").size());
        }
    }
    @Test void omissionsAreCheckedPerRegionAndFixedContentCannotBeChanged()throws Exception{
        var ws=workspace(b->{
            var s=b.createSheet("出入库");
            line(s,1,"入库单","入库数量");
            line(s,3,"合计","=SUM(B2:B2)");
            line(s,5,"出库单","出库数量");
        },"入库单,入库数量,出库单,出库数量,空字段\n001,2,002,3,");
        var session=tools.new Session(ws,json.createArrayNode(),true,true);
        var patch=json.createObjectNode();
        var marks=patch.putArray("bindings");
        marks.addObject().put("sheet","出入库").put("cell","A2").put("input","来源1").put("field","入库单").put("mode","rows");
        assertTrue(session.execute("test_plan",patch.toString()).path("error").asText().contains("第 6 行"));
        var second=marks.addObject().put("sheet","出入库").put("cell","A5").put("input","来源1").put("field","出库单").put("mode","rows");
        assertTrue(session.execute("test_plan",patch.toString()).path("error").asText().contains("固定内容"));
        second.put("cell","A6").put("field","空字段");
        assertTrue(session.execute("test_plan",patch.toString()).path("error").asText().contains("整段明细"));
        second.put("field","出库单");
        var result=session.execute("test_plan",patch.toString());
        assertTrue(result.path("ok").asBoolean(),result.toString());
        assertTrue(result.path("reviewNotes").toString().contains("B6"));
    }
    @Test void aWholeSheetWithDifferentLabelsRequiresReviewEvenWithoutExactMatches()throws Exception{
        var ws=workspace(b->{
            line(b.createSheet("出库"),1,"货号","数量");
            line(b.createSheet("发运"),4,"品类代码","配送件数");
            line(b.createSheet("抬头"),1,"{{所属库区}}");
            line(b.createSheet("说明"),1,"请核对后交付");
        },"货号,数量\nW1,3");
        var session=tools.new Session(ws,json.createArrayNode(),true,true);
        var result=session.execute("test_plan","""
                {"bindings":[{"sheet":"出库","cell":"A2","input":"来源1","field":"货号","mode":"rows"},
                             {"sheet":"出库","cell":"B2","input":"来源1","field":"数量","mode":"rows"}]}
                """);
        assertTrue(result.path("ok").asBoolean(),result.toString());
        assertEquals(2,result.path("reviewNotes").size());
        assertTrue(result.at("/reviewNotes/0").asText().contains("第 2 张表 A5"));
        assertTrue(result.at("/reviewNotes/1").asText().contains("第 3 张表 A1"));
    }
    @Test void blankSingleValuesCannotPassAndDifferentValuesAreVisibleForReview()throws Exception{
        var ws=workspace(b->line(b.createSheet("申报"),1,"{{项目}}"),"项目,备注,数量\n甲,,3\n乙,,2");
        var session=tools.new Session(ws,json.createArrayNode(),true,true);
        var patch=json.createObjectNode();
        var mark=patch.putArray("bindings").addObject().put("sheet","申报").put("cell","A1").put("input","来源1")
                .put("field","备注").put("mode","first");
        var blank=session.execute("test_plan",patch.toString());
        assertFalse(blank.path("ok").asBoolean());
        assertTrue(blank.path("error").asText().contains("全部单值格"));
        mark.put("field","项目");
        var different=session.execute("test_plan",patch.toString());
        assertTrue(different.path("ok").asBoolean(),different.toString());
        assertTrue(different.path("reviewNotes").toString().contains("只取第一行"));
    }
    @Test void columnOrderAndWidthAreIndependentOfTheExampleForm()throws Exception{
        var fields=new ArrayList<String>();
        var values=new ArrayList<String>();
        for(int i=1;i<=52;i++){fields.add("字段"+i);values.add("值"+i);}
        var labels=new ArrayList<>(fields);
        Collections.reverse(labels);
        var ws=workspace(b->line(b.createSheet("月报"),13,labels.toArray(String[]::new)),
                String.join(",",fields)+"\n"+String.join(",",values));
        var targets=new ArrayList<String>();
        for(int i=0;i<labels.size();i++)targets.add(org.apache.poi.ss.util.CellReference.convertNumToColString(i)+"14 "+labels.get(i));
        var result=reply(ws,request(ws),proposed("月报","来源1",targets.toArray(String[]::new)),
                "[1,\"A14\",1,\"字段52\"]","[1,\"AZ14\",1,\"字段1\"]");
        assertEquals(52,result.path("bindings").size(),result.toString());
        assertEquals("字段52",result.at("/bindings/0/field").asText());
        assertEquals("AZ14",result.at("/bindings/51/cell").asText());
        assertEquals("字段1",result.at("/bindings/51/field").asText());
    }
    @Test void noteAndSignatureSpacesAreOptionalUnlessPresentInTheSource()throws Exception{
        for(boolean supplied:List.of(false,true)){
            var ws=workspace(b->line(b.createSheet("工时"),3,"人员","工时","备注","签名"),
                    supplied?"人员,工时,备注\n甲,8,调休":"人员,工时\n甲,8");
            var mapping=supplied?proposed("工时","来源1","A4 人员","B4 工时","C4 备注"):proposed("工时","来源1","A4 人员","B4 工时");
            var result=reply(ws,request(ws),mapping);
            var session=tools.new Session(ws);
            assertEquals(supplied?3:2,TemplateDesign.evidence(ws,session.profile(),session.survey()).matches().size());
            assertEquals(supplied?3:2,result.path("bindings").size(),result.toString());
            if(supplied)assertEquals("备注",result.at("/bindings/2/field").asText());
            assertTrue(result.path("reviewNotes").isEmpty());
        }
    }
    @Test void userCoordinatesRequireUnlabeledCellsAndProtectIntentionalBlanks()throws Exception{
        var ws=workspace(b->{
            var s=b.createSheet("明细");
            line(s,1,"固定标题","","","");
            line(s,3,"货号","货位","数量");
        },"货号,货位,数量,批号\nA,27,3,B1");
        var hints=json.readTree("""
                [{"sheet":"明细","directives":{"D1":"fill","A4":"fill","B4":"keep","C4":"fill"}}]
                """);
        var session=tools.new Session(ws,hints,true,true);
        var patch=json.createObjectNode();
        var marks=patch.putArray("bindings");
        marks.addObject().put("sheet","明细").put("cell","A4").put("input","来源1").put("field","货号").put("mode","rows");
        marks.addObject().put("sheet","明细").put("cell","C4").put("input","来源1").put("field","数量").put("mode","rows");
        assertTrue(session.execute("test_plan",patch.toString()).path("error").asText().contains("D1"));
        marks.addObject().put("sheet","明细").put("cell","D1").put("input","来源1").put("field","批号").put("mode","first");
        var ok=session.execute("test_plan",patch.toString());
        assertTrue(ok.path("ok").asBoolean(),ok.toString());
        assertTrue(ok.path("reviewNotes").isEmpty());
        var partial=patch.deepCopy();
        partial.withArray("bindings").remove(1);
        var partialHints=hints.deepCopy();
        ((ObjectNode)partialHints.at("/0/directives")).remove("C4");
        var notes=tools.new Session(ws,partialHints,true,true).execute("test_plan",partial.toString()).path("reviewNotes");
        assertTrue(notes.toString().contains("C4"),notes.toString());
        assertFalse(notes.toString().contains("B4"),notes.toString());
        marks.addObject().put("sheet","明细").put("cell","B4").put("input","来源1").put("field","货位").put("mode","rows");
        assertTrue(session.execute("test_plan",patch.toString()).path("error").asText().contains("保留第 1 张表 B4"));
    }
    @Test void missingInputFeedbackLocatesTheBadReferenceWithoutEchoingItsName()throws Exception{
        var ws=workspace(b->line(b.createSheet("申报"),1,"{{项目}}"),"项目,数量\n甲,3");
        var session=tools.new Session(ws);
        var result=session.execute("test_plan","""
                {"bindings":[{"sheet":"申报","cell":"A1","input":"隐私客户甲","field":"项目","mode":"first"}]}
                """);
        assertFalse(result.path("ok").asBoolean());
        assertFalse(result.toString().contains("隐私客户甲"));
        assertTrue(result.path("error").asText().contains("bindings[0].input"),result.toString());
    }
    @Test void explicitlyNamedOutputsAreIndependentOfTheNumberOfTemplateSheets()throws Exception{
        var ws=workspace(b->line(b.createSheet("工单"),1,"项目","工时"),"项目,工时\n甲,3\n乙,2");
        var session=tools.new Session(ws,json.createArrayNode(),true,true,List.of("原表","记录"),"");
        var patch=(ObjectNode)json.readTree("""
                {"outputs":[{"sheet":"记录","input":"来源1"},{"sheet":"工单","input":"来源1"}],
                 "bindings":[{"sheet":"工单","cell":"A2","input":"来源1","field":"项目","mode":"rows"},
                             {"sheet":"工单","cell":"B2","input":"来源1","field":"工时","mode":"rows"}]}
                """);
        var missing=session.execute("test_plan",patch.toString());
        assertEquals("OUTPUT_MISMATCH",missing.path("errorCode").asText(),missing.toString());
        patch.withArray("outputs").addObject().put("sheet","原表").put("input","来源1");
        var ok=session.execute("test_plan",patch.toString());
        assertTrue(ok.path("ok").asBoolean(),ok.toString());
        assertEquals(List.of("原表","记录"),session.bestVerified.plan().outputs().stream().map(Output::sheet).toList());
        assertEquals(2,session.bestVerified.patch().path("outputs").size());
        assertEquals("记录",session.bestVerified.patch().at("/outputs/1/sheet").asText());
    }
    @Test void missingExplanationStillRequiresStructuredQuestionsOrAValidPlan()throws Exception{
        var answer=FlowAssistant.validate(json,"""
                {"mode":"propose","steps":[{"name":"筛选","op":"filter","field":"状态","input":"来源1",
                  "fn":"in","arg":["A","B"],"constant":false}]}
                """);
        assertEquals("propose",answer.path("mode").asText());
        assertTrue(answer.at("/steps/0/constant").asBoolean());
        assertEquals("A,B",answer.at("/steps/0/arg").asText());
        assertFalse(answer.path("message").asText().isBlank());
        assertThrows(IOException.class,()->FlowAssistant.validate(json,"{}"));
        assertThrows(IOException.class,()->FlowAssistant.validate(json,"{\"steps\":[{\"name\":\"坏步骤\",\"op\":\"bad\"}]}"));
        var card=FlowAssistant.validate(json,"""
                {"mode":"clarify","questions":[{"question":"选择来源","recommended":false,"options":["甲","乙"]},
                {"question":"取哪一行","recommended":true,"options":["第一行","最后一行"],"reason":"第一行可能为空"},
                {"question":"按什么分组","recommendedOption":"日期","options":["部门","日期"],"reason":"日期是唯一匹配的抬头字段"}]}
                """);
        assertFalse(card.at("/questions/0/recommended").asBoolean(true));
        assertFalse(card.at("/questions/1/recommended").asBoolean(true));
        assertTrue(card.at("/questions/2/recommended").asBoolean());
        assertEquals("日期",card.at("/questions/2/recommendedOption").asText());
    }
    @Test void recommendationRequiresAnUnambiguousOptionAndReason()throws Exception{
        var answer=FlowAssistant.validate(json,"""
            {"mode":"clarify","questions":[
              {"question":"来源","options":["甲","乙"],"recommendedOption":"甲"},
              {"question":"提取","options":["首行","末行"],"recommendedOption":"中间行","reason":"参考"},
              {"question":"明细","options":["全部","全部"],"recommendedOption":"全部","reason":"同名"},
              {"question":"排序","options":["升序","降序"],"recommended":false,"recommendedOption":"降序","reason":"日期"}]}
            """);
        assertEquals(4,answer.path("questions").size());
        for(var item:answer.path("questions")){
            assertFalse(item.path("recommended").asBoolean(true));
            assertFalse(item.has("recommendedOption"));
        }
    }
    @Test void recommendationCompatibilityNeverInventsChoicesOrStripsConditions()throws Exception{
        var card=FlowAssistant.validate(json,"""
            {"mode":"clarify","questions":[
              {"question":"范围","options":["保留（仅有效记录）","忽略"],"recommendedOption":"保留","reason":"用户要求保留"},
              {"question":"拆分","options":["按组（3 组）","按组（4 组）"],"recommended_option":"按组","reason":"两列均有分组"},
              {"question":"编号","options":["01","02"],"recommendedOption":"1","reason":"字段包含01"},
              {"question":"来源","options":["甲","乙"],"recommendedOption":"甲","recommended":"乙","reason":"都包含来源列"}]}
            """);
        for(var q:card.path("questions")){
            assertFalse(q.path("recommended").asBoolean(true));
            assertFalse(q.has("recommendedOption")||q.has("reason"));
        }
        var extra=FlowAssistant.validate(json,"""
            {"mode":"clarify","questions":[
              {"question":"匹配","options":["按编码（匹配率 100%）","按名称"],"recommendation":"按编码","reason":"编码列全部匹配"},
              {"question":"范围","options":["全部","部分"],"recommendedOptions":["全部","部分"],"reason":"有来源"},
              {"question":"选择","options":["甲","乙"],"recommended_option":"乙","reason":"按惯例"},
              {"question":"来源","options":["甲","乙"],"recommended":false,"recommendation":{"option":"乙","reason":"乙有同名列"}}]}
            """);
        assertEquals("按编码（匹配率 100%）",extra.at("/questions/0/recommendedOption").asText());
        for(int i=1;i<4;i++)assertFalse(extra.path("questions").get(i).path("recommended").asBoolean(true));
    }
    @Test void onlyUnambiguousReferencesAndUserSuppliedFilterLiteralsAreRepaired()throws Exception{
        var ws=workspace(b->line(b.createSheet("日报"),1,"货号","数量"),"货号,数 量,代码\nA,2,OK\nB,1,NO");
        var req="""
                {"steps":[{"op":"filter","name":"筛选","input":"来源１","field":"代码","fn":"in","arg":"OK,YES","constant":false}],
                 "outputs":[{"sheet":"结果","input":"筛选","columns":[{"field":"货号","as":"货品"},{"field":"数量","as":"总数"}]}],
                 "bindings":[{"sheet":"日报","cell":"A2","input":"结果","field":"货品","mode":"rows"},
                             {"sheet":"日报","cell":"B2","input":"筛选","field":"数量","mode":"rows"}]}
                """;
        var session=tools.new Session(ws,json.createArrayNode(),true,true,List.of(),"只保留代码属于“OK,YES”的行");
        var result=session.execute("test_plan",req);
        assertTrue(result.path("ok").asBoolean(),result.toString());
        assertTrue(result.path("alignedReferences").asBoolean());
        assertEquals(1,result.at("/outputs/0/rowCount").asInt());
        var patch=session.bestVerified.patch();
        assertTrue(session.verified(patch));
        assertTrue(patch.at("/steps/0/constant").asBoolean());
        assertEquals("筛选",patch.at("/bindings/0/input").asText());
        assertEquals("货号",patch.at("/bindings/0/field").asText());
        assertEquals("数 量",patch.at("/bindings/1/field").asText());
        var notSupplied=tools.new Session(ws,json.createArrayNode(),true,true);
        assertFalse(notSupplied.execute("test_plan",req).path("ok").asBoolean());
        assertNull(notSupplied.bestVerified);
    }
    @Test void ambiguousSpellingAndActualFieldsCannotTurnIntoLiterals()throws Exception{
        var ws=workspace(b->line(b.createSheet("单据"),1,"货号","数量"),"货号,ＳＫＵ,sku,数量\nA,2,3,2");
        var session=tools.new Session(ws,json.createArrayNode(),true,true,List.of(),"数量等于“SKU”");
        var patch="""
                {"steps":[{"op":"filter","name":"筛选","input":"来源1","field":"数量","fn":"eq","arg":"SKU","constant":false}],
                 "bindings":[{"sheet":"单据","cell":"A2","input":"筛选","field":"货号","mode":"rows"},
                             {"sheet":"单据","cell":"B2","input":"筛选","field":"数量","mode":"rows"}]}
                """;
        var ambiguous=session.execute("test_plan",patch);
        assertEquals("FIELD_NOT_FOUND",ambiguous.path("errorCode").asText(),ambiguous.toString());
        var exact=session.execute("test_plan",patch.replace("SKU","ＳＫＵ"));
        assertTrue(exact.path("ok").asBoolean(),exact.toString());
        assertFalse(session.bestVerified.plan().steps().get(0).constant());
    }
    @Test void stringNumbersOnlyChangeInsideNumericRangesAndKeepLeadingZeroCodes()throws Exception{
        var ws=workspace(b->{
            var s=b.createSheet("发运");
            line(s,1,"编号","数量","货位","单号");
            line(s,3,"总计","=SUM(B2:B2)","=COUNTA(C2:C2)","=COUNTA(D2:D2)");
            line(b.createSheet("汇总"),1,"=SUM(发运!$B$2:$B$2)");
        },"编号,数量,货位,单号\n001,\"1,200.50\",100,123456789012345678\n002,2,110,000014");
        var proposal=reply(ws,request(ws),proposed("发运","来源1","A2 编号","B2 数量","C2 货位","D2 单号"));
        var marks=json.readerForListOf(FlowLayout.Binding.class).<List<FlowLayout.Binding>>readValue(proposal.path("bindings"));
        var engine=new FlowEngine();
        engine.run(ws.basePlan(),ws.inputs());
        try(var filled=new XSSFWorkbook(new ByteArrayInputStream(new FlowLayout(ws.layoutBytes()).fill(engine,marks)))){
            var page=filled.getSheetAt(0);
            assertEquals(1202.5,page.getRow(3).getCell(1).getNumericCellValue());
            assertEquals(1202.5,filled.getSheetAt(1).getRow(0).getCell(0).getNumericCellValue());
            assertEquals("001",page.getRow(1).getCell(0).getStringCellValue());
            assertEquals("100",page.getRow(1).getCell(2).getStringCellValue());
            assertEquals("123456789012345678",page.getRow(1).getCell(3).getStringCellValue());
            assertEquals("000014",page.getRow(2).getCell(3).getStringCellValue());
        }
    }
    @Test void stepDiagnosticsUseMergedPositionsWithoutWorkbookValues()throws Exception{
        for(String code:List.of("DIVISION_BY_ZERO","INVALID_DATE","FORMULA_CALC_ERROR","FORMULA_UNSUPPORTED",
                "JOIN_RIGHT_DUPLICATE","JOIN_RIGHT_EMPTY","JOIN_LEFT_DUPLICATE")){
            var ws=workspace(b->b.createSheet("登记"),"编号,金额,日期\nA,5,隐私客户甲\nA,6,2026-02-01",
                    "编号,备注\nA,个人备注\n"+(code.equals("JOIN_RIGHT_EMPTY")?"":code.equals("JOIN_LEFT_DUPLICATE")?"B":"A")+",个人备注");
            var patch=json.createObjectNode();
            var steps=patch.putArray("steps");
            steps.addObject().put("name","排序").put("input","来源1").put("op","sort").put("field","金额").put("fn","asc");
            var step=steps.addObject().put("name","检查").put("input","排序");
            switch(code){
                case "DIVISION_BY_ZERO" -> step.put("op","calc").put("field","金额").put("fn","div").put("arg","0").put("constant",true).put("as","结果");
                case "INVALID_DATE" -> step.put("op","filter").put("field","日期").put("fn","gt").put("arg","2026-01-01").put("constant",true);
                case "FORMULA_CALC_ERROR","FORMULA_UNSUPPORTED" -> step.put("op","formula").put("as","结果").put("arg",
                        code.endsWith("ERROR")?"[金额]/0":"INDIRECT([金额])");
                default -> {
                    step.put("op","join").put("right","来源2").put("fn","oneToOne");
                    step.putArray("keys").add("编号");step.putArray("match").add("编号");
                }
            }
            for(String tool:List.of("dry_run_steps","test_plan")){
                var trial=tools.new Session(ws).execute(tool,patch.toString());
                ReferenceComparatorTest.safe(trial.toString());
                assertEquals(code,trial.path("errorCode").asText(),trial.toString());
                assertEquals(2,trial.path("failedStep").asInt());
                var error=trial.path("error").asText();
                assertTrue(error.contains("steps[1]."),error);
                if(code.equals("INVALID_DATE"))assertTrue(error.contains("第 3 列"));
                if(code.startsWith("FORMULA"))assertTrue(error.contains("calc"));
                assertFalse(FlowAssistant.trialIssue(error).matches("(?s).*[A-Za-z_].*"));
            }
        }
    }
}
