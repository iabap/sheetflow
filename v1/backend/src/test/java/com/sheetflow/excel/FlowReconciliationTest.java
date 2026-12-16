package com.sheetflow.excel;

import com.sheetflow.excel.FlowEngine.*;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

class FlowReconciliationTest {
    private static final List<String> KEYS = List.of("客户","付款参考","总账科目","凭证类型","凭证编号","凭证日期","反记帐");
    private static final List<String> MATCH = List.of("SAP代码","合同号","询证函编号");
    private static final String HEADER = String.join(",",KEYS)+",总帐金额,文本\n";

    private static Step reconcile(String mode) {
        return new Step("归属","reconcile","流水","底稿",KEYS,MATCH,null,"总帐金额",mode,"文本",false,"归属函",null,null);
    }
    private static Upload csv(String name, String text) {
        return new Upload(name+".csv", text.getBytes(StandardCharsets.UTF_8));
    }
    private static Preview run(String mode, String master, String... inputs) {
        var plan = new Plan(List.of(new Source("流水",null,1),new Source("底稿",null,1)),
                List.of(reconcile(mode)),List.of(new Output("结果","归属",null)),"",null);
        var files = new ArrayList<Upload>();
        for (String input : inputs) files.add(csv("流水"+files.size(),HEADER+input));
        return new FlowEngine().runWithStepResolver(plan,
                List.of(files,List.of(csv("底稿",String.join(",",MATCH)+"\n"+master))),()->{},
                (index,step,left,right)->{assertThat(right).isEqualTo(MATCH);return step;});
    }
    @Test void cleansBeforeAssignmentAndPairsReversalsOnlyWithinKnownContract() {
        var result = run("matched","A,C1,01\nA,C2,02\nB,C1,03\n", """
                A,C1,1,SA,1,2026-03-01,,18,调
                A,C2,2,SA,2,2026-03-01,,-18,调
                A,C1,1,AB,3,2026-03-02,,22,清
                A,C2,2,DZ,3,2026-03-02,,-22,清
                A,C1,1,DA,4,2026-03-02,,23,清
                A,C1,2,DA,4,2026-03-02,,-23,清
                A,C1,1,RV,5,2026-03-02,,31,
                A,C1,1,RV,5,2026-03-02,,-31,
                A,C1,1,RV,6,2026-03-03,,100,开票
                A,C1,1,RV,7,2026-03-03,X,-100,反记账
                A,C1,1,RV,8,2026-03-03,,120,开票
                A,C2,1,RV,9,2026-03-03,X,-120,不同合同
                B,C1,1,SA,1,2027-01-01,,18,未来流水
                A,C1,1,RV,10,2026-03-04,,1,只确认税金
                A,C1,1,RV,11,2026-03-05,,-1,冲销提前开票已确认销项
                """);
        assertThat(result.error()).isNull();
        var out = result.outputs().get(0);
        assertThat(out.rows()).extracting(r->r.values().get(7)).containsExactly("120","-120","18");
        assertThat(out.rows()).extracting(r->r.values().get(9)).containsExactly("01","02","03");
        assertThat(out.notes().get(0)).contains("减少 12 行");
    }

    @Test void restoresOnlyFullyBalancedInvoiceAdjustment() {
        var result = run("matched","A,C1,01\nB,C2,02\n","""
                A,C1,1122010020,RV,1,2026-01-01,,13,销售（只确认税金应收）
                A,C1,1122010020,RV,2,2026-01-02,,100,提前开票未确认应收账款
                B,C2,1122010020,RV,1,2026-01-01,,13,销售（只确认税金应收）
                B,C2,1122010020,RV,2,2026-01-02,,99,提前开票未确认应收账款
                """);
        assertThat(result.error()).isNull();
        var out = result.outputs().get(0);
        assertThat(out.rows()).extracting(r->r.values().get(7)).containsExactly("113","13","99");
        assertThat(out.rows().get(0).values().get(8)).isEqualTo("销售");
    }

    @Test void usesOnlyUnambiguousMemoCodesAndRetainsSourceFilesAndActualGroupEvidence() {
        String master = "A,X-1,01\nA,X-1,01\nA,X-10,02\nA,X-2,01\nA,X-3,03\nB,C,01\n";
        String one = "A,,1,RV,1,2027-01-01,,9,收到X-10款\nA,,1,RV,2,2027-01-01,,8,X-1 和 X-10\n";
        String two = "A,X-1,1,RV,3,2027-01-01,,7,收到X-10款\nB,other,1,RV,4,2027-01-01,,6,未匹配\n";
        var result = run("matched",master,one,two);
        assertThat(result.error()).isNull();
        var rows = result.outputs().get(0).rows();
        assertThat(rows).extracting(r->r.values().get(1)).containsExactly("X-10","X-1");
        assertThat(rows).extracting(r->r.values().get(9)).containsExactly("02","01");
        assertThat(rows.get(0).origins()).extracting(Origin::file).containsExactly("流水0.csv","底稿.csv");
        assertThat(rows.get(1).origins()).extracting(Origin::file).containsExactly("流水1.csv","底稿.csv");
        var fallback = run("fallback",master,one,two);
        assertThat(fallback.error()).isNull();
        var out = fallback.outputs().get(0);
        assertThat(out.rows()).extracting(r->r.values().get(9)).containsExactly("02","03","03","01","03");
        assertThat(out.notes()).anySatisfy(note->assertThat(note).contains("回退","跨组重复 2 行"));
    }

    @Test void rejectsAmbiguousAssignmentInvalidAmountsAndLargeFallbackBeforeExpansion() {
        String input = "A,C1,1,RV,1,2026-02-01,,10,销售\n";
        assertThat(run("matched","A,C1,01\nA,C1,02\n",input).error()).contains("多个分组");
        assertThat(run("other","A,C1,01\n",input).error()).contains("仅保留匹配");
        assertThat(run("matched","A,C1,01\n",input.replace(",10,",",坏值,")).error()).contains("总帐金额");
        var master = new StringBuilder();
        for(int i=0;i<500;i++)master.append("A,X").append(i).append(",G").append(i).append("\n");
        assertThat(run("fallback",master.toString(),input.repeat(401)).error()).contains("分配流水后");
    }
}
