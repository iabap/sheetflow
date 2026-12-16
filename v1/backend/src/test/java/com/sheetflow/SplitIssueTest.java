package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sheetflow.excel.FlowEngine.*;
import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;

class SplitIssueTest {
    @TempDir Path root;
    private final ObjectMapper json=new ObjectMapper();
    private final AgentTools tools=new AgentTools(json,null);
    private AgentTools.Session session(String... csv)throws IOException{
        var sources=new ArrayList<Source>();
        var files=new ArrayList<List<AgentWorkspaceService.Stored>>();
        for(int i=0;i<csv.length;i++){
            sources.add(new Source("本地表"+(i+1),"",1));
            var file=Files.writeString(root.resolve(i+".csv"),csv[i]);
            files.add(List.of(new AgentWorkspaceService.Stored("秘密文件.csv",file)));
        }
        var plan=new Plan(sources,List.of(),List.of(new Output("导出","本地表1",List.of())),"",List.of());
        var ws=new AgentWorkspaceService.Workspace("test","actor","A",plan,files,null,null,null,0,Instant.now(),Instant.now());
        return tools.new Session(ws,json.createArrayNode(),false,true);
    }
    private static JsonNode issue(AgentTools.Session session,String patch){
        var result=session.execute("test_plan",patch);
        assertThat(result.path("errorCode").asText()).as(result.toString()).isEqualTo("SPLIT_EMPTY");
        assertThat(result.toString()).doesNotContain("秘密文件","本地表","私人备注","原始数据","私有步骤");
        assertThat(session.bestVerified).isNull();
        assertThat(result.get("splitIssue")).isEqualTo(session.lastSplitIssue);
        assertThat(session.lastSplitPatch).isNotNull();
        return result.get("splitIssue");
    }
    @Test void firstActualBlockerIsNotNecessarilyFirstSourceAndAllRowsAreMeasured()throws Exception{
        var session=session("组,说明\nK,原始数据\n,私人备注\n",
                "编号,说明\n"+"K,原始数据\n".repeat(40)+",私人备注\n,私人备注\n");
        var first=issue(session,"""
                {"split":{"input":"本地表2","field":"编号","keys":{"本地表1":"组"}}}
                """);
        assertThat(first.path("source").asInt()).isEqualTo(2);
        assertThat(first.path("stage").asInt()).isEqualTo(2);
        assertThat(first.has("step")).isFalse();
        assertThat(first.path("primary").asBoolean()).isTrue();
        assertThat(first.path("blankRows").asInt()).isEqualTo(2);
        assertThat(first.path("rowCount").asInt()).isEqualTo(42);
        assertThat(first.path("field").asText()).isEqualTo("编号");
        assertThat(first.path("message").asText()).contains("主表","第 2 张来源表","编号","42 行","2 行","表尾");
        assertThat(first.path("canFilter").asBoolean()).isTrue();
        session.execute("test_plan","not json");
        assertThat(session.lastSplitIssue).isNull();
        assertThat(session.lastSplitPatch).isNull();
    }
    @Test void mappedDetailIsDistinctFromPrimaryAndPatchIsAlignedOnlyInSession()throws Exception{
        var session=session("组,金额\nK,10\n,15\n","编号,说明\nK,原始数据\n");
        var detail=issue(session,"""
                {"steps":[{"name":"私有步骤","op":"formula","input":"本地表1","arg":"=[金 额]*2","as":"合计"}],
                 "split":{"input":"本地表2","field":"编号","keys":{"本地表1":"组"}}}
                """);
        assertThat(detail.path("primary").asBoolean()).isFalse();
        assertThat(detail.path("source").asInt()).isOne();
        assertThat(detail.path("cause").asText()).isEqualTo("SOURCE_BLANK");
        assertThat(detail.path("message").asText()).contains("明细表","组");
        assertThat(session.lastSplitPatch.at("/steps/0/arg").asText()).isEqualTo("=[金额]*2");
        var next=session.execute("test_plan","""
                {"outputs":[{"sheet":"再试算","input":"本地表2","columns":[]}]}
                """);
        assertThat(next.path("ok").asBoolean()).as(next.toString()).isTrue();
        assertThat(session.lastSplitIssue).isNull();
        assertThat(session.lastSplitPatch).isNull();
    }
    @Test void reusesTheVerifiedFilterAndRechecksMappedDetailsWithoutChangingGroupOrFilename()throws Exception{
        var main=new StringBuilder("编号,客户\n");
        var details=new StringBuilder("分组,金额\n");
        for(int i=1;i<=33;i++){
            main.append(i).append(",C").append(Math.min(i,31)).append("\n");
            details.append(i).append(",10\n");
        }
        var session=session(main+",合计\n",details+",330\n");
        var first=issue(session,"""
                {"steps":[{"name":"有效编号","op":"filter","input":"本地表1","field":"编号","fn":"notEmpty"}],
                 "outputs":[{"sheet":"抬头","input":"有效编号"},{"sheet":"明细","input":"本地表2"}],
                 "split":{"input":"本地表1","field":"编号","pattern":"函件_{分组}","keys":{"本地表2":"分组"}}}
                """);
        var proposal=BlankSplitRecovery.suggest(session.ws.basePlan(),session.lastSplitPatch,first);
        assertThat(proposal.patch().get("steps").size()).isEqualTo(1);
        assertThat(proposal.patch().at("/split/input").asText()).isEqualTo("有效编号");
        assertThat(session.lastSplitPatch.at("/split/input").asText()).isEqualTo("本地表1");
        var second=issue(session,proposal.patch().toString());
        assertThat(second.path("source").asInt()).isEqualTo(2);
        var revised=BlankSplitRecovery.suggest(session.ws.basePlan(),session.lastSplitPatch,second);
        assertThat(revised.patch().get("steps").size()).isEqualTo(2);
        assertThat(revised.patch().at("/split/pattern").asText()).isEqualTo("函件_{分组}");
        assertThat(revised.patch().at("/split/field").asText()).isEqualTo("编号");
        assertThat(revised.patch().at("/split/keys").path(revised.patch().at("/outputs/1/input").asText()).asText()).isEqualTo("分组");
        var trial=session.execute("test_plan",revised.patch().toString());
        assertThat(trial.at("/splitSummary/fileCount").asInt()).as(trial.toString()).isEqualTo(33);
    }
    @Test void generatedSubtotalsAfterSortNeverAuthorizeRowRemoval()throws Exception{
        var session=session("组,客户,金额,摘要\nA,C1,80,私人备注\nB,C2,65,原始数据\n");
        var detail=issue(session,"""
                {"steps":[{"name":"逐笔","op":"ledger","input":"本地表1","keys":["客户"],"field":"金额","arg":"摘要"},
                          {"name":"私有步骤","op":"sort","input":"逐笔","field":"客户","fn":"asc"}],
                 "outputs":[{"sheet":"导出","input":"私有步骤","columns":[]}],
                 "split":{"input":"本地表1","field":"组"}}
                """);
        assertThat(detail.path("stage").asInt()).isEqualTo(3);
        assertThat(detail.path("step").asInt()).isEqualTo(2);
        assertThat(detail.path("cause").asText()).isEqualTo("SUBTOTAL");
        assertThat(detail.path("subtotalRows").asInt()).isEqualTo(2);
        assertThat(detail.path("canFilter").asBoolean()).isFalse();
        assertThat(BlankSplitRecovery.suggest(session.ws.basePlan(),session.lastSplitPatch,detail)).isNull();
    }
    @Test void distinguishesBlankMatchedValuesFromTrueLeftJoinMisses()throws Exception{
        var session=session("编号,说明\nA,原始数据\n","客户,说明\nX,原始数据\nY,原始数据\nZ,原始数据\n","代码,分组\nX,A\nY,\n");
        var detail=issue(session,"""
                {"steps":[{"name":"私有步骤","op":"join","input":"本地表2","right":"本地表3","keys":["客户"],"match":["代码"]}],
                 "outputs":[{"sheet":"导出","input":"私有步骤"}],
                 "split":{"input":"本地表1","field":"编号","keys":{"私有步骤":"分组"}}}
                """);
        assertThat(detail.path("step").asInt()).isOne();
        assertThat(detail.path("blankRows").asInt()).isEqualTo(2);
        assertThat(detail.path("unmatchedRows").asInt()).isOne();
        assertThat(detail.path("cause").asText()).isEqualTo("JOIN");
        assertThat(detail.path("canFilter").asBoolean()).isFalse();
        assertThat(BlankSplitRecovery.suggest(session.ws.basePlan(),session.lastSplitPatch,detail)).isNull();
    }
    @Test void onlyUniqueDirectNonEmptyFilterWithUsableRowsIsACandidate()throws Exception{
        String patch="""
                {"steps":[{"name":"其他","op":"filter","input":"本地表1","field":"说明","fn":"notEmpty"},
                          {"name":"有效","op":"filter","input":"本地表1","field":"组","fn":"notEmpty"}],
                 "split":{"input":"本地表1","field":"组"}}
                """;
        var session=session("组,说明\nA,原始数据\n,私人备注\n");
        var direct=issue(session,patch);
        assertThat(direct.path("cause").asText()).isEqualTo("FILTER_BYPASSED");
        assertThat(direct.path("filterStep").asInt()).isEqualTo(2);
        assertThat(direct.path("filterUsable").asBoolean()).isTrue();
        assertThat(direct.path("canFilter").asBoolean()).isFalse();
        var ambiguous=issue(session,patch.replace("说明","组"));
        assertThat(ambiguous.has("filterStep")).isFalse();
        assertThat(ambiguous.path("filterUsable").asBoolean()).isFalse();
        assertThat(ambiguous.path("canFilter").asBoolean()).isFalse();
        var empty=session("组,说明\n,原始数据\n,私人备注\n");
        assertThat(issue(empty,patch).path("filterUsable").asBoolean()).isFalse();
        assertThat(issue(empty,"""
                {"split":{"input":"本地表1","field":"组"}}
                """).path("canFilter").asBoolean()).isFalse();
    }
    @Test void aFilterOnTheAncestorDoesNotApplyToAnotherDerivedInput()throws Exception{
        var session=session("组,说明\n,私人备注\nA,原始数据\n");
        var detail=issue(session,"""
                {"steps":[{"name":"筛好","op":"filter","input":"本地表1","field":"组","fn":"notEmpty"},
                          {"name":"排序","op":"sort","input":"本地表1","field":"说明","fn":"asc"}],
                 "outputs":[{"sheet":"结果","input":"排序"}],
                 "split":{"input":"排序","field":"组"}}
                """);
        assertThat(detail.path("cause").asText()).isEqualTo("DERIVED_BLANK");
        assertThat(detail.has("filterStep")).isFalse();
        assertThat(detail.path("canFilter").asBoolean()).isFalse();
        assertThat(BlankSplitRecovery.suggest(session.ws.basePlan(),session.lastSplitPatch,detail)).isNull();
        assertThat(detail.path("message").asText()).doesNotContain("表尾");
    }
}
