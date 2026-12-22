package com.sheetflow.excel;

import com.sheetflow.excel.FlowEngine.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.io.*;
import static org.assertj.core.api.Assertions.assertThat;

class FlowEngineTest {
    private static Upload book(String name, Object[]... rows) throws IOException {
        try(var b=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var s=b.createSheet("数据");
            for(int i=0;i<rows.length;i++){
                var r=s.createRow(i);
                for(int j=0;j<rows[i].length;j++){
                    Object value=rows[i][j];
                    if(value instanceof Number n)r.createCell(j).setCellValue(n.doubleValue());
                    else if(value!=null)r.createCell(j).setCellValue(value.toString());
                }
            }
            b.write(out);return new Upload(name,out.toByteArray());
        }
    }
    private static Plan plan(String steps,String outputs) throws IOException {
        return new ObjectMapper().readValue("""
            {"sources":[{"name":"A","header":1},{"name":"B","header":1}],"steps":[%s],"outputs":[%s]}
            """.formatted(steps,outputs),Plan.class);
    }
    private static final String JOIN="""
        {"op":"join","input":"A","right":"B","name":"C","keys":["货号"],"match":["代码"]}
        """;
    private static final String OUT="""
        {"sheet":"结果","input":"C","columns":[]}
        """;
    private static Upload products() throws IOException {
        return book("货品.xlsx",new Object[]{"货号","成本"},new Object[]{"01",0.1},new Object[]{"02",0.2});
    }
    @Test void numberIssueCountsRawValuesWithoutApplyingOrChangingOverrides()throws IOException{
        var source=book("秘密文件.xlsx",new Object[]{"行","金额"},new Object[]{1,null},new Object[]{2,"   "},
                new Object[]{3,"\u00a0"},new Object[]{4,"1,234.56"},new Object[]{5,"￥1,234 元"},
                new Object[]{6,"1 23"},new Object[]{7,"-20元"},new Object[]{8,"隐私客户甲"},new Object[]{9,"1,23"});
        var plan=new Plan(List.of(new Source("表","",1)),List.of(),List.of(new Output("结果","表",List.of())),null,List.of());
        for(boolean clean:List.of(false,true)){
            var engine=new FlowEngine(new RuntimeOverrides.Overrides(Map.of(),clean));
            assertThat(engine.run(plan,List.of(List.of(source))).error()).isNull();
            assertThat(engine.numberIssue("表","金额")).isEqualTo(new NumberIssue(9,3,5,3));
            assertThat(engine.hasCleanableNumber()).isFalse();
        }
    }
    @Test void detectsHeaderAndAllowsReviewWithoutDiscardingDuplicates() throws IOException {
        var input=book("价格.xlsx",new Object[]{"价目表"},new Object[]{"编号","价格"},new Object[]{"01","10"});
        var hint=FlowEngine.inspect(input,null,null).get(0);
        assertThat(hint.header()).isEqualTo(2);
        assertThat(hint.fields()).containsExactly("编号","价格");
        var changed=FlowEngine.inspect(input,0,1).get(0);
        assertThat(changed.fields()).containsExactly("价目表");
        assertThat(changed.rowCount()).isEqualTo(2);
        assertThat(changed.preview()).containsExactly(new PreviewRow(2,List.of("编号")),new PreviewRow(3,List.of("01")));
        var bad=book("重复.xlsx",new Object[]{"价格","价格"},new Object[]{"01","10"});
        assertThat(FlowEngine.inspect(bad,null,null).get(0).warning()).contains("重复列");
    }
    @Test void inspectsMasterWorkpapersWithEvaluatedBalancesAndLimitedPreview() throws IOException {
        var contracts=FlowEngine.inspect(new Upload("导入底稿.xlsx",FlowMasterExample.contracts()),null,null).get(0);
        assertThat(contracts.header()).isEqualTo(2);
        assertThat(contracts.rowCount()).isEqualTo(7);
        assertThat(contracts.preview()).extracting(PreviewRow::row).containsExactly(3,4,5,6,7,8,9);
        int balance=contracts.fields().indexOf("应收账款余额");
        assertThat(contracts.preview()).extracting(r->r.values().get(balance))
                .containsExactly("100000","300000","20000","200000","200000","350000","1170000");

        var ledger=FlowEngine.inspect(new Upload("FBL5N客户明细账.xlsx",FlowMasterExample.ledger()),null,null).get(0);
        assertThat(ledger.header()).isEqualTo(1);
        assertThat(ledger.rowCount()).isEqualTo(13);
        assertThat(ledger.preview()).hasSize(10);
        assertThat(ledger.preview().get(0).values()).hasSize(13).contains("BFGY25010211");
        assertThat(ledger.preview().get(9).row()).isEqualTo(11);
    }
    @Test void inspectionSkipsBlanksAndKeepsOtherSheetsReadableWithUnsupportedFormulas() throws IOException {
        try(var b=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=b.createSheet("明细");
            var header=sheet.createRow(0);
            header.createCell(0).setCellValue("编号");
            header.createCell(2).setCellValue("金额");
            sheet.createRow(1).createCell(0).setCellValue("  ");
            sheet.createRow(3).createCell(2).setCellValue(42);
            var other=b.createSheet("其他");
            other.createRow(0).createCell(0).setCellValue("公式");
            other.createRow(1).createCell(0).setCellFormula("RAND()");
            b.write(out);
            var hints=FlowEngine.inspect(new Upload("数据.xlsx",out.toByteArray()),null,null);
            assertThat(hints.get(0).rowCount()).isEqualTo(1);
            assertThat(hints.get(0).preview()).containsExactly(new PreviewRow(4,List.of("","42")));
            assertThat(hints.get(1).preview()).containsExactly(new PreviewRow(2,List.of("—")));
        }
    }
    @Test void dedupThenNumericSortKeepsLastSourceAndBlanksAtEnd() throws IOException {
        var prices=book("报价.xlsx",new Object[]{"单号","价格"},new Object[]{"A",3},new Object[]{"B",2},
                new Object[]{"A",11},new Object[]{"C",null});
        var request=plan("""
            {"name":"唯一","op":"dedup","input":"A","keys":["单号"],"fn":"last"},
            {"name":"C","op":"sort","input":"唯一","field":"价格","fn":"numDesc"}
            """,OUT);
        var preview=new FlowEngine().run(request,List.of(List.of(prices),List.of(products())));
        assertThat(preview.error()).isNull();
        var result=preview.outputs().get(0).rows();
        assertThat(result).extracting(r->r.values().get(1)).containsExactly("11","2","");
        assertThat(result.get(0).origins().get(0).row()).isEqualTo(4);
    }
    @Test void multiFileGroupAndJoinRetainDecimalAndOrigins() throws Exception {
        var engine=new FlowEngine();
        var plan=plan("""
            {"op":"group","input":"A","name":"汇总","keys":["货号"],"metrics":[{"field":"成本","as":"合计","fn":"sum"}]},
            """+JOIN.replace("\"A\"","\"汇总\""),OUT);
        var res=engine.run(plan,List.of(List.of(products(),book("二月.xlsx",new Object[]{"成本","货号"},new Object[]{0.2,"01"})),
                List.of(book("名称.xlsx",new Object[]{"代码","名称"},new Object[]{"01","商品"}))));
        assertThat(res.error()).isNull();
        var lines=res.outputs().get(0).rows();
        assertThat(lines.get(0).values()).containsExactly("01","0.3","商品");
        assertThat(lines.get(0).origins()).extracting(Origin::file).containsExactly("货品.xlsx","二月.xlsx","名称.xlsx");
        assertThat(lines.get(1).values()).containsExactly("02","0.2","");
        assertThat(res.stages().get(3).notes().get(0)).contains("未匹配 1");
        try(var result=new XSSFWorkbook(new ByteArrayInputStream(engine.export()))){
            assertThat(result.getSheet("结果").getRow(1).getCell(1).getRawValue()).isEqualTo("0.3");
        }
    }
    @Test void rejectsDuplicateMatchesOnEitherSideAndSameFileTwice() throws Exception {
        var a=products();
        var b=book("名册.xlsx",new Object[]{"代码"},new Object[]{"01"});
        var dup=book("名册.xlsx",new Object[]{"代码"},new Object[]{"01"},new Object[]{"01"});
        assertThat(new FlowEngine().run(plan(JOIN,OUT),List.of(List.of(a,a),List.of(b))).error()).contains("相同文件");
        var right=new FlowEngine().run(plan(JOIN,OUT),List.of(List.of(a),List.of(dup)));
        assertThat(right.stages()).hasSize(2);
        assertThat(right.error()).contains("右表关联键重复");
        var left=book("左.xlsx",new Object[]{"货号"},new Object[]{"01"},new Object[]{"01"});
        assertThat(new FlowEngine().run(plan(JOIN,OUT),List.of(List.of(left),List.of(b))).error()).contains("左表存在重复");
    }
    @Test void appendSelectComputeFilterAndClassify() throws Exception {
        var engine=new FlowEngine();
        var result=engine.run(plan("""
            {"op":"select","input":"B","name":"改名","metrics":[{"field":"单价","as":"成本"},{"field":"代码","as":"货号"}]},
            {"op":"append","input":"A","right":"改名","name":"合并"},
            {"op":"calc","input":"合并","name":"乘法","field":"成本","fn":"mul","constant":true,"arg":"10","as":"金额"},
            {"op":"filter","input":"乘法","name":"筛选","field":"金额","fn":"ne","constant":true,"arg":"1.00"},
            {"op":"if","input":"筛选","name":"C","field":"金额","fn":"gt","constant":true,"arg":"2","yes":"高","no":"低","as":"分类"}
            """,OUT),List.of(List.of(products()),List.of(book("其他.xlsx",new Object[]{"代码","单价"},new Object[]{"03",0.3}))));
        assertThat(result.error()).isNull();
        assertThat(result.outputs().get(0).rows()).extracting(Line::values)
                .containsExactly(List.of("02","0.2","2","低"),List.of("03","0.3","3","高"));
    }
    @Test void malformedCalculationsOrIncompleteFilesCannotProduceOutput() throws Exception {
        var files=List.of(List.of(products()),List.of(products()));
        var p=plan("""
            {"op":"calc","input":"A","name":"C","field":"成本","fn":"div","constant":true,"arg":"0","as":"结果"}
            """,OUT);
        var result=new FlowEngine().run(p,files);
        assertThat(result.error()).contains("除数为零");
        assertThat(result.outputs()).isEmpty();
        assertThat(new FlowEngine().run(p,List.of(List.of(products()),List.of())).error()).contains("工作簿");
        assertThat(new FlowEngine().run(plan("{\"op\":\"script\",\"name\":\"C\",\"input\":\"A\"}",OUT),files).error()).contains("未知加工步骤");
    }

