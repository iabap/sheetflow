package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.sheetflow.excel.*;
import com.sheetflow.excel.FlowEngine.*;
import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.zip.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ReferenceInferenceTest {
    @TempDir Path root;
    private static final String HEAD="批号,工序,用量,歧义\n";
    private static final String DATA=HEAD+"隐私客户甲,HT-X773,58291.73,M\n隐私客户甲,K2,4,N\n隐私客户乙,K3,3,M\n,合计,888,\n";
    private static byte[] workbook(String batch,String[] labels,double[] amounts,double total)throws IOException{
        try(var b=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=b.createSheet("秘密文件");
            var row=sheet.createRow(0);
            row.createCell(0).setCellValue("批号：");
            if(batch==null)row.createCell(1);else row.createCell(1).setCellValue(batch);
            var h=sheet.createRow(2);
            h.createCell(0).setCellValue("工序");
            h.createCell(1).setCellValue("用量");
            for(int i=0;i<labels.length;i++){
                var r=sheet.createRow(3+i);
                r.createCell(0).setCellValue(labels[i]);
                r.createCell(1).setCellValue(amounts[i]);
            }
            if(labels.length==0){var line=sheet.createRow(3);line.createCell(0);line.createCell(1);}
            var summary=sheet.createRow(3+Math.max(1,labels.length));
            summary.createCell(0).setCellValue("合计");
            if(labels.length==0)summary.createCell(1);
            else if(Double.isNaN(total))summary.createCell(1).setCellFormula("SUM($B$4:$B$"+(3+labels.length)+")");
            else summary.createCell(1).setCellValue(total);
            b.write(out);
            return out.toByteArray();
        }
    }
    private static byte[] zip(boolean swapped)throws IOException{
        try(var out=new ByteArrayOutputStream();var archive=new ZipOutputStream(out)){
            var entries=List.of(ReferenceComparatorTest.book(-2,0,true),
                    workbook("隐私客户乙",new String[]{"K3"},new double[]{3},swapped?58295.73:3),
                    workbook("隐私客户甲",new String[]{"HT-X773","K2"},new double[]{58291.73,4},swapped?3:58295.73));
            int i=0;
            for(var data:entries){
                archive.putNextEntry(new ZipEntry("secret@example.com"+(++i)+".xlsx"));
                archive.write(data);
                archive.closeEntry();
            }
            archive.finish();return out.toByteArray();
        }
    }
    private JsonNode infer(String raw,byte[] reference,int refs,boolean keep)throws IOException{
        var p=Files.writeString(root.resolve("input.csv"),raw);
        var layout=Files.write(root.resolve("template.xlsx"),workbook(null,new String[]{},new double[]{},0));
        var given=reference==null?null:Files.write(root.resolve("ref"),reference);
        var plan=new Plan(List.of(new Source("秘密文件","",1)),List.of(),List.of(new Output("总览","秘密文件",List.of())),null,null);
        var ws=new AgentWorkspaceService.Workspace("id","admin","DEMO",plan,
                List.of(List.of(new AgentWorkspaceService.Stored("秘密文件.csv",p))),layout,
                "secret@example.com"+(refs==1?".xlsx":".zip"),given,refs,Instant.now(),Instant.now());
        var survey=TemplateDesign.scan(new FlowLayout(ws.layoutBytes()).structure(),List.of("批号","工序","用量"));
        var hints=new ObjectMapper().createArrayNode();
        var hint=hints.addObject().put("sheet","秘密文件");
        hint.putObject("valueTargets").put("B5","合计");
        if(keep)hint.putObject("directives").put("B5","keep");
        var out=ReferenceInference.infer(ws,SourceProfiler.profile(plan,ws.inputs()),survey,hints);
        ReferenceComparatorTest.safe(out.toString());
        return out;
    }
    private static boolean hit(JsonNode data,String at,String column,String mode){
        for(var c:data.path("mappingCandidates"))
            if(at.equals(c.path("at").asText())&&column.equals(c.path("column").asText())
                    &&mode.equals(c.path("mode").asText())&&"S1".equals(c.path("from").asText()))return true;
        return false;
    }
    @Test void alignsReversedZipFiltersUnrelatedBookAndFindsAggregates()throws Exception{
        var r=infer(DATA,zip(false),3,false);
        assertEquals(2,r.path("matchingFiles").asInt(),r.toString());
        assertEquals("批号",r.at("/groupCandidates/0/by").asText());
        assertEquals(1,r.at("/groupCandidates/0/blankRows").asInt());
        assertEquals(4,r.at("/groupCandidates/0/verifiedCells").asInt(),r.toString());
        assertEquals(0,r.at("/groupCandidates/1/verifiedCells").asInt());
        assertTrue(hit(r,"P1!B1","批号","first"));
        assertTrue(hit(r,"P1!A4","工序","rows"));
        assertTrue(hit(r,"P1!B4","用量","rows"));
        assertTrue(hit(r,"P1!B5","用量","sum"));
    }
    @Test void matchingTotalsInTheWrongBooksOrProtectedCellsAreNotEvidence()throws Exception{
        assertFalse(hit(infer(DATA,zip(true),3,false),"P1!B5","用量","sum"));
        assertFalse(hit(infer(DATA,zip(false),3,true),"P1!B5","用量","sum"));
    }
    @Test void aMismatchPastThePreviewRowsInvalidatesJustThatColumn()throws Exception{
        var source=new StringBuilder(HEAD);
        var labels=new String[42];
        var amounts=new double[42];
        for(int i=0;i<labels.length;i++){
            labels[i]="K"+i;
            amounts[i]=i+1;
            source.append("隐私客户甲,").append(labels[i]).append(",").append(i+1).append(",M\n");
        }
        labels[41]="HT-X773";
        var r=infer(source.toString(),workbook("隐私客户甲",labels,amounts,Double.NaN),1,false);
        assertFalse(hit(r,"P1!A4","工序","rows"));
        assertTrue(hit(r,"P1!B4","用量","rows"));
        assertTrue(hit(r,"P1!B5","用量","sum"));
    }
    @Test void singleBookUsesAllSourceRowsAndAvoidsSpuriousGrouping()throws Exception{
        var ref=workbook("隐私客户甲",new String[]{"HT-X773","K2"},new double[]{58291.73,4},Double.NaN);
        var r=infer(HEAD+"隐私客户甲,HT-X773,58291.73,M\n隐私客户甲,K2,4,N\n",ref,1,false);
        assertTrue(r.path("groupCandidates").isEmpty());
        assertTrue(hit(r,"P1!B5","用量","sum"),r.toString());
        assertTrue(infer(DATA,null,0,false).isEmpty());
        assertTrue(infer(DATA,ref,65,false).path("partial").asBoolean());
    }
}
