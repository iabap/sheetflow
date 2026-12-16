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
}