    @Test void explicitJoinCardinalityPreservesPairsAndUnmatchedRows() throws Exception {
        var left=book("A.xlsx",new Object[]{"货号","成本"},new Object[]{"01",1},new Object[]{"01",2});
        var right=book("B.xlsx",new Object[]{"代码","备注"},new Object[]{"01","甲"},new Object[]{"01","乙"});
        var engine=new FlowEngine();
        var multi=JOIN.replace("\"op\"","\"fn\":\"manyToMany\",\"op\"");
        var result=engine.run(plan(multi,OUT),List.of(List.of(left),List.of(right)));
        assertThat(result.error()).isNull();
        assertThat(result.outputs().get(0).rows()).extracting(Line::values).containsExactly(
                List.of("01","1","甲"),List.of("01","1","乙"),List.of("01","2","甲"),List.of("01","2","乙"));
        assertThat(result.outputs().get(0).rows().get(3).originCount()).isEqualTo(2);
        assertThat(engine.outputView().sheets().get(0).lines()).hasSize(5);
        var single=plan(multi.replace("manyToMany","oneToMany"),OUT);
        assertThat(new FlowEngine().run(single,List.of(List.of(left),List.of(right))).error()).contains("左表存在重复");
        var matches=new FlowEngine().run(single,List.of(List.of(products()),List.of(right))).outputs().get(0);
        assertThat(matches.count()).isEqualTo(3);
        assertThat(matches.rows().get(2).values()).containsExactly("02","0.2","");
    }
    @Test void nestedTotalsUseOnlyLeafAmountsAndLedgerResetsByContract() throws Exception {
        var a=book("A.xlsx",new Object[]{"客户","合同","摘要","金额"},new Object[]{"甲","A","发票",12},
                new Object[]{"甲","B","发票",3},new Object[]{"甲","A","回款",-7},new Object[]{"乙","A","发票",9});
        var files=List.of(List.of(a),List.of(products()));
        var result=new FlowEngine().run(plan("""
                {"op":"subtotal","input":"A","name":"C","keys":["客户","合同"],"match":["金额"],"field":"摘要"}
                """,OUT),files);
        assertThat(result.error()).isNull();
        var lines=result.outputs().get(0).rows();
        assertThat(lines).hasSize(9);
        assertThat(lines.get(2).values()).containsExactly("甲","A","A 小计","5");
        assertThat(lines.get(5).values()).containsExactly("甲","","甲 小计","8");
        assertThat(lines.get(5).originCount()).isEqualTo(3);
        var ledger=new FlowEngine().run(plan("""
                {"op":"ledger","input":"A","name":"C","keys":["客户","合同"],"field":"金额","arg":"摘要"}
                """,OUT),files).outputs().get(0).rows();
        assertThat(ledger.get(2).values()).containsExactly("甲","A","A 小计","","12","7","5");
        assertThat(ledger.get(3).values().get(6)).isEqualTo("3");
        assertThat(ledger.get(6).values().get(6)).isEqualTo("9");
    }
    @Test void sourceAndFieldFormulasAreEvaluatedWithoutRelyingOnCaches() throws Exception {
        var input=products();
        try(var b=new XSSFWorkbook(new ByteArrayInputStream(input.bytes()));var bytes=new ByteArrayOutputStream()){
            b.getSheetAt(0).getRow(1).getCell(1).setCellFormula("ROUND(B3*4.333,2)");
            b.write(bytes);
            input=new Upload("公式.xlsx",bytes.toByteArray());
        }
        var files=List.of(List.of(input),List.of(products()));
        String step="""
            {"op":"formula","input":"A","name":"C","arg":"=IF([成本]>0.3,ROUND([成本]*2,2),0)","as":"结果"}
            """;
        var result=new FlowEngine().run(plan(step,OUT),files);
        assertThat(result.error()).isNull();
        assertThat(result.outputs().get(0).rows()).extracting(Line::values)
                .containsExactly(List.of("01","0.87","1.74"),List.of("02","0.2","0"));
        assertThat(new FlowEngine().run(plan(step.replace("IF(","INDIRECT("),OUT),files).error()).contains("本行公式");
    }

