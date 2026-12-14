package com.company.confirmation.excel;

import com.company.confirmation.excel.FlowEngine.*;
import com.company.confirmation.excel.FlowLayout.Binding;
import com.company.confirmation.excel.FlowBatch.Split;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipInputStream;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlowBatchTest {
    private static byte[] book(String[][] rows) throws IOException {
        try(var wb=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=wb.createSheet("对账");
            for(int i=0;i<rows.length;i++){
                var row=sheet.createRow(i);
                for(int j=0;j<rows[i].length;j++){
                    String v=rows[i][j];
                    var cell=row.createCell(j);
                    if(v.startsWith("="))cell.setCellFormula(v.substring(1));
                    else if(v.matches("[0-9]+"))cell.setCellValue(Double.parseDouble(v));
                    else cell.setCellValue(v);
                }
            }
            wb.write(out);return out.toByteArray();
        }
    }
    private static List<List<Upload>> files(String extra) throws IOException {
        return List.of(List.of(new Upload("订单.xlsx",book(new String[][]{
                {"客户编号","商品","订单金额"},{"C01","键盘","100"},{"C02","书","30"},{"C01","笔","20"}}))),
                List.of(new Upload("回款.xlsx",book(new String[][]{
                {"编码","收款金额"},{"C01","60"},{"C01","10"},{extra,"5"}}))));
    }
    private static Plan plan(String pattern){
        return new Plan(List.of(new Source("订单","",1),new Source("回款","",1)),List.of(),
                List.of(new Output("销售","订单",List.of(new Column("商品","产品",null))),new Output("收款","回款",List.of())),"",
                List.of(new Binding("对账","B1","订单","客户编号","first"),new Binding("对账","A3","订单","商品","rows"),
                        new Binding("对账","B3","订单","订单金额","rows"),new Binding("对账","B6","回款","收款金额","rows"),
                        new Binding("对账","B8","回款","编码","count")),
                new Split("订单","客户编号",pattern,Map.of("回款","编码")));
    }
    private static FlowEngine engine(Plan plan,String extra) throws Exception {
        var engine=new FlowEngine();
        assertNull(engine.run(plan,files(extra)).error());
        return engine;
    }
    @Test void ordinaryZipGroupsBeforeProjectionAndDeduplicatesCleanNames() throws Exception {
        var p=plan("../账单:月报.xlsx");
        var e=new FlowEngine();
        var full=e.run(p,files("C01"));
        var batch=new FlowBatch(e,p,null);
        var preview=batch.preview(full,1);
        assertEquals("C02",preview.files().get(1).key());
        assertEquals(0,preview.outputs().get(1).count());
        assertEquals("书",preview.outputs().get(0).rows().get(0).values().get(0));
        try(var zip=new ZipInputStream(new ByteArrayInputStream(batch.archive()))){
            for(int i=0;i<2;i++){
                var name=zip.getNextEntry().getName();
                assertEquals(preview.files().get(i).name(),name);
                assertEquals(i==0?"_账单_月报.xlsx":"_账单_月报_2.xlsx",name);
                try(var wb=new XSSFWorkbook(new ByteArrayInputStream(zip.readAllBytes()))){
                    assertEquals("产品",wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue());
                    assertEquals(i==0?2:1,wb.getSheetAt(0).getLastRowNum());
                    assertEquals(i==0?3:0,wb.getSheetAt(1).getLastRowNum());
                }
            }
            assertNull(zip.getNextEntry());
        }
    }
    @Test void twoBandsHaveIndependentSizesAndLeaveTotalsInTheCorrectGroup() throws Exception {
        byte[] bytes=book(new String[][]{{"客户",""},{"商品","订单金额"},{"",""},{"订单合计","=SUM(B3:B3)"},
                {"回款","收款金额"},{"",""},{"回款合计","=SUM(B6:B6)"},{"收款笔数",""},{"余额","=B4-B7"}});
        Files.write(Files.createDirectories(Path.of("target/ui-fixtures")).resolve("bands.xlsx"),bytes);
        var p=plan("{序号}_{分组}_{客户编号}");
        var batch=new FlowBatch(engine(p,"C01"),p,new FlowLayout(bytes));
        try(var zip=new ZipInputStream(new ByteArrayInputStream(batch.archive()))){
            assertEquals("001_C01_C01.xlsx",zip.getNextEntry().getName());
            try(var wb=new XSSFWorkbook(new ByteArrayInputStream(zip.readAllBytes()))){
                var s=wb.getSheetAt(0);
                assertEquals("C01",s.getRow(0).getCell(1).getStringCellValue());
                assertEquals("SUM(B3:B4)",s.getRow(4).getCell(1).getCellFormula());
                assertEquals("SUM(B7:B9)",s.getRow(9).getCell(1).getCellFormula());
                assertEquals(3,s.getRow(10).getCell(1).getNumericCellValue());
                assertEquals(45,s.getRow(11).getCell(1).getNumericCellValue());
            }
            assertEquals("002_C02_C02.xlsx",zip.getNextEntry().getName());
            try(var wb=new XSSFWorkbook(new ByteArrayInputStream(zip.readAllBytes()))){
                var s=wb.getSheetAt(0);
                assertEquals("C02",s.getRow(0).getCell(1).getStringCellValue());
                assertEquals(0,s.getRow(7).getCell(1).getNumericCellValue());
                assertEquals(30,s.getRow(8).getCell(1).getNumericCellValue());
            }
        }
    }
    @Test void rejectsUnassignedGroupsAndAmbiguousFilenames() throws Exception {
        var p=plan("{分组}");
        for(String key:List.of("C03","")){
            var engine=engine(p,key);
            assertThrows(IllegalArgumentException.class,()->new FlowBatch(engine,p,null));
        }
        var e=engine(p,"C01");
        for(String pattern:List.of("{商品}","{不存在}","{分组","{}"))
            assertThrows(IllegalArgumentException.class,()->new FlowBatch(e,plan(pattern),null));
    }
}
