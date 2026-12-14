package com.company.confirmation.excel;

import com.company.confirmation.excel.FlowEngine.*;
import com.company.confirmation.excel.FlowLayout.Binding;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlowLayoutTest {
    static byte[] template() throws IOException {
        try(var book=new XSSFWorkbook();var bytes=new ByteArrayOutputStream()){
            var sheet=book.createSheet("采购建议");
            sheet.createRow(0).createCell(0).setCellValue("采购建议");
            sheet.addMergedRegion(new CellRangeAddress(0,0,0,3));
            var header=sheet.createRow(1);
            var detail=sheet.createRow(2);
            var style=book.createCellStyle();
            style.setDataFormat(book.createDataFormat().getFormat("0.00"));
            for(int i=0;i<4;i++){
                header.createCell(i).setCellValue(List.of("商品","库存","补货线","补货数量").get(i));
                var c=detail.createCell(i);
                if(i>0)c.setCellStyle(style);
                sheet.setColumnWidth(i,4400);
            }
            var total=sheet.createRow(3);
            total.createCell(0).setCellValue("合计");
            total.createCell(3).setCellFormula("SUM(D3:D3)");
            book.write(bytes);return bytes.toByteArray();
        }
    }
    static FlowEngine engine() throws Exception {
        var engine=new FlowEngine();
        var plan=new Plan(List.of(new Source("数据","",3)),List.of(),List.of(new Output("结果","数据",List.of())),"",List.of());
        var result=engine.run(plan,List.of(List.of(new Upload("底稿.xlsx",new ExcelEngine().sample("ar")))));
        assertNull(result.error());
        return engine;
    }
    static Binding mark(String cell,String field,String mode){return new Binding("采购建议",cell,"数据",field,mode);}
    @Test void exportAndPreviewUseSameExpandedLayout() throws Exception {
        var bytes=template();
        Files.write(Files.createDirectories(Path.of("target/ui-fixtures")).resolve("layout.xlsx"),bytes);
        assertTrue(FlowLayout.inspect(bytes).removed().isEmpty());
        var layout=new FlowLayout(bytes);
        var marks=List.of(mark("A3","合同号","rows"),mark("D3","应收账款余额","rows"),mark("B4","合同金额","sum"));
        var engine=engine();
        var preview=layout.preview(engine,marks);
        assertEquals("550",preview.sheets().get(0).lines().get(4).cells().get(3).text());
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(layout.fill(engine,marks)))){
            var sheet=book.getSheetAt(0);
            assertEquals(1,sheet.getNumMergedRegions());
            assertEquals(4400,sheet.getColumnWidth(0));
            assertEquals("TEST000002",sheet.getRow(3).getCell(0).getStringCellValue());
            assertEquals("0.00",sheet.getRow(3).getCell(3).getCellStyle().getDataFormatString());
            assertEquals("SUM(D3:D4)",sheet.getRow(4).getCell(3).getCellFormula());
            assertEquals(1200.25,sheet.getRow(4).getCell(1).getNumericCellValue());
        }
    }
    @Test void rejectsInvalidCoordinatesFieldsAndConflictingModes() throws Exception {
        var layout=new FlowLayout(template());
        var engine=engine();
        var a=mark("A3","合同号","rows");
        for(var bad:List.of(a,mark("B1","合同号","first"),mark("B101","合同号","first"),
                mark("B3","缺失","rows"),mark("B3","合同号","first"),mark("D4","合同号","first"))){
            assertThrows(IllegalArgumentException.class,()->layout.fill(engine,List.of(a,bad)));
        }
    }
    @Test void headerOnlyLayoutsExposeAnEditableDetailRow() throws Exception {
        try(var book=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            book.createSheet("采购建议").createRow(0).createCell(0).setCellValue("合同号");
            book.write(out);
            var bytes=out.toByteArray();
            var grid=FlowLayout.inspect(bytes).book().sheets().get(0).lines();
            assertEquals("A2",grid.get(1).cells().get(0).address());
            var result=new FlowLayout(bytes).preview(engine(),List.of(mark("A2","合同号","rows")));
            assertEquals("TEST000002",result.sheets().get(0).lines().get(2).cells().get(0).text());
        }
    }
    @Test void onlyLocalFormulaSubsetIsCarriedAcross() throws Exception {
        assertTrue(FlowLayout.allowed("ROUND(IF(A1>0,SUM(B2:B7),0),2)"));
        assertFalse(FlowLayout.allowed("HYPERLINK(\"anything\")"));
        assertFalse(FlowLayout.allowed("SUM([外部.xlsx]Sheet1!A1:A5)"));
        assertTrue(FlowLayout.allowed("询证函!B3&\"设备报表\""));
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(template()));var out=new ByteArrayOutputStream()){
            book.getSheetAt(0).getRow(3).createCell(2).setCellFormula("HYPERLINK(\"test\")");
            book.write(out);
            assertEquals(List.of("采购建议!C4"),FlowLayout.inspect(out.toByteArray()).removed());
        }
    }

    @Test void carriesPicturesNotesAndPrintSettingsPastTheExpandedBand() throws Exception {
        var png=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aCdwAAAAASUVORK5CYII=");
        var bytes=new ByteArrayOutputStream();
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(template()))){
            var sheet=book.getSheetAt(0);
            sheet.getPrintSetup().setLandscape(true);
            sheet.getOddHeader().setCenter("采购部门");
            sheet.setRepeatingRows(CellRangeAddress.valueOf("1:2"));
            book.setPrintArea(0,0,3,0,3);
            sheet.setRowBreak(3);
            var drawing=sheet.createDrawingPatriarch();
            var a=new org.apache.poi.xssf.usermodel.XSSFClientAnchor(0,0,0,0,0,3,1,4);
            drawing.createPicture(a,book.addPicture(png,XSSFWorkbook.PICTURE_TYPE_PNG));
            var note=drawing.createCellComment(new org.apache.poi.xssf.usermodel.XSSFClientAnchor(0,0,0,0,1,3,4,7));
            note.setAuthor("核对");note.setString("合计说明");
            sheet.getRow(3).createCell(1).setCellComment(note);
            sheet.getRow(3).getCell(3).setCellFormula("ROUND(SUM(D3:D3),2)");
            book.createSheet("摘要").createRow(0).createCell(0).setCellFormula("IF(1=1,SUM(采购建议!$D$3:$D$3),\"D3:D3\")");
            book.write(bytes);
        }
        var layout=new FlowLayout(new FlowLayout(bytes.toByteArray()).clean());
        var data=layout.fill(engine(),List.of(mark("D3","应收账款余额","rows")));
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(data))){
            var sheet=book.getSheetAt(0);
            assertTrue(sheet.getPrintSetup().getLandscape());
            assertEquals("采购部门",sheet.getOddHeader().getCenter());
            assertEquals("1:2",sheet.getRepeatingRows().formatAsString());
            assertTrue(book.getPrintArea(0).endsWith("$A$1:$D$5"));
            assertTrue(sheet.isRowBroken(4));
            assertEquals("合计说明",sheet.getRow(4).getCell(1).getCellComment().getString().getString());
            assertEquals("ROUND(SUM(D3:D4),2)",sheet.getRow(4).getCell(3).getCellFormula());
            assertEquals(550,sheet.getRow(4).getCell(3).getNumericCellValue());
            var cross=book.getSheetAt(1).getRow(0).getCell(0);
            assertEquals(550,cross.getNumericCellValue());
            assertTrue(cross.getCellFormula().contains("\"D3:D3\""));
            assertArrayEquals(png,book.getAllPictures().get(0).getData());
            var picture=(org.apache.poi.xssf.usermodel.XSSFPicture)sheet.getDrawingPatriarch().getShapes().get(0);
            assertEquals(4,picture.getClientAnchor().getRow1());
        }
    }
}