    @Test void membershipHandlesNumericAccountsListsAndBlankTokens() throws Exception {
        var ledger=book("账.xlsx",new Object[]{"科目","类型","分类清单"},new Object[]{1122010020,"RV","RV,DZ"},
                new Object[]{"2204010020","ZR","DZ"},new Object[]{1121010050,"DZ","DZ"},new Object[]{"1122010020","SA","SA"});
        var steps="""
            {"name":"应收预收","op":"filter","input":"A","field":"科目","fn":"in","constant":true,"arg":" 1122010020， ,2204010020,"},
            {"name":"有效","op":"filter","input":"应收预收","field":"类型","fn":"notIn","constant":true,"arg":"SA, AB"},
            {"name":"C","op":"if","input":"有效","field":"类型","fn":"in","arg":"分类清单","as":"常用","yes":"是","no":"否"}
            """;
        var files=List.of(List.of(ledger),List.of(products()));
        var result=new FlowEngine().run(plan(steps,OUT),files);
        assertThat(result.error()).isNull();
        assertThat(result.outputs().get(0).rows()).extracting(Line::values)
                .containsExactly(List.of("1122010020","RV","RV,DZ","是"),List.of("2204010020","ZR","DZ","否"));
        assertThat(new FlowEngine().run(plan(steps.replace("SA, AB"," , ，"),OUT),files).error()).contains("至少一个比较值");
    }

