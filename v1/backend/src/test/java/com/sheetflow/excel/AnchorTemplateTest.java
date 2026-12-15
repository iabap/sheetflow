package com.sheetflow.excel;

import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.*;
import static org.junit.jupiter.api.Assertions.*;

class AnchorTemplateTest {
    static byte[] fixture(boolean missing) throws Exception {
        try(var w=new XSSFWorkbook();var out=new ByteArrayOutputStream()) {
            var s=w.createSheet("函面"); s.setColumnWidth(0,42*256);s.setColumnWidth(1,22*256);
            s.createRow(0).createCell(0).setCellValue("财务版式样例 · 内测不得发函");
            s.createRow(1).createCell(0).setCellValue("致：{{CUSTOMER_NAME}}");
            s.createRow(2).createCell(0).setCellValue("{{CUSTOMER_CODE}}");
            s.createRow(3).createCell(1).setCellValue(missing?"{{TOTAL_BALANC}}":"{{TOTAL_BALANCE}}");
            var title=s.createRow(4); title.createCell(0).setCellValue("合同号");title.createCell(1).setCellValue("合同应收余额");
            var row=s.createRow(5); row.setHeightInPoints(31);row.createCell(0).setCellValue("{{CONTRACT.CONTRACT_NO}}");
            var amt=row.createCell(1);amt.setCellValue("{{CONTRACT.RECEIVABLE_BALANCE}}");var style=w.createCellStyle();style.setDataFormat(w.createDataFormat().getFormat("#,##0.00"));style.setBorderBottom(BorderStyle.THIN);amt.setCellStyle(style);
            s.createRow(6).createCell(1).setCellFormula("SUM(B6:B6)");
            s.createRow(7).createCell(0).setCellValue("盖章区（合成）");s.addMergedRegion(CellRangeAddress.valueOf("A8:B8"));w.setPrintArea(0,0,1,0,7);
            var image=new BufferedImage(32,16,BufferedImage.TYPE_INT_RGB);var g=image.createGraphics();g.setColor(java.awt.Color.BLUE);g.fillRect(0,0,32,16);g.dispose();var png=new ByteArrayOutputStream();ImageIO.write(image,"png",png);
            int idx=w.addPicture(png.toByteArray(),Workbook.PICTURE_TYPE_PNG);s.createDrawingPatriarch().createPicture(new XSSFClientAnchor(0,0,0,0,1,0,2,1),idx);
            var a=w.createSheet("往来");var detail=a.createRow(0);detail.createCell(0).setCellValue("{{LEDGER.GL_ACCOUNT}}");detail.createCell(1).setCellValue("{{LEDGER.AMOUNT}}");
            w.write(out);return out.toByteArray();
        }
    }
    @Test void cloneExpandsAndKeepsFinancialLayout() throws Exception {
        byte[] input=fixture(false);var check=AnchorTemplate.validate(input);assertTrue(check.isValid(),check.toString());
        byte[] rendered=AnchorTemplate.preview(input);
        try(var w=new XSSFWorkbook(new ByteArrayInputStream(rendered))){
            var s=w.getSheetAt(0);assertEquals("00001234",s.getRow(2).getCell(0).getStringCellValue());
            assertEquals("00003",s.getRow(7).getCell(0).getStringCellValue());
            assertEquals("SUM(B6:B8)",s.getRow(8).getCell(1).getCellFormula());
            assertEquals(0,new BigDecimal(s.getRow(8).getCell(1).getRawValue()).subtract(new BigDecimal("300.30")).abs().compareTo(BigDecimal.ZERO));
            assertEquals(CellType.NUMERIC,s.getRow(3).getCell(1).getCellType());
            assertEquals(s.getRow(5).getCell(1).getCellStyle().getIndex(),s.getRow(7).getCell(1).getCellStyle().getIndex());assertEquals(31,s.getRow(7).getHeightInPoints());
            assertEquals("A10:B10",s.getMergedRegion(0).formatAsString());assertEquals("盖章区（合成）",s.getRow(9).getCell(0).getStringCellValue());
            assertTrue(w.getPrintArea(0).endsWith("$B$10"),w.getPrintArea(0));assertEquals(1,s.getDrawingPatriarch().getShapes().size());assertEquals(1,w.getAllPictures().size());
            assertEquals("00001234",w.getSheetAt(1).getRow(0).getCell(0).getStringCellValue());assertTrue(s.getFooter().getCenter().contains("不得发函"));
        }
        Path folder=Path.of(System.getProperty("sheetflow.samples",System.getProperty("xzf.samples","target/m1-samples")));Files.createDirectories(folder);Files.write(folder.resolve("合成母版.xlsx"),input);Files.write(folder.resolve("三行合同样张.xlsx"),rendered);
    }
    @Test void typoIdentifiesCellAndMissingRequiredKey() throws Exception {
        byte[] input=fixture(true);var check=AnchorTemplate.validate(input);assertFalse(check.isValid());assertTrue(check.missing().contains("TOTAL_BALANCE"));assertTrue(check.errors().stream().anyMatch(e->e.contains("函面!B4")));assertThrows(IOException.class,()->AnchorTemplate.preview(input));
    }
    @Test void inputWorkbookRulesStillExcludeDrawings() throws Exception {
        byte[] input=fixture(false);assertThrows(IOException.class,()->ExcelWorkbook.open(new ByteArrayInputStream(input),"底稿"));
    }
}
