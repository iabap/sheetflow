package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.sheetflow.excel.*;
import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.ReferenceComparator.WorkbookSnapshot;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReferenceLearningTest {
    private static final String CSV="""
            批次,客户名称,项目,应付,已付,交付,别名
            2,隐私客户甲,HT-X773,11,1,X,甲
            2,隐私客户甲,HT-X773,5,2,,甲
            2,隐私客户甲,B,13,4,X,甲
            10,隐私客户乙,C,31,7,X,乙
            10,隐私客户乙,C,12,4,,乙
            10,隐私客户乙,D,23,15,X,乙
            """;
    private static final Map<String,Boolean> TARGETS=Map.of("P1!B1",false,"P1!D1",false,"P1!A4",true,"P1!B4",true);
    private static final String FIRST="02 隐私客户甲-询证函.xlsx",SECOND="10 隐私客户乙-询证函.xlsx";
    private static final ObjectMapper JSON=new ObjectMapper();

    private static byte[] book(String id, String[] items, int... numbers)throws IOException{
        try(var b=new XSSFWorkbook();var bytes=new ByteArrayOutputStream()){
            var s=b.createSheet("秘密文件");
            var header=s.createRow(0);
            header.createCell(0).setCellValue("批次：");
            header.createCell(2).setCellValue("已交付：");
            if(id!=null){
                header.createCell(1).setCellValue(id);
                header.createCell(3).setCellValue(id.equals("2")?24:54);
            }
            var labels=s.createRow(2);
            labels.createCell(0).setCellValue("项目");
            labels.createCell(1).setCellValue("金额");
            for(int i=0;i<items.length;i++){
                var row=s.createRow(i+3);
                row.createCell(0).setCellValue(items[i]);
                row.createCell(1).setCellValue(numbers[i]);
            }
            s.createRow(3+Math.max(1,items.length)).createCell(0).setCellValue("合计");
            b.write(bytes);return bytes.toByteArray();
        }
    }
    private static byte[] blank()throws IOException{return book(null,new String[0]);}
    private static byte[] first()throws IOException{return book("2",new String[]{"HT-X773","B"},16,13);}
    private static byte[] second()throws IOException{return book("10",new String[]{"C","D"},43,23);}
    private static byte[] archive(String first,String second)throws IOException{
        try(var out=new ByteArrayOutputStream();var z=new ZipOutputStream(out)){
            for(var entry:List.of(Map.entry(second,second()),Map.entry(first,first()),
                    Map.entry("secret@example.com.xlsx",ReferenceComparatorTest.book(-2,0,false)))){
                z.putNextEntry(new ZipEntry("个人备注/"+entry.getKey()));
                z.write(entry.getValue());z.closeEntry();
            }
            z.finish();return out.toByteArray();
        }
    }
    private static JsonNode infer(String csv,List<WorkbookSnapshot> files)throws IOException{
        var inputs=List.of(List.of(new Upload("秘密文件.csv",csv.getBytes(StandardCharsets.UTF_8))));
        var plan=new Plan(List.of(new Source("单据","",1)),List.of(),List.of(),null,null);
        var report=ReferenceEvidence.analyze(blank(),files,TARGETS,plan,inputs,SourceProfiler.profile(plan,inputs));
        ReferenceComparatorTest.safe(report.toString());
        assertFalse(report.toString().contains("隐私客户乙"));
        return report;
    }
    private static JsonNode rule(JsonNode data,String address){
        for(var rule:data.path("processCandidates"))if(address.equals(rule.path("at").asText()))return rule;
        fail("no rule for "+address+" in "+data);return null;
    }
    @Test void derivesOnlySafeCompletePatternsAndVerifiedProcessingRules()throws Exception{
        var files=ReferenceComparator.read("data.zip",archive(FIRST,SECOND));
        var result=infer(CSV,files);
        assertEquals(1,result.path("extraWorkbookCount").asInt());
        assertEquals(1,result.at("/structure/0/sheet").asInt());
        assertEquals(2,result.at("/structure/0/maxRows").asInt());
        assertEquals(4,result.at("/structure/0/filledCells").asInt());
        assertEquals("{分组:02} {客户名称}-询证函",result.at("/filenameCandidate/pattern").asText(),result.toString());
        assertEquals("批次",result.at("/filenameCandidate/by").asText());
        assertEquals("项目",rule(result,"P1!B4").path("groupBy").asText());
        assertEquals("sum",rule(result,"P1!B4").path("fn").asText());
        var filter=rule(result,"P1!D1");
        assertEquals("filteredSum",filter.path("mode").asText());
        assertEquals("交付",filter.path("where").asText());
        assertEquals("notEmpty",filter.path("fn").asText());
        assertEquals("应付",filter.path("column").asText());
        assertFalse(files.toString().contains("隐私"));
        ReferenceComparatorTest.safe(JSON.writeValueAsString(files));
    }
    @Test void neverCopiesUnknownLiteralsOrArbitrarilySelectsBetweenColumns()throws Exception{
        String aliases=CSV.replace(",甲\n",",隐私客户甲\n").replace(",乙\n",",隐私客户乙\n");
        var ambiguous=infer(aliases,ReferenceComparator.read("ref.zip",archive(FIRST,SECOND)));
        assertFalse(ambiguous.has("filenameCandidate"));
        assertEquals("ambiguous",ambiguous.path("filenameStatus").asText());
        for(var names:List.of(List.of(SECOND,FIRST),List.of("个人备注"+FIRST,"个人备注"+SECOND),
                List.of(FIRST,"11 隐私客户乙-询证函.xlsx"))){
            var result=infer(CSV,ReferenceComparator.read("ref.zip",archive(names.get(0),names.get(1))));
            assertFalse(result.has("filenameCandidate"),result.toString());
        }
    }
    @Test void suggestsArithmeticOnlyWhenAllBooksAndRowsAgree()throws Exception{
        var a=book("2",new String[]{"HT-X773","HT-X773","B"},10,3,9);
        var b=book("10",new String[]{"C","C","D"},24,8,8);
        var files=List.of(new WorkbookSnapshot(b,SECOND),new WorkbookSnapshot(a,FIRST));
        var calc=rule(infer(CSV,files),"P1!B4");
        assertEquals("calc",calc.path("mode").asText());
        assertEquals("sub",calc.path("fn").asText());
        assertEquals("已付",calc.path("arg").asText());
        for(var candidate:infer(CSV.replace("23,15","23,11"),files).path("processCandidates"))
            assertNotEquals("P1!B4",candidate.path("at").asText());
    }
    @Test void reportsFilenameAndDetailDifferencesEvenWhenSumsMatch()throws Exception{
        var layout=new FlowLayout(blank());
        var zip=archive(FIRST,SECOND);
        var reversed=book("2",new String[]{"B","HT-X773"},13,16);
        var files=List.of(new WorkbookSnapshot(reversed,"个人备注.xlsx"),new WorkbookSnapshot(second(),SECOND));
        JsonNode report=JSON.valueToTree(ReferenceComparator.compare(files,"ref.zip",zip,layout));
        assertFalse(report.path("overallMatch").asBoolean());
        assertEquals(2,report.at("/fileNames/checked").asInt());
        assertEquals(1,report.at("/fileNames/matched").asInt());
        assertEquals(2,report.at("/sheets/0/detailValueDiffs").size());
        var notes=ExcelSkills.differences(report);
        assertTrue(notes.toString().contains("文件名"));
        assertTrue(notes.toString().contains("顺序不同"));
        ReferenceComparatorTest.safe(report.toString()+notes);
        var exact=List.of(new WorkbookSnapshot(first(),FIRST),new WorkbookSnapshot(second(),SECOND));
        assertTrue(ReferenceComparator.compare(exact,"ref.zip",zip,layout).overallMatch());
    }
    @Test void doesNotInventPairingsFromZipOrderOrEqualRowCounts()throws Exception{
        var trial=List.of(new WorkbookSnapshot(book("X",new String[]{"U","V"},201,202)),
                new WorkbookSnapshot(book("Y",new String[]{"W","Z"},301,302)));
        var report=ReferenceComparator.compare(trial,"ref.zip",archive(FIRST,SECOND),new FlowLayout(blank()));
        assertEquals(2,report.uncertainPairs());
        assertEquals(0,report.matchedFileCount());
        assertFalse(report.overallMatch());
        assertFalse(report.readyToPropose());
        assertTrue(JSON.valueToTree(report).at("/sheets/0/valueMismatches").isEmpty());
    }
    @Test void sameFilenameDoesNotHideWrongHeaderText()throws Exception{
        var changed=book("unknown",new String[]{"C","D"},43,23);
        var trial=List.of(new WorkbookSnapshot(first(),FIRST),new WorkbookSnapshot(changed,SECOND));
        JsonNode report=JSON.valueToTree(ReferenceComparator.compare(trial,"ref.zip",archive(FIRST,SECOND),new FlowLayout(blank())));
        assertFalse(report.path("overallMatch").asBoolean());
        assertEquals(2,report.at("/fileNames/matched").asInt());
        assertEquals("B1",report.at("/sheets/0/valueMismatches/0/cell").asText());
        assertFalse(report.toString().contains("unknown"));
    }
    @Test void distinguishesThirtyThreeKeysFromThirtyOneCustomers()throws Exception{
        var input=new StringBuilder("函号,客户名称\n");
        var files=new ArrayList<WorkbookSnapshot>();
        for(int n=1;n<=33;n++){
            String name="隐私客户"+(1+(n-1)%31);
            input.append(n).append(',').append(name).append('\n');
            files.add(new WorkbookSnapshot(book(String.valueOf(n),new String[]{"HT-X773"},1),
                    "%02d %s-询证函.xlsx".formatted(n,name)));
        }
        Collections.reverse(files);
        var report=infer(input.toString(),files);
        assertEquals("函号",report.at("/filenameCandidate/by").asText());
        assertEquals(33,report.at("/filenameCandidate/checkedFiles").asInt());
        assertEquals("{分组:02} {客户名称}-询证函",report.at("/filenameCandidate/pattern").asText());
        assertFalse(report.toString().contains("隐私客户"));
    }
    @Test void usesConsistentFormattedCellKeysWithoutLeakingPrefixesOrTrustingNames()throws Exception{
        String data="批次,项目\n2,A\n10,B\n11,B\n";
        var first=new WorkbookSnapshot(book("个人备注-02",new String[]{"A"},1),"02.xlsx");
        var second=new WorkbookSnapshot(book("个人备注-10",new String[]{"B"},1),"10.xlsx");
        var third=new WorkbookSnapshot(book("个人备注-11",new String[]{"B"},1),"11.xlsx");
        var report=infer(data,List.of(third,first,second));
        assertEquals(2,report.at("/groupCandidates/0/alignment/width").asInt());
        assertEquals(1,report.path("mappingCandidates").size());
        assertEquals("P1!A4",report.at("/mappingCandidates/0/at").asText());
        for(String key:List.of("不同前缀-02","个人备注-03","个人备注-10")){
            var changed=new WorkbookSnapshot(book(key,new String[]{"A"},1),"02.xlsx");
            var failed=infer(data,List.of(third,changed,second));
            assertTrue(failed.path("mappingCandidates").isEmpty());
            assertTrue(failed.path("processCandidates").isEmpty());
        }
    }
    private static JsonNode band(String csv,Object[][] lines)throws Exception{
        var plan=new Plan(List.of(new Source("单据","",1)),List.of(),List.of(),null,null);
        var files=List.of(List.of(new Upload("秘密文件.csv",csv.getBytes(StandardCharsets.UTF_8))));
        var positions=new LinkedHashMap<String,Boolean>();
        try(var b=new XSSFWorkbook();var bytes=new ByteArrayOutputStream()){
            var sheet=b.createSheet("秘密文件");
            for(int i=0;i<lines.length;i++){
                var row=sheet.createRow(i+3);
                for(int j=0;j<lines[i].length;j++){
                    positions.put("P1!"+(char)('A'+j)+"4",true);
                    var value=lines[i][j];
                    if(value instanceof Number n)row.createCell(j).setCellValue(n.doubleValue());
                    else if(value!=null)row.createCell(j).setCellValue(value.toString());
                }
            }
            sheet.createRow(3+lines.length).createCell(0).setCellValue("合计");
            b.write(bytes);
            var result=ReferenceEvidence.analyze(blank(),List.of(new WorkbookSnapshot(bytes.toByteArray(),FIRST)),
                    positions,plan,files,SourceProfiler.profile(plan,files));
            ReferenceComparatorTest.safe(result.toString());
            assertFalse(result.toString().contains("2026-"));
            assertFalse(result.toString().contains(".xlsx"));
            return result;
        }
    }
    @Test void singleBookUsesScalarCountsFilteredTotalsAndRowArithmetic()throws Exception{
        var data="项目,应付,已付,交付\nA,11,1,X\nB,5,2,\nC,13,4,X\n";
        var ref=book("2",new String[]{"A","B","C"},10,3,9);
        var result=infer(data,List.of(new WorkbookSnapshot(ref,FIRST)));
        assertTrue(result.path("groupCandidates").isEmpty());
        assertEquals("filteredSum",rule(result,"P1!D1").path("mode").asText());
        assertEquals("sub",rule(result,"P1!B4").path("fn").asText());
        var count=infer(data,List.of(new WorkbookSnapshot(book("3",new String[]{"A","B","C"},10,3,9),FIRST)));
        assertTrue(count.path("mappingCandidates").toString().contains("\"mode\":\"count\""),count.toString());
    }
    @Test void sortedMappingsAndArithmeticRequireTheSamePermutation()throws Exception{
        String csv="项目,应付,已付\nB,11,3\nD,5,2\nC,23,1\nA,14,6\n";
        var result=band(csv,new Object[][]{{"C",23,22},{"A",14,8},{"B",11,8},{"D",5,3}});
        assertEquals("numDesc",result.at("/sortCandidates/0/order").asText(),result.toString());
        assertEquals("应付",result.at("/sortCandidates/0/sortBy").asText());
        assertEquals("numDesc",rule(result,"P1!C4").path("order").asText());
        for(var mapping:result.path("mappingCandidates"))assertEquals("应付",mapping.path("sortBy").asText());
        var asc=band(csv,new Object[][]{{"A",14},{"B",11},{"C",23},{"D",5}});
        assertEquals("asc",asc.at("/sortCandidates/0/order").asText(),asc.toString());
        assertTrue(band(csv,new Object[][]{{"A",14},{"B",11},{"C",23},{"D",9}}).path("sortCandidates").isEmpty());
    }
    @Test void alignedBooksMustEachSupportTheSameSort()throws Exception{
        var a=book("2",new String[]{"B","HT-X773","HT-X773"},13,11,5);
        var b=book("10",new String[]{"C","D","C"},31,23,12);
        var sorted=infer(CSV,List.of(new WorkbookSnapshot(b,SECOND),new WorkbookSnapshot(a,FIRST)));
        assertEquals(2,sorted.at("/sortCandidates/0/checkedFiles").asInt(),sorted.toString());
        assertEquals("numDesc",sorted.at("/sortCandidates/0/order").asText());
        var raw=book("2",new String[]{"HT-X773","HT-X773","B"},11,5,13);
        var mixed=infer(CSV,List.of(new WorkbookSnapshot(b,SECOND),new WorkbookSnapshot(raw,FIRST)));
        assertTrue(mixed.path("sortCandidates").isEmpty(),mixed.toString());
    }
    @Test void subsetPredicatesCannotExposeSensitiveValuesOrUnapprovedColumns()throws Exception{
        String csv="""
                项目,交付,凭证类型,客户名称,合同,金额,日期,备注,状态
                B,X,SA,隐私客户甲,HT-X773,58291.73,2026-02-01,个人备注,OK
                D,,DZ,乙,AA,5,2026-03-02,说明,NO
                C,X,RV,隐私客户甲,HT-X773,58291.73,2026-02-01,个人备注,OK
                A,,DZ,乙,AA,5,2026-03-02,说明,隐私客户甲
                """;
        var result=band(csv,new Object[][]{{"B"},{"C"}});
        var predicates=result.path("filterCandidates");
        assertTrue(predicates.size()>=2,result.toString());
        assertEquals("notEmpty",predicates.at("/0/fn").asText());
        assertEquals("",predicates.at("/0/value").asText());
        assertTrue(predicates.toString().contains("\"fn\":\"ne\",\"value\":\"DZ\""));
        for(var rule:predicates){
            assertTrue(Set.of("交付","凭证类型").contains(rule.path("column").asText()));
            assertEquals(2,rule.path("excludedRows").asInt());
            if(!rule.path("value").asText().isEmpty())for(String v:rule.path("value").asText().split(","))
                assertTrue(SourceProfiler.safeCode(rule.path("column").asText(),v));
        }
        for(var rule:result.path("mappingCandidates"))assertTrue(rule.path("filtered").asBoolean());
        var exclude=band("项目,类型\nB,SA\nD,DZ\nC,RV\nA,AZ\n",new Object[][]{{"B"},{"C"}});
        assertTrue(exclude.path("filterCandidates").toString().contains("\"fn\":\"notIn\",\"value\":\"DZ,AZ\""));
    }
    @Test void combinedFilterAndSortAreExplicitAndNeverClaimRawOrder()throws Exception{
        String csv="项目,交付,优先级\nB,X,11\nD,,5\nC,X,23\nA,X,14\nE,X,2\n";
        var result=band(csv,new Object[][]{{"C",23},{"A",14},{"B",11},{"E",2}});
        assertEquals("numDesc",result.at("/filterCandidates/0/order").asText(),result.toString());
        assertTrue(result.path("sortCandidates").isEmpty());
        assertTrue(result.at("/mappingCandidates/0/filtered").asBoolean());
    }
    @Test void ledgersVerifyBlankSidesRunningBalancesAndTheOptionalSubtotal()throws Exception{
        String csv="日期,流水\n2026-03-01,13\n2026-01-02,8\n2026-04-01,-2\n2026-02-03,-5\n";
        var sorted=band(csv,new Object[][]{{8,null,8},{null,5,3},{13,null,16},{null,2,14},{21,7,14}});
        var ledger=sorted.at("/ledgerCandidates/0");
        assertEquals("日期",ledger.path("sortBy").asText(),sorted.toString());
        assertEquals("asc",ledger.path("order").asText());
        assertEquals("P1!A4",ledger.path("debitAt").asText());
        assertEquals("P1!B4",ledger.path("creditAt").asText());
        assertEquals("P1!C4",ledger.path("balanceAt").asText());
        assertTrue(ledger.path("hasSubtotal").asBoolean());
        assertTrue(sorted.path("unexplainedTargets").isEmpty());
        var raw=band(csv,new Object[][]{{13,null,13},{8,null,21},{null,2,19},{null,5,14}});
        assertFalse(raw.at("/ledgerCandidates/0/hasSubtotal").asBoolean(true));
        assertEquals("",raw.at("/ledgerCandidates/0/sortBy").asText());
    }
    @Test void retainsCompetingCalculationsAndOnlyKindsForUnexplainedPositions()throws Exception{
        var result=band("甲,乙,丙\n11,3,3\n15,2,2\n",new Object[][]{
                {8,"HT-X773",58291.73,"2026-02-01","个人备注"},{13,"隐私客户甲",99,"2026-02-03",7}});
        assertEquals("P1!A4",result.at("/ambiguousCandidates/0/at").asText(),result.toString());
        assertEquals(2,result.at("/ambiguousCandidates/0/options").size());
        assertTrue(result.path("processCandidates").isEmpty());
        var kinds=new HashSet<String>();
        for(var cell:result.path("unexplainedTargets")){
            assertTrue(cell.path("detail").asBoolean());
            assertEquals(3,cell.size());
            kinds.add(cell.path("expectedKind").asText());
        }
        assertEquals(Set.of("date","text","number","mixed"),kinds);
    }
    @Test void requiresExactFilteredCountsEvenWhenOneAlignedBookHasNoDetailRows()throws Exception{
        String csv="批次,项目,交付\n2,HT-X773,X\n2,B,X\n2,D,\n10,E,\n10,F,\n";
        var a=new WorkbookSnapshot(book("2",new String[]{"HT-X773","B"},11,5),FIRST);
        var b=new WorkbookSnapshot(book("10",new String[]{}),SECOND);
        var evidence=infer(csv,List.of(b,a));
        assertEquals(2,evidence.at("/filterCandidates/0/checkedFiles").asInt(),evidence.toString());
        assertEquals(3,evidence.at("/filterCandidates/0/excludedRows").asInt());
        assertEquals(0,evidence.at("/structure/0/minRows").asInt());
        var changed=new WorkbookSnapshot(book("10",new String[]{"E"},11),SECOND);
        assertTrue(infer(csv,List.of(changed,a)).path("filterCandidates").isEmpty());
    }
    @Test void unsupportedFormulaIsUnexplainedWithoutDisclosingOrEvaluatingIt()throws Exception{
        try(var workbook=new XSSFWorkbook(new ByteArrayInputStream(first()));var out=new ByteArrayOutputStream()){
            workbook.getSheetAt(0).getRow(3).getCell(1).setCellFormula("LEN(\"个人备注\")");
            workbook.write(out);
            var result=infer(CSV,List.of(new WorkbookSnapshot(out.toByteArray(),FIRST)));
            assertTrue(result.path("partial").asBoolean());
            assertTrue(result.path("unexplainedTargets").toString().contains("P1!B4"));
        }
    }
}
