package com.sheetflow.excel;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.FlowLayout.Binding;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class TrialAuditTest {
    private static final Source A=new Source("来源一",null,1),B=new Source("来源二",null,1);
    private static List<List<Upload>> files(String... tables){
        var result=new ArrayList<List<Upload>>();
        for(var s:tables)result.add(List.of(new Upload("测试.csv",s.getBytes(StandardCharsets.UTF_8))));
        return result;
    }
    private static Output out(String from){return new Output("输出",from,List.of());}
    private static FlowLayout layout()throws Exception{
        try(var wb=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=wb.createSheet("表");
            sheet.createRow(0).createCell(0).setCellValue("明细");
            sheet.createRow(8).createCell(4).setCellValue("末尾");
            wb.write(out);
            return new FlowLayout(out.toByteArray());
        }
    }
    private static Step ledger(String input,List<String> keys){
        return new Step("逐笔","ledger",input,null,keys,null,null,"金额",null,"摘要",false,null,null,null);
    }
    @Test void fallbackEvidenceFollowsOnlyActualRenderedRowsAcrossEveryFile()throws Exception{
        var reconcile=new Step("分配","reconcile",A.name(),B.name(),
                List.of("客户","付款参考","科目","类别","凭证","日期","反记账"),List.of("客户","合同号","组"),
                null,"金额","fallback","摘要",false,"归属组",null,null);
        var ledger=ledger("分配",List.of("归属组","客户","付款参考"));
        var select=new Step("选择","select","逐笔",null,null,null,
                List.of(new Column("归属组","组",null),new Column("摘要","说明",null),new Column("借方","入账",null)),
                null,null,null,false,null,null,null);
        var plan=new Plan(List.of(A,B),List.of(reconcile,ledger,select),List.of(out("选择")),"",List.of(
                new Binding("表","B2","选择","说明","rows"),new Binding("表","C2","选择","入账","rows")),
                new FlowBatch.Split(B.name(),"组",null,null));
        var inputs=files("""
                客户,付款参考,科目,类别,凭证,日期,反记账,金额,摘要
                A,HT1,1,RV,01,2027-01-01,,9,普通小计
                A,HT1,1,SA,02,2027-01-02,,30,重分类
                A,HT1,1,SA,03,2027-01-02,,-30,重分类
                ""","客户,合同号,组\nA,HT1,G1\nA,HT2,G2\nB,HT3,G3\n");
        var engine=new FlowEngine();
        var full=engine.run(plan,inputs);
        assertThat(full.error()).isNull();
        var batch=new FlowBatch(engine,plan,layout());
        var trial=batch.preview(full,2);
        var report=TrialAudit.inspect(plan,engine,trial,batch,true);
        assertThat(report.status()).isEqualTo("REVIEW");
        assertThat(report.fileCount()).isEqualTo(3);
        assertThat(report.groupCount()).isEqualTo(3);
        assertThat(report.detailRows()).isEqualTo(2);
        assertThat(report.subtotalRows()).isEqualTo(2);
        assertThat(report.emptyDetailFiles()).isEqualTo(1);
        assertThat(report.details().get(0).row()).isEqualTo(2);
        assertThat(report.duplicateRows()).isOne();
        assertThat(report.fallbackGroups()).isOne();
        assertThat(report.fallbackRows()).isOne();
        assertThat(report.checks()).extracting(TrialAudit.Check::before).containsExactly("9","18");
        assertThat(report.checks()).extracting(TrialAudit.Check::difference).containsOnly("0");
        assertThat(TrialAudit.inspect(plan,engine,batch.preview(full,0),batch,true)).isEqualTo(report);
        var response=new ObjectMapper().valueToTree(new TrialAudit.Response(trial,report));
        assertThat(response.path("index").asInt()).isEqualTo(2);
        assertThat(response.path("files").size()).isEqualTo(3);
        assertThat(response.at("/files/0").has("sums")).isFalse();
        assertThat(response.at("/report/detailRows").asInt()).isEqualTo(2);
        assertThat(response.path("report").toString()).doesNotContain("普通小计","HT1","测试.csv","G1");

        var filtered=new FlowEngine(new RuntimeOverrides.Overrides(Map.of(),false,false,Set.of("G2")));
        var filteredPreview=filtered.run(plan,inputs);
        var reduced=new FlowBatch(filtered,plan,layout());
        var actual=TrialAudit.inspect(plan,filtered,reduced.preview(filteredPreview,0),reduced,true);
        assertThat(actual.fileCount()).isEqualTo(2);
        assertThat(actual.detailRows()).isOne();
        assertThat(actual.fallbackRows()).isZero();
        assertThat(actual.duplicateRows()).isZero();
    }
    @Test void complementaryFiltersCheckTheWholeAndDoNotRequireEqualCategoryTotals()throws Exception{
        var sent=new Step("已出","filter",A.name(),null,null,null,null,"日期","notEmpty",null,true,null,null,null);
        var waiting=new Step("待出","filter",A.name(),null,null,null,null,"日期","empty",null,true,null,null,null);
        var plan=new Plan(List.of(A),List.of(sent,waiting),List.of(out(A.name())),"",List.of(
                new Binding("表","A3","已出","金额","sum"),new Binding("表","A4","待出","金额","sum")),
                new FlowBatch.Split(A.name(),"分店",null,null));
        var engine=new FlowEngine();
        var full=engine.run(plan,files("分店,金额,日期\n甲,10,2026-03-03\n甲,16,\n乙,20,2026-04-05\n"));
        assertThat(full.error()).isNull();
        var batch=new FlowBatch(engine,plan,layout());
        var report=TrialAudit.inspect(plan,engine,batch.preview(full,0),batch,true);
        assertThat(report.status()).isEqualTo("CHECKED");
        assertThat(report.warnings()).isEmpty();
        assertThat(report.checks()).hasSize(1);
        assertThat(report.checks().get(0).before()).isEqualTo("46");
        assertThat(report.checks().get(0).after()).isEqualTo("46");
    }
    @Test void equalAndOppositePerFileDifferencesDoNotCancelAndAbsentValuesAreNotZero()throws Exception{
        var plan=new Plan(List.of(A,B),List.of(),List.of(out(A.name())),"",List.of(
                new Binding("表","A3",A.name(),"金额","sum"),new Binding("表","A4",B.name(),"金额","sum"),
                new Binding("表","B3",A.name(),"金额","sum"),new Binding("表","C3",A.name(),"费用","sum")),
                new FlowBatch.Split(A.name(),"分店",null,null));
        var engine=new FlowEngine();
        var full=engine.run(plan,files("分店,金额,费用\n甲,10,17\n乙,20,19\n丙,0,15\n","分店,金额\n甲,11\n乙,19\n"));
        assertThat(full.error()).isNull();
        var batch=new FlowBatch(engine,plan,layout());
        var report=TrialAudit.inspect(plan,engine,batch.preview(full,0),batch,true);
        assertThat(report.detailRows()).isNull();
        assertThat(report.emptyDetailFiles()).isNull();
        assertThat(report.status()).isEqualTo("REVIEW");
        assertThat(report.checks()).hasSize(1);
        var check=report.checks().get(0);
        assertThat(check.totalGroups()).isEqualTo(2);
        assertThat(check.matchedGroups()).isZero();
        assertThat(check.difference()).isEqualTo("0");
        assertThat(check.after()).isEqualTo("30");
        assertThat(report.warnings()).anyMatch(w->w.contains("缺少明细"));
        assertThat(report.warnings()).anyMatch(w->w.contains("抵消"));
    }
    @Test void groupingAndNestedSubtotalsUseAllRowsWithExactDecimals(){
        var group=new Step("分店汇总","group",A.name(),null,List.of("区域","分店","说明"),null,
                List.of(new Column("销售额","汇总金额","sum")),null,null,null,false,null,null,null);
        var subtotal=new Step("两级小计","subtotal","分店汇总",null,List.of("区域","分店"),List.of("汇总金额"),
                null,"说明",null,null,false,null,null,null);
        var plan=new Plan(List.of(A),List.of(group,subtotal),List.of(out("两级小计")),"",List.of());
        var csv=new StringBuilder("区域,分店,销售额,说明\n");
        for(int n=0;n<36;n++)csv.append("南区,G").append(n).append(",0.00000001,订单\n");
        csv.append("南区,G0,9007199254740993,订单\n");
        var engine=new FlowEngine();
        var trial=engine.run(plan,files(csv.toString()));
        assertThat(trial.error()).isNull();
        assertThat(trial.outputs().get(0).rows()).hasSize(30);
        var report=TrialAudit.inspect(plan,engine,trial,null,false);
        assertThat(report.status()).isEqualTo("CHECKED");
        assertThat(report.fileCount()).isOne();
        assertThat(report.groupCount()).isZero();
        assertThat(report.detailRows()).isEqualTo(36);
        assertThat(report.subtotalRows()).isEqualTo(37);
        assertThat(report.checks()).hasSize(2);
        assertThat(report.checks()).extracting(TrialAudit.Check::matchedGroups).containsOnly(36);
        assertThat(report.checks()).extracting(TrialAudit.Check::after).containsOnly("9007199254740993.00000036");
    }
    @Test void ordinaryJoinDetectsCrossGroupCopiesAndIgnoresReusedLookupRows()throws Exception{
        var join=new Step("关联","join",A.name(),B.name(),List.of("代码"),List.of("客户"),
                null,null,"manyToMany",null,false,null,null,null);
        var plan=new Plan(List.of(A,B),List.of(join),List.of(out(join.name())),"",List.of(),
                new FlowBatch.Split("关联","组",null,null));
        var engine=new FlowEngine();
        var full=engine.run(plan,files("代码,金额\nX,100\nY,15\nY,25\n","客户,组\nX,A\nX,A\nX,B\nY,C\n"));
        var batch=new FlowBatch(engine,plan,null);
        var report=TrialAudit.inspect(plan,engine,batch.preview(full,0),batch,false);
        assertThat(report.duplicateRows()).isOne();
        assertThat(report.fallbackRows()).isNull();
        assertThat(report.status()).isEqualTo("REVIEW");
    }
    @Test void unrelatedStepsAndFailedTrialsCannotYieldPositiveEvidence(){
        var plan=new Plan(List.of(A),List.of(ledger(A.name(),List.of("编号"))),List.of(out(A.name())),"",List.of());
        var engine=new FlowEngine();
        var full=engine.run(plan,files("编号,金额,摘要\nA,30,小计\n"));
        var report=TrialAudit.inspect(plan,engine,full,null,false);
        assertThat(report.status()).isEqualTo("UNVERIFIED");
        assertThat(report.detailRows()).isOne();
        assertThat(report.subtotalRows()).isZero();
        assertThat(report.checks()).isEmpty();
        assertThat(report.warnings()).isEmpty();
        assertThat(new ObjectMapper().valueToTree(full).has("report")).isFalse();
        var failed=new FlowEngine();
        var result=failed.run(plan,files("编号,金额,摘要\nA,无效,说明\n"));
        var error=TrialAudit.inspect(plan,failed,result,null,false);
        assertThat(error.status()).isEqualTo("ERROR");
        assertThat(error.fileCount()).isNull();
        assertThat(error.checks()).isEmpty();
    }
}
