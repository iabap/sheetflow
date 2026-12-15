package com.sheetflow.excel;

import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.FlowLayout.Binding;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.util.*;
import java.util.zip.ZipInputStream;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FlowMasterExampleTest {
    private static Plan plan() throws IOException {
        var steps=new ObjectMapper().readValue("""
            [
              {"name":"有效底稿","op":"filter","input":"导入底稿","field":"合同号","fn":"notEmpty"},
              {"name":"合同汇总","op":"group","input":"有效底稿","keys":["询证函编号","SAP代码","客户名称","合同号"],
               "metrics":[{"field":"合同金额","fn":"sum","as":"合同金额"},{"field":"收款合计","fn":"sum","as":"收款合计"},
                          {"field":"应收账款余额","fn":"sum","as":"应收账款余额"},{"field":"已开票金额","fn":"max","as":"已开票金额"},
                          {"field":"车间发货日期","fn":"first","as":"车间发货日期"}]},
              {"name":"计算未开票","op":"calc","input":"合同汇总","field":"合同金额","fn":"sub","arg":"已开票金额","as":"未开票金额"},
              {"name":"已发货合同","op":"filter","input":"计算未开票","field":"车间发货日期","fn":"notEmpty"},
              {"name":"未发货合同","op":"filter","input":"计算未开票","field":"车间发货日期","fn":"empty"},
              {"name":"应收预收科目","op":"filter","input":"FBL5N客户明细账","field":"总账科目","fn":"in","arg":"1122010020,2204010020","constant":true},
              {"name":"剔除重分类","op":"filter","input":"应收预收科目","field":"凭证类型","fn":"ne","arg":"SA","constant":true},
              {"name":"按凭证日期排序","op":"sort","input":"剔除重分类","field":"凭证日期","fn":"asc"},
              {"name":"逐合同计算余额","op":"ledger","input":"按凭证日期排序","keys":["客户","付款参考"],"field":"总帐金额","arg":"文本"}
            ]
            """,Step[].class);
        var marks=new ArrayList<>(List.of(
                new Binding("询证函","F2","计算未开票","询证函编号","first"),
                new Binding("询证函","B3","计算未开票","客户名称","first"),
                new Binding("询证函","F10","已发货合同","应收账款余额","sum"),
                new Binding("询证函","F12","未发货合同","应收账款余额","sum"),
                new Binding("往来明细","E9","剔除重分类","总帐金额","sum")));
        var equipment=List.of("合同号","合同金额","收款合计","应收账款余额","已开票金额","未开票金额");
        var transactions=List.of("凭证日期","文本","借方","贷方","滚动余额");
        for(int i=0;i<equipment.size();i++)marks.add(new Binding("设备报表","ACDEFG".charAt(i)+"8","计算未开票",equipment.get(i),"rows"));
        for(int i=0;i<transactions.size();i++)marks.add(new Binding("往来明细","ABCDE".charAt(i)+"8","逐合同计算余额",transactions.get(i),"rows"));
        return new Plan(List.of(new Source("导入底稿","Sheet1",2),new Source("FBL5N客户明细账","Sheet1",1)),
                List.of(steps),List.of(new Output("合同与开票","计算未开票",List.of()),new Output("合同流水","逐合同计算余额",List.of())),
                "",marks,new FlowBatch.Split("计算未开票","SAP代码","{客户名称}_{分组}_询证函",Map.of("逐合同计算余额","客户","剔除重分类","客户")));
    }

    @Test void readsSharedFormulasAndDropsOnlyTheFooterBeforeGrouping() throws Exception {
        var contracts=new Upload("导入底稿.xlsx",FlowMasterExample.contracts());
        var ledger=new Upload("FBL5N客户明细账.xlsx",FlowMasterExample.ledger());
        var a=FlowEngine.inspect(contracts,null,null).get(0);
        var b=FlowEngine.inspect(ledger,null,null).get(0);
        assertEquals(2,a.header());
        assertEquals(10,a.fields().size());
        assertEquals(1,b.header());
        assertEquals(13,b.fields().size());
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(contracts.bytes()))){
            var sheet=book.getSheetAt(0);
            assertEquals("A1:J1",sheet.getMergedRegion(0).formatAsString());
            assertTrue(DateUtil.isCellDateFormatted(sheet.getRow(2).getCell(7)));
            assertEquals("I4:I8",sheet.getRow(3).getCell(8).getCTCell().getF().getRef());
            assertEquals("F5-G5",sheet.getRow(4).getCell(8).getCellFormula());
            assertEquals("SUM(I3:I8)",sheet.getRow(8).getCell(8).getCellFormula());
            // A stale cache must never change the calculated balance.
            sheet.getRow(4).getCell(8).getCTCell().setV("999");
            var out=new ByteArrayOutputStream();
            book.write(out);
            contracts=new Upload(contracts.name(),out.toByteArray());
        }
        var result=new FlowEngine().run(plan(),List.of(List.of(contracts),List.of(ledger)));
        assertNull(result.error());
        assertEquals(List.of(7,13,6,5,5,3,2,12,10,10,15),result.stages().stream().map(Sample::count).toList());
        var ledgerEnums=result.stages().get(1).enums();
        assertEquals(List.of("1121010050","1122010020","2204010020"),ledgerEnums.get("总账科目"));
        assertEquals(List.of("DZ","RV","SA","ZR"),ledgerEnums.get("凭证类型"));
        assertFalse(ledgerEnums.containsKey("客户"));
        assertFalse(ledgerEnums.containsKey("客户名称"));
        assertFalse(ledgerEnums.containsKey("总帐金额"));
        assertTrue(result.stages().get(0).enums().isEmpty());
        assertEquals("1170000",result.stages().get(0).rows().get(6).values().get(8));
        var rows=result.outputs().get(0).rows();
        assertEquals(List.of("800000","480000","320000","500000","2026-08-31","300000"),rows.get(1).values().subList(4,10));
        assertEquals("",rows.get(4).values().get(8));
    }

    @Test void archivesThreeCustomersWithReconciledNumericTotalsAndExpandedFormulas() throws Exception {
        var plan=plan();
        var engine=new FlowEngine();
        var result=engine.run(plan,List.of(List.of(new Upload("导入底稿.xlsx",FlowMasterExample.contracts())),
                List.of(new Upload("FBL5N客户明细账.xlsx",FlowMasterExample.ledger()))));
        assertNull(result.error());
        var names=List.of("示例建材有限公司","示例投资有限公司","示例进出口有限公司");
        var codes=List.of("120930","122497","141713");
        int[] totals={420000,400000,350000}, shipped={420000,200000,0}, uninvoiced={300000,300000,500000};
        try(var template=getClass().getResourceAsStream("/templates/master.xlsx")){
            var batch=new FlowBatch(engine,plan,new FlowLayout(template.readAllBytes()));
            try(var zip=new ZipInputStream(new ByteArrayInputStream(batch.archive()))){
                for(int i=0;i<3;i++){
                    assertEquals(names.get(i)+"_"+codes.get(i)+"_询证函.xlsx",zip.getNextEntry().getName());
                    try(var book=new XSSFWorkbook(new ByteArrayInputStream(zip.readAllBytes()))){
                        assertEquals(3,book.getNumberOfSheets());
                        var face=book.getSheet("询证函");
                        assertEquals(names.get(i),face.getRow(2).getCell(1).getStringCellValue());
                        assertEquals(Integer.toString(i+1),face.getRow(1).getCell(5).getStringCellValue());
                        for(int row:List.of(9,11)){
                            var amount=face.getRow(row).getCell(5);
                            assertEquals(CellType.NUMERIC,amount.getCellType());
                            assertEquals(BorderStyle.THIN,amount.getCellStyle().getBorderTop());
                            assertEquals("#,##0.00",amount.getCellStyle().getDataFormatString());
                            assertEquals(row==9?shipped[i]:totals[i]-shipped[i],amount.getNumericCellValue());
                        }
                        assertEquals(totals[i],face.getRow(13).getCell(5).getNumericCellValue());
                        var equipment=book.getSheet("设备报表").getRow(i==2?9:10);
                        for(int col=2;col<=6;col++){
                            char letter="ABCDEFG".charAt(col);
                            assertEquals("SUM("+letter+"8:"+letter+(i==2?8:9)+")",equipment.getCell(col).getCellFormula());
                        }
                        assertEquals(totals[i],equipment.getCell(4).getNumericCellValue());
                        assertEquals(uninvoiced[i],equipment.getCell(6).getNumericCellValue());
                        var ledger=book.getSheet("往来明细");
                        assertEquals(totals[i],ledger.getRow(i==2?10:13).getCell(4).getNumericCellValue());
                    }
                }
                assertNull(zip.getNextEntry());
            }
        }
    }
}