    @Test void firstNonBlankSkipsMissingDatesAndPreservesNumericValues() throws Exception {
        var contracts=book("底稿.xlsx",new Object[]{"合同","日期","金额"},
                new Object[]{"甲",null,318910.00000000047},new Object[]{"甲","2026-08-31",12},
                new Object[]{"甲","2026-07-31",1},new Object[]{"乙"," ",null});
        var result=new FlowEngine().run(plan("""
            {"name":"C","op":"group","input":"A","keys":["合同"],"metrics":[
              {"field":"日期","fn":"first","as":"日期"},{"field":"金额","fn":"first","as":"金额"}]}
            """,OUT),List.of(List.of(contracts),List.of(products())));
        assertThat(result.error()).isNull();
        assertThat(result.outputs().get(0).rows()).extracting(Line::values)
                .containsExactly(List.of("甲","2026-08-31","318910"),List.of("乙","",""));
    }

    @Test void filterAndSortSupportDatesWithBlankFooterRows() throws Exception {
        var ledger=book("流水.xlsx",new Object[]{"凭证日期","金额"},
                new Object[]{"2026-10-31",100},new Object[]{"2026-11-01",200},
                new Object[]{"2026/1/9",50},new Object[]{"",350});
        var result=new FlowEngine().run(plan("""
            {"name":"截止内","op":"filter","input":"A","field":"凭证日期","fn":"lte","constant":true,"arg":"2026-10-31"},
            {"name":"C","op":"sort","input":"截止内","field":"凭证日期","fn":"numAsc"}
            """,OUT),List.of(List.of(ledger),List.of(products())));
        assertThat(result.error()).isNull();
        assertThat(result.outputs().get(0).rows()).extracting(Line::values)
                .containsExactly(List.of("2026/1/9","50"),List.of("2026-10-31","100"));
    }
    @Test void dateTextSortAndComparison()throws Exception{
        var file=book("日期.xlsx",new Object[]{"日期","金额"},
                new Object[]{"2026/1/10",10},new Object[]{"2026/1/9",9},new Object[]{"2026.1.8",8},
                new Object[]{"2026年1月7日 10:01",7},new Object[]{"2026年1月6日",6},new Object[]{"",1});
        for(String fn:List.of("asc","desc","numAsc","numDesc")){
            var result=new FlowEngine().run(plan("""
                {"name":"日期内","op":"filter","input":"A","field":"日期","fn":"gte","constant":true,"arg":"2026.1.7"},
                {"name":"C","op":"sort","input":"日期内","field":"日期","fn":"%s"}
                """.formatted(fn),OUT),List.of(List.of(file),List.of(products())));
            assertThat(result.error()).isNull();
            assertThat(result.outputs().get(0).rows()).extracting(r->r.values().get(1))
                    .containsExactlyElementsOf(fn.toLowerCase().endsWith("asc")?List.of("7","8","9","10"):List.of("10","9","8","7"));
        }
    }
    private Preview reshape(FlowEngine engine,Upload upload,String step)throws IOException{
        var plan=new Plan(List.of(new Source("A","",1)),List.of(new ObjectMapper().readValue(step,Step.class)),
                List.of(new Output("结果","C",List.of())),"",List.of());
        return engine.run(plan,List.of(List.of(upload)));
    }
    @Test void fillDownResetsOnlyWhenAnchorChanges()throws IOException{
        var file=book("填充.xlsx",new Object[]{"组","项目","序号"},new Object[]{"东","甲",1},
                new Object[]{null,null,2},new Object[]{"东",null,3},new Object[]{"南",null,4});
        for(boolean reset:List.of(true,false)){
            var preview=reshape(new FlowEngine(),file,"""
                {"op":"ffill","input":"A","name":"C","keys":["项目"],"field":"%s"}
                """.formatted(reset?"组":""));
            assertThat(preview.error()).isNull();
            var table=preview.stages().get(1);
            assertThat(table.rows()).extracting(r->r.values().get(1)).containsExactly("甲","甲","甲",reset?"":"甲");
            assertThat(table.notes()).containsExactly("向下填充 "+(reset?2:3)+" 个空白单元格");
            assertThat(preview.stages().get(0).rows().get(1).values().get(1)).isEmpty();
        }
    }
    @Test void pivotUsesGroupedAggregatesAndBoundsDynamicColumns()throws IOException{
        var file=book("矩阵.xlsx",new Object[]{"组","月","金额"},new Object[]{"甲","二月",3},
                new Object[]{"甲","二月",4},new Object[]{"乙","一月",7},new Object[]{"乙",null,15});
        String step="""
            {"op":"pivot","input":"A","name":"C","keys":["组"],"field":"月","fn":"%s","arg":"%s","as":" 收入 "}
            """;
        var expected=Map.of("sum","7","count","2","avg","3.5","first","3","min","3","max","4");
        for(var fn:expected.keySet()){
            var preview=reshape(new FlowEngine(),file,step.formatted(fn,fn.equals("count")?"":"金额"));
            assertThat(preview.error()).isNull();
            var table=preview.outputs().get(0);
            assertThat(table.fields()).containsExactly("组","收入_二月","收入_一月");
            String blank=Set.of("sum","count").contains(fn)?"0":"";
            assertThat(table.rows().get(0).values()).containsExactly("甲",expected.get(fn),blank);
            assertThat(table.rows().get(1).values()).containsExactly("乙",blank,fn.equals("count")?"1":"7");
        }
        var csv=new StringBuilder("组,月,金额\n");
        for(int i=0;i<65;i++)csv.append("甲,").append(i).append(",1\n");
        assertThat(reshape(new FlowEngine(),new Upload("列.csv",csv.toString().getBytes()),step.formatted("sum","金额")).error()).contains("64");
    }
    @Test void unpivotKeepsInputOrderAndOptionalBlanks()throws IOException{
        var file=book("长表.xlsx",new Object[]{"组","一月","二月"},new Object[]{"甲",1,null},new Object[]{"乙",0,2});
        for(boolean all:List.of(true,false)){
            var preview=reshape(new FlowEngine(),file,"""
                {"op":"unpivot","input":"A","name":"C","keys":["组"],"match":["二月","一月"],"fn":"%s"}
                """.formatted(all?"all":"nonEmpty"));
            assertThat(preview.error()).isNull();
            var table=preview.outputs().get(0);
            assertThat(table.fields()).containsExactly("组","项目","数值");
            assertThat(table.count()).isEqualTo(all?4:3);
            assertThat(table.rows().get(0).values()).containsExactly("甲",all?"二月":"一月",all?"":"1");
            assertThat(table.rows().get(table.count()-1).values()).containsExactly("乙","一月","0");
        }
    }
    @Test void exportFormatsHeadersNumbersIdentifiersAndSubtotalRows()throws IOException{
        var engine=new FlowEngine();
        var preview=reshape(engine,new Upload("报表.csv","编号,摘要,金额,数量\n0001,非常长的一段中文说明文字,1234.56,12\n".getBytes()),"""
            {"op":"subtotal","input":"A","name":"C","keys":["编号"],"match":["金额","数量"],"field":"摘要"}
            """);
        assertThat(preview.error()).isNull();
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(engine.export()))){
            var sheet=book.getSheetAt(0);
            assertThat(sheet.getPaneInformation().isFreezePane()).isTrue();
            assertThat(sheet.getCTWorksheet().getAutoFilter().getRef()).isEqualTo("A1:D3");
            assertThat(sheet.getColumnWidth(1)).isGreaterThan(sheet.getColumnWidth(0)).isLessThanOrEqualTo(42*256);
            var head=sheet.getRow(0).getCell(0).getCellStyle();
            assertThat(head.getFont().getBold()).isTrue();
            assertThat(head.getFillForegroundColor()).isEqualTo(org.apache.poi.ss.usermodel.IndexedColors.DARK_TEAL.getIndex());
            var row=sheet.getRow(1);
            assertThat(row.getCell(0).getStringCellValue()).isEqualTo("0001");
            assertThat(row.getCell(0).getCellStyle().getBorderBottom()).isEqualTo(org.apache.poi.ss.usermodel.BorderStyle.THIN);
            var subtotal=sheet.getRow(2).getCell(2).getCellStyle();
            assertThat(subtotal.getFont().getBold()).isTrue();
            assertThat(subtotal.getDataFormatString()).isEqualTo("#,##0.00");
            assertThat(sheet.getRow(2).getCell(3).getCellStyle().getDataFormatString()).isEqualTo("#,##0");
        }
    }
}
