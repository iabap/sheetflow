package com.sheetflow.excel;

import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.FlowLayout.Binding;
import java.io.*;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RegionTest {
    static byte[] template(int n)throws Exception{
        try(var book=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var s=book.createSheet("流水");
            var head=s.createRow(0);
            for(int i=0;i<4;i++)head.createCell(i).setCellValue("标题"+i);
            for(int i=1;i<=n;i++){
                var r=s.createRow(i);
                r.createCell(0).setCellValue("占位");
                r.createCell(3).setCellFormula("B"+(i+1)+"-C"+(i+1));
                if(i==n){r.setHeight((short)600);r.getCell(0).setCellValue("合同小计");}
            }
            var total=s.createRow(n+1);
            total.createCell(0).setCellValue("合计");
            total.createCell(1).setCellFormula("SUM(B2:B"+(n+1)+")");
            total.createCell(3).setCellFormula("D"+(n+1));
            book.write(out);return out.toByteArray();
        }
    }
    static FlowEngine engine(){
        var step=new Step("流水","ledger","源",null,List.of("合同"),List.of("收款"),null,"销售","columns","摘要",false,"合同应收小计",null,null);
        var plan=new Plan(List.of(new Source("源","",1)),List.of(step),List.of(new Output("输出","流水",List.of())),"",List.of());
        var engine=new FlowEngine();
        var csv="合同,销售,收款,摘要\nA,100,,蓝票\nA,-30,,红票\nA,,20,回款\nB,5,5,结清\n";
        var trial=engine.run(plan,List.of(List.of(new Upload("source.csv",csv.getBytes(java.nio.charset.StandardCharsets.UTF_8)))));
        assertNull(trial.error());
        var audit=TrialAudit.inspect(plan,engine,trial,null,false);
        assertEquals("CHECKED",audit.status());
        return engine;
    }
    @Test void expandShrinkAndReplace()throws Exception{
        var engine=engine();
        for(int n:List.of(2,6,12)){
            var layout=new FlowLayout(template(n));
            var marks=new ArrayList<>(List.of(new Binding("流水","A2","流水","摘要","rows",n+1,n+1,false),
                new Binding("流水","B2","流水","借方","rows"),new Binding("流水","C2","流水","贷方","rows"),
                new Binding("流水","D2","流水","滚动余额","rows",null,null,true)));
            assertThrows(IllegalArgumentException.class,()->layout.fill(engine,marks));
            marks.add(new Binding("流水","D"+(n+2),"源","合同","count",null,null,true));
            var bytes=layout.fill(engine,marks);
            try(var book=new XSSFWorkbook(new ByteArrayInputStream(bytes))){
                var s=book.getSheetAt(0);
                assertEquals(7,s.getLastRowNum());
                assertEquals(-30,s.getRow(2).getCell(1).getNumericCellValue());
                assertEquals(70,s.getRow(2).getCell(3).getNumericCellValue());
                assertEquals(50,s.getRow(4).getCell(3).getNumericCellValue());
                assertEquals("A合同应收小计",s.getRow(4).getCell(0).getStringCellValue());
                assertEquals(600,s.getRow(4).getHeight());
                assertEquals("SUM(B2:B7)",s.getRow(7).getCell(1).getCellFormula());
                assertEquals(4,s.getRow(7).getCell(3).getNumericCellValue());
            }
            assertTrue(RenderReview.compare(bytes,bytes).valuesMatch());
            assertFalse(RenderReview.compare(bytes,template(n)).valuesMatch());
        }
    }

    @Test void detectShortTotalAndKeepOriginalCoordinates()throws Exception{
        var source=template(3);
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(source));var out=new ByteArrayOutputStream()){
            var tab=book.getSheetAt(0);
            tab.getRow(4).getCell(1).setCellFormula("SUM(B2:B2)");
            book.write(out);
            var analysis=RenderReview.analyze(out.toByteArray());
            assertEquals(new RenderReview.Region("流水",2,4,List.of(4),5),analysis.candidates().get(0));
            assertEquals("B5",analysis.issues().get(0).cell());
            var marks=List.of(new Binding("流水","A2","流水","摘要","rows",4,4,false),
                    new Binding("流水","B2","流水","借方","rows"),
                    new Binding("流水","D5","源","合同","count",null,null,true));
            var rendered=new FlowLayout(out.toByteArray()).fill(engine(),marks);
            assertEquals(0,RenderReview.analyze(rendered).issueCount());
        }
    }
    @Test void rejectOverlapsAndImplicitOverwrite()throws Exception{
        var layout=new FlowLayout(template(4));
        var engine=engine();
        var region=new Binding("流水","A2","流水","摘要","rows",5,null,false);
        assertThrows(IllegalArgumentException.class,()->layout.fill(engine,List.of(region,new Binding("流水","C4","流水","摘要","first"))));
        assertThrows(IllegalArgumentException.class,()->layout.fill(engine,List.of(new Binding("流水","D2","流水","滚动余额","rows"))));
    }
}
