package com.company.confirmation.excel;

import com.company.confirmation.excel.FlowEngine.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipFile;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FlowScaleTest {
    @TempDir Path dir;
    private static Plan plan(int header,FlowBatch.Split split){
        return new Plan(List.of(new Source("输入","",header)),List.of(),
                List.of(new Output("结果","输入",List.of())),"",List.of(),split);
    }
    private static FlowEngine run(Plan plan,Upload upload){
        var engine=new FlowEngine();
        var files=List.of(List.of(upload));
        var trial=engine.run(plan,files);
        assertNull(trial.error());
        return engine;
    }
    private static Path fixture(String name)throws IOException{
        return Files.createDirectories(Path.of("target/ui-fixtures")).resolve(name);
    }

    @Test void legacyWorkbook()throws Exception{
        var out=new ByteArrayOutputStream();
        try(var book=new HSSFWorkbook()){
            var sheet=book.createSheet("商品明细");
            sheet.createRow(0).createCell(0).setCellValue("测试明细");
            var header=sheet.createRow(1);
            String[] names={"货号","日期","数量","合计"};
            for(int i=0;i<names.length;i++)header.createCell(i).setCellValue(names[i]);
            var row=sheet.createRow(2);
            row.createCell(0).setCellValue(1234);
            row.createCell(1).setCellValue(LocalDate.of(2026,1,2));
            for(int i=0;i<2;i++){
                var style=book.createCellStyle();
                style.setDataFormat(book.createDataFormat().getFormat(i==0?"000000":"yyyy-mm-dd"));
                row.getCell(i).setCellStyle(style);
            }
            row.createCell(2).setCellValue(3.5);
            row.createCell(3).setCellFormula("C3*2");
            book.createSheet("备用").createRow(0).createCell(0).setCellValue("备注");
            book.setSheetHidden(1,true);
            book.write(out);
        }
        Files.write(fixture("legacy.xls"),out.toByteArray());
        var upload=new Upload("legacy.XLS",out.toByteArray());
        var hints=FlowEngine.inspect(upload,null,null);
        assertEquals(2,hints.size());
        assertTrue(hints.get(1).hidden());
        assertEquals(2,hints.get(0).header());
        var values=List.of("001234","2026-01-02","3.5","7");
        assertEquals(values,hints.get(0).preview().get(0).values());
        assertEquals(values,run(plan(2,null),upload).outputSamples().get(0).rows().get(0).values());
    }

    @Test void csvEncodingsQuotingAndDiagnostics()throws Exception{
        String text="测试发票\r\n编号,发票号码,备注,金额\r\n001234,202612345678901234,\"华东,折扣\"\"甲\"\"\n换行\",12.5\r\n002345,202612345678901235,测试,7.5";
        byte[] gbk=text.getBytes(Charset.forName("GBK"));
        Files.write(fixture("invoices.csv"),gbk);
        for(byte[] data:List.of(gbk,text.getBytes(StandardCharsets.UTF_8),("\ufeff"+text).getBytes(StandardCharsets.UTF_8))){
            var upload=new Upload("发票.CSV",data);
            var hint=FlowEngine.inspect(upload,null,null).get(0);
            assertEquals("Sheet1",hint.sheet());
            assertEquals(2,hint.header());
            assertEquals(2,hint.rowCount());
            assertEquals(List.of("001234","202612345678901234","华东,折扣\"甲\"\n换行","12.5"),hint.preview().get(0).values());
            assertEquals(List.of("测试发票"),FlowEngine.inspect(upload,0,1).get(0).fields());
            var config=new ObjectMapper().readValue("""
                    {"sources":[{"name":"输入","header":2}],"steps":[{"op":"group","name":"汇总","input":"输入",
                    "keys":[],"metrics":[{"field":"金额","fn":"sum","as":"总计"}]}],"outputs":[{"input":"汇总","sheet":"总计"}]}
                    """,Plan.class);
            var engine=new FlowEngine();
            var files=List.of(List.of(upload));
            var trial=engine.run(config,files);
            assertNull(trial.error());
            assertEquals(4,trial.stages().get(0).rows().get(1).origins().get(0).row());
            assertEquals("20",trial.outputs().get(0).rows().get(0).values().get(0));
            assertEquals("PASS",FlowDataInspector.inspect(config,false,files,engine,trial).local().status());
        }
        var tab=new Upload("tab.csv","\n甲\t乙\nA\tB".getBytes(StandardCharsets.UTF_8));
        assertEquals(List.of("甲","乙"),FlowEngine.inspect(tab,null,null).get(0).fields());
        assertThrows(IllegalArgumentException.class,()->FlowEngine.inspect(new Upload("bad.csv","a,b\n1,\"".getBytes()),null,null));
    }

    private static Upload rows(int n){
        var csv=new StringBuilder("编号,金额\n");
        for(int i=1;i<=n;i++)csv.append("00").append(i).append(",1.25\n");
        return new Upload("scale.csv",csv.toString().getBytes(StandardCharsets.UTF_8));
    }
    @Test void streamingRoundTrip()throws Exception{
        var input=rows(50_000);
        assertEquals(10,FlowEngine.inspect(input,null,null).get(0).preview().size());
        var config=new ObjectMapper().readValue("""
                {"sources":[{"name":"输入","header":1}],"steps":[{"op":"calc","name":"加工","input":"输入",
                "field":"金额","fn":"mul","arg":"2","constant":true,"as":"结果"}],"outputs":[{"input":"加工","sheet":"输出"}]}
                """,Plan.class);
        var engine=run(config,input);
        Path target=dir.resolve("result.xlsx");
        long start=System.nanoTime();
        try(var out=Files.newOutputStream(target)){engine.exportTo(out);}
        System.out.printf("SXSSF rows=50000 elapsed_ms=%d bytes=%d%n",(System.nanoTime()-start)/1_000_000,Files.size(target));
        try(var book=new XSSFWorkbook(target.toFile())){
            var sheet=book.getSheetAt(0);
            assertEquals(50001,sheet.getPhysicalNumberOfRows());
            assertEquals("编号",sheet.getRow(0).getCell(0).getStringCellValue());
            for(int i=1;i<=50000;i++){
                assertEquals("00"+i,sheet.getRow(i).getCell(0).getStringCellValue());
                assertEquals(2.5,sheet.getRow(i).getCell(2).getNumericCellValue());
            }
        }
        assertEquals(50000,FlowEngine.inspect(new Upload("result.xlsx",Files.readAllBytes(target)),0,1).get(0).rowCount());
    }

    @Test void diskArchiveAndCancellation()throws Exception{
        var plan=plan(1,new FlowBatch.Split("输入","编号","{分组}",Map.of()));
        var batch=new FlowBatch(run(plan,rows(250)),plan,null);
        var path=dir.resolve("test.zip");
        var progress=new AtomicInteger();
        assertThrows(CancellationException.class,()->batch.archiveTo(path,(d,t,f)->progress.set(d),()->progress.get()==2));
        try(var files=Files.list(dir)){assertEquals(0,files.count());}
        progress.set(0);
        long start=System.nanoTime();
        batch.archiveTo(path,(done,total,file)->{
            assertEquals(250,total);
            assertEquals(progress.incrementAndGet(),done);
        },()->false);
        System.out.printf("ZIP files=250 elapsed_ms=%d bytes=%d%n",(System.nanoTime()-start)/1_000_000,Files.size(path));
        try(var zip=new ZipFile(path.toFile())){
            assertEquals(250,zip.size());
            for(int i=1;i<=250;i++){
                try(var in=zip.getInputStream(zip.getEntry("00"+i+".xlsx"));var book=new XSSFWorkbook(in)){
                    assertEquals("00"+i,book.getSheetAt(0).getRow(1).getCell(0).getStringCellValue());
                }
            }
        }
    }
}
