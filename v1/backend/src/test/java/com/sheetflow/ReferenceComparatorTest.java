package com.sheetflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sheetflow.excel.*;
import com.sheetflow.excel.ReferenceComparator.WorkbookSnapshot;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReferenceComparatorTest {
    static byte[] book(int rows,int totalCol,boolean filled)throws IOException{
        try(var b=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var s=b.createSheet(rows==-2?"额外汇总":"往来明细");
            // F2 is selectable in the empty template as well as the populated reference.
            var heading=s.createRow(1).createCell(5);
            if(filled)heading.setCellValue("隐私客户甲");
            var head=s.createRow(6);
            head.createCell(0).setCellValue("合同号");
            head.createCell(4).setCellValue("金额");
            for(int i=0;i<rows;i++){
                var row=s.createRow(7+i);
                row.createCell(0).setCellValue("HT-X773");
                row.createCell(4).setCellValue(58291.73);
            }
            var total=s.createRow(7+Math.max(1,rows));
            total.createCell(0).setCellValue("合计");
            if(rows>=0)total.createCell(totalCol).setCellValue(58291.73);
            b.write(out);return out.toByteArray();
        }
    }
    static byte[] archive(String prefix)throws IOException{
        var out=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(out)){
            for(int i:new int[]{-2,1,2}){
                zip.putNextEntry(new ZipEntry(prefix+"隐私客户甲"+i+".xlsx"));
                zip.write(book(i,4,true));zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
    static void safe(String data){
        // The random SSE trace/message UUID can contain the digits of the test amount.
        // Keep checking all free text, workbook values, prompts and non-UUID identifiers.
        String payload=data.replaceAll("\"(?:id|messageId)\":\"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\"","");
        for(String secret:List.of("隐私客户甲","HT-X773","58291","13912345678","个人备注","秘密文件","secret@example.com"))
            assertFalse(payload.contains(secret),payload);
    }
    @Test void privacyGuardIgnoresOnlyRandomTraceIds(){
        safe("{\"id\":\"5829180e-0e5a-4c25-9dad-ad0fa65ca204\"}");
        assertThrows(AssertionError.class,()->safe("{\"message\":\"58291.73\"}"));
        assertThrows(AssertionError.class,()->safe("{\"id\":\"58291\"}"));
    }
    @Test void masterLayoutDistinguishesContactLabelsFromDetails()throws Exception{
        try(var in=getClass().getResourceAsStream("/templates/master.xlsx")){
            var layout=new FlowLayout(in.readAllBytes());
            var sheets=new ObjectMapper().valueToTree(ReferenceComparator.layout(layout));
            assertEquals(0,sheets.at("/0/detailBands").size(),sheets.toString());
            assertEquals(8,sheets.at("/1/detailBands/0/start").asInt());
            assertEquals(9,sheets.at("/2/detailBands/0/total").asInt());
            assertFalse(sheets.toString().contains("示例"));
        }
    }
    @Test void alignsAndDetectsShift()throws Exception{
        var json=new ObjectMapper();
        var layout=new FlowLayout(book(-1,4,false));
        var zip=archive("目录/");
        var profile=ReferenceComparator.inspectReference("秘密文件.zip",zip,layout);
        assertEquals(2,profile.matchingFiles());assertEquals(1,profile.extraWorkbookCount());
        var p=json.valueToTree(profile);
        safe(p.toString());
        assertEquals("F2",p.at("/sheets/0/filledCells/0/cell").asText());
        assertEquals("E",p.at("/sheets/0/details/0/totalColumns/0").asText());
        assertEquals(1.5,p.at("/sheets/0/details/0/medianRows").asDouble());
        var actual=List.of(new WorkbookSnapshot(book(1,2,false)),new WorkbookSnapshot(book(1,2,false)));
        var report=ReferenceComparator.compare(actual,"秘密文件.zip",zip,layout);
        assertFalse(report.readyToPropose());
        assertTrue(report.actionableIssues().stream().anyMatch(i->"COLUMN_SHIFT".equals(i.get("code"))));
        assertFalse(report.actionableIssues().stream().anyMatch(i->"MISSING_NUMERIC_CELL".equals(i.get("code"))));
        safe(json.writeValueAsString(report));
        assertFalse(report.overallMatch());assertEquals(2,report.matchedFileCount());
        var sheet=json.valueToTree(report).at("/sheets/0");
        safe(sheet.toString());
        assertEquals("C",sheet.at("/columnShifts/0/actualCol").asText());
        assertEquals("E",sheet.at("/columnShifts/0/expectedCol").asText());
        assertEquals(1,sheet.at("/detailRowDiffs/fewerRowsFiles").asInt());
        assertTrue(sheet.get("missingCells").toString().contains("F2"));
        assertTrue(sheet.get("missingCells").toString().contains("E9"));
        assertTrue(sheet.get("extraCells").toString().contains("C9"));
        assertTrue(ReferenceComparator.compare(List.of(new WorkbookSnapshot(book(2,4,true)),new WorkbookSnapshot(book(1,4,true))),
                "秘密文件.zip",zip,layout).overallMatch());
        assertThrows(IOException.class,()->ReferenceComparator.read("x.zip",archive("../")));
    }
    @Test void evaluatesUncachedFormulasAndAlignsReversedBooks()throws Exception{
        var layout=new FlowLayout(book(-1,4,false));
        byte[] ref1=formulaBook(100,200), ref2=formulaBook(500,900);
        byte[] act1=shiftedBook(100,200), act2=shiftedBook(500,900);
        byte[] zip;
        try(var out=new ByteArrayOutputStream();var z=new ZipOutputStream(out)){
            z.putNextEntry(new ZipEntry("a.xlsx"));z.write(ref1);z.closeEntry();
            z.putNextEntry(new ZipEntry("b.xlsx"));z.write(ref2);z.closeEntry();
            z.finish();zip=out.toByteArray();
        }
        // Pass actual books in reversed order with shifted totals; similarity alignment must still pair them accurately.
        var report=ReferenceComparator.compare(List.of(new WorkbookSnapshot(act2),new WorkbookSnapshot(act1)),"ref.zip",zip,layout);
        var sheet=new ObjectMapper().valueToTree(report).at("/sheets/0");
        assertEquals("C",sheet.at("/columnShifts/0/actualCol").asText());
        assertEquals("E",sheet.at("/columnShifts/0/expectedCol").asText());
        assertEquals(2,sheet.at("/columnShifts/0/affectedFiles").asInt());
    }
    private static byte[] formulaBook(double a,double b)throws IOException{
        try(var wb=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var s=wb.createSheet("往来明细");
            var h=s.createRow(6);h.createCell(0).setCellValue("日期");h.createCell(2).setCellValue("借方");h.createCell(4).setCellValue("金额");
            var r1=s.createRow(7);r1.createCell(0).setCellValue("2026-01-01");r1.createCell(2).setCellValue(a);r1.createCell(4).setCellValue(a);
            var r2=s.createRow(8);r2.createCell(0).setCellValue("2026-01-02");r2.createCell(2).setCellValue(b);r2.createCell(4).setCellValue(b);
            var t=s.createRow(9);t.createCell(1).setCellValue("合计");t.createCell(4).setCellFormula("SUM(E8:E9)");
            wb.write(out);return out.toByteArray();
        }
    }
    private static byte[] shiftedBook(double a,double b)throws IOException{
        try(var wb=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var s=wb.createSheet("往来明细");
            var h=s.createRow(6);h.createCell(0).setCellValue("日期");h.createCell(2).setCellValue("借方");h.createCell(4).setCellValue("金额");
            var r1=s.createRow(7);r1.createCell(0).setCellValue("2026-01-01");r1.createCell(2).setCellValue(a);r1.createCell(4).setCellValue(a);
            var r2=s.createRow(8);r2.createCell(0).setCellValue("2026-01-02");r2.createCell(2).setCellValue(b);r2.createCell(4).setCellValue(b);
            var t=s.createRow(9);t.createCell(1).setCellValue("合计");t.createCell(2).setCellValue(a+b);
            wb.write(out);return out.toByteArray();
        }
    }
    @Test void missingHeaderAndPartialEmptyDetailsAreAdvisory()throws Exception{
        var layout=new FlowLayout(book(-1,4,false));
        var actual=List.of(new WorkbookSnapshot(book(0,4,false)),new WorkbookSnapshot(book(1,4,false)));
        var report=ReferenceComparator.compare(actual,"秘密文件.zip",archive(""),layout);
        assertTrue(report.readyToPropose(),report.toString());
        assertFalse(report.overallMatch());
        assertTrue(report.advisoryNotes().toString().contains("F2"));
        assertTrue(report.advisoryNotes().toString().contains("1份在参考成品中有明细、本次为空"));
        safe(new ObjectMapper().writeValueAsString(report));
        var missing=ReferenceComparator.compare(actual.subList(0,1),"秘密文件.zip",archive(""),layout);
        assertFalse(missing.readyToPropose());
        assertEquals("FILE_COUNT_MISMATCH",missing.actionableIssues().get(0).get("code"));
    }
    private static byte[] ledger(boolean blank,double debit,double credit,double balance)throws IOException{
        try(var wb=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=wb.createSheet("往来明细");
            var header=sheet.createRow(6);
            header.createCell(0).setCellValue("借方（销售）");
            header.createCell(1).setCellValue("贷方（收款）");
            header.createCell(2).setCellValue("余额");
            if(!blank){
                var line=sheet.createRow(7);
                line.createCell(0).setCellValue(debit);
                line.createCell(1).setCellValue(credit);
                line.createCell(2).setCellValue(balance);
            }
            sheet.createRow(8).createCell(0).setCellValue("合计");
            wb.write(out);return out.toByteArray();
        }
    }
    @Test void reversalRequiresMatchingNetAndBalance()throws Exception{
        var layout=new FlowLayout(ledger(true,0,0,0));
        var ref=ledger(false,100,20,80);
        var report=ReferenceComparator.compare(List.of(new WorkbookSnapshot(ledger(false,80,0,80))),"ref.xlsx",ref,layout);
        assertTrue(report.readyToPropose(),report.toString());
        assertTrue(report.advisoryNotes().toString().contains("红冲"));
        for(var bytes:List.of(ledger(false,80,0,81),ledger(false,81,0,80))){
            var mismatch=ReferenceComparator.compare(List.of(new WorkbookSnapshot(bytes)),"ref.xlsx",ref,layout);
            assertFalse(mismatch.readyToPropose());
            assertTrue(mismatch.actionableIssues().toString().contains("NUMERIC_MISMATCH"));
        }
    }
}
