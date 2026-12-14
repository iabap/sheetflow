package com.company.confirmation.excel;

import java.io.*;
import java.util.List;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.company.confirmation.excel.TemplateEditor.Edit;

class TemplateEditorTest {
    @Test void bindUnmarkedWorkbookAndPreserveDataAndFormatting() throws Exception {
        byte[] source;
        try(var book = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            var sheet=book.createSheet("自制");
            sheet.createRow(0).createCell(0).setCellValue("核对");
            sheet.createRow(1).createCell(0).setCellValue(23.45);
            sheet.createRow(2).createCell(1).setCellValue("余额");
            sheet.createRow(3).createCell(1);
            sheet.setColumnWidth(1,6666);
            book.write(out);
            source=out.toByteArray();
        }
        assertFalse(JxlsTemplate.validate(source).isValid());
        var edited=TemplateEditor.apply(source,List.of(
                new Edit("自制","B2","致：${customer.name}",null,null),
                new Edit("自制","B3","${summary.totalBalance}",null,null),
                new Edit("自制","A4","${c.contractNo}","equipment","B4"),
                new Edit("自制","B4","${c.contractAmount}",null,null)));
        assertTrue(JxlsTemplate.validate(edited).isValid());
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(JxlsTemplate.preview(edited,3)))) {
            var sh=book.getSheetAt(0);
            assertEquals("致：合成客户甲",sh.getRow(1).getCell(1).getStringCellValue());
            assertEquals(23.45,sh.getRow(1).getCell(0).getNumericCellValue());
            assertEquals(6666,sh.getColumnWidth(1));
            assertEquals("HT-2026-003",sh.getRow(5).getCell(0).getStringCellValue());
        }
        assertFalse(JxlsTemplate.validate(source).isValid());
    }

    @Test void layoutDropsFormulasAndNotesAndCreatesFreshAreas() throws Exception {
        byte[] source=getClass().getResourceAsStream("/templates/jxls-standard.xlsx").readAllBytes();
        var layout=TemplateEditor.layout(source);
        var view=WorkbookView.create(layout,true,3,true);
        assertEquals(3,view.sheets().size());
        assertEquals(6,view.sheets().get(0).lines().get(0).cells().get(0).across());
        assertEquals(3, JxlsTemplate.validate(layout).commands().size());
        assertEquals("",view.sheets().get(1).lines().get(8).cells().get(4).text());
        assertEquals("",view.sheets().get(1).lines().get(7).cells().get(0).note());
    }

    @Test void rejectUnsafeEditsAndValidateIncompleteDrafts() throws Exception {
        byte[] source=getClass().getResourceAsStream("/templates/jxls-standard.xlsx").readAllBytes();
        for(var edit:List.of(new Edit("询证函","A5","=OTHER(A1)",null,null),
                new Edit("询证函","A5","x","postings","A6"),
                new Edit("询证函","B1","x",null,null),
                new Edit("询证函","A101","x",null,null),
                new Edit("询证函","A1","x","unknown","A1")))
            assertThrows(IOException.class,()->TemplateEditor.apply(source,List.of(edit)));
        var draft=TemplateEditor.apply(source,List.of(new Edit("询证函","F14","",null,null)));
        assertFalse(JxlsTemplate.validate(draft).isValid());
        var repaired=TemplateEditor.apply(draft,List.of(new Edit("询证函","F14","${summary.totalBalance}","none",null)));
        assertTrue(JxlsTemplate.validate(repaired).isValid());
    }
}
