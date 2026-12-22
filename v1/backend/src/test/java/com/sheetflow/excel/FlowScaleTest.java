package com.sheetflow.excel;

import com.sheetflow.excel.FlowEngine.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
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

    private static byte[] augmentXlsx(byte[] base,Map<String,byte[]> extraEntries,List<String> dirs,String extraContentTypes)throws IOException{
        var out=new ByteArrayOutputStream();
        try(var zis=new ZipInputStream(new ByteArrayInputStream(base));var zos=new ZipOutputStream(out)){
            for(String d:dirs){zos.putNextEntry(new ZipEntry(d));zos.closeEntry();}
            for(ZipEntry e;(e=zis.getNextEntry())!=null;){
                byte[] data=zis.readAllBytes();
                if("[Content_Types].xml".equals(e.getName())&&!extraContentTypes.isEmpty()){
                    String xml=new String(data,StandardCharsets.UTF_8).replace("</Types>",extraContentTypes+"</Types>");
                    data=xml.getBytes(StandardCharsets.UTF_8);
                }
                zos.putNextEntry(new ZipEntry(e.getName()));
                zos.write(data);
                zos.closeEntry();
            }
            for(var entry:extraEntries.entrySet()){
                zos.putNextEntry(new ZipEntry(entry.getKey()));
                zos.write(entry.getValue());
                zos.closeEntry();
            }
        }
        return out.toByteArray();
    }

    @Test void largeLedgerPreservesSparseCellsTypesHiddenSheetsAndRowNumbers()throws IOException{
        var out=new ByteArrayOutputStream();
        try(var book=new XSSFWorkbook()){
            var sheet=book.createSheet("明细");
            sheet.createRow(0).createCell(0).setCellValue("往来明细账");
            sheet.addMergedRegion(org.apache.poi.ss.util.CellRangeAddress.valueOf("A1:E1"));
            var header=sheet.createRow(1);
            String[] fields={"客户","日期","已清","金额","备注"};
            for(int i=0;i<fields.length;i++)header.createCell(i).setCellValue(fields[i]);
            var date=book.createCellStyle();
            date.setDataFormat(book.createDataFormat().getFormat("yyyy-mm-dd"));
            var code=book.createCellStyle();
            code.setDataFormat(book.createDataFormat().getFormat("000000"));
            for(int i=3;i<5004;i++){
                var row=sheet.createRow(i);
                row.createCell(0).setCellValue(i);
                row.getCell(0).setCellStyle(code);
                row.createCell(1).setCellValue(LocalDate.of(2026,10,1));
                row.getCell(1).setCellStyle(date);
                row.createCell(2).setCellValue(true);
                if(i!=3)row.createCell(3).setCellValue(-20.25);
                row.createCell(4).setCellValue(" 明细 ");
            }
            book.createSheet("隐藏").createRow(0).createCell(0).setCellValue("列");
            book.setSheetHidden(1,true);
            book.write(out);
        }
        var file=new Upload("FBL5N.XLSX",out.toByteArray());
        var grid=TabularReader.grid(file,new Source("源","明细",2),1,4,false,s->s);
        assertEquals(List.of("A1:E1"),grid.mergedRegions());
        assertEquals(new PreviewRow(4,List.of("[数值]","[日期]","[文本]","","[文本]")),grid.rows().get(2));
        var hints=FlowEngine.inspect(file,null,null);
        assertTrue(hints.get(1).hidden());
        var hint=hints.get(0);
        assertEquals(2,hint.header());
        assertEquals(5001,hint.rowCount());
        assertEquals(4,hint.preview().get(0).row());
        assertEquals(List.of("000003","2026-10-01","true","","明细"),hint.preview().get(0).values());
        assertEquals(hint,FlowEngine.inspect(file,0,2).get(0));
        var sample=run(plan(2,null),file).outputSamples().get(0);
        assertEquals(5001,sample.count());
        assertEquals(hint.preview().get(0).values(),sample.rows().get(0).values());
        assertEquals("-20.25",sample.rows().get(1).values().get(3));
    }

    @Test void readsSapAlvStyleXlsxWithDirectoriesTablesMetadataAndWideColumns()throws IOException{
        byte[] base;
        try(var book=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=book.createSheet("Sheet1");
            var head=sheet.createRow(0);
            var row=sheet.createRow(1);
            for(int c=0;c<80;c++){
                head.createCell(c).setCellValue(c==0?"客户":c==1?"总帐金额":"列"+c);
                if(c==1)row.createCell(c).setCellValue(420000.5);
                else row.createCell(c).setCellValue(c==0?"120930":"V"+c);
            }
            book.write(out);
            base=out.toByteArray();
        }
        var extras=new LinkedHashMap<String,byte[]>();
        extras.put("xl/tables/table1.xml","<table xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" id=\"1\" name=\"SAP\" displayName=\"SAP\" ref=\"A1:CB2\"/>".getBytes(StandardCharsets.UTF_8));
        extras.put("xl/metadata.xml","<metadata xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"/>".getBytes(StandardCharsets.UTF_8));
        extras.put("customXml/item1.xml","<sapExport version=\"1\"/>".getBytes(StandardCharsets.UTF_8));
        extras.put("xl/media/icon1.gif",new byte[]{'G','I','F','8','9','a',1,0,1,0});
        extras.put("xl/worksheets/_rels/sheet1.xml.rels",("""
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/table" Target="../tables/table1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="https://example.com" TargetMode="External"/>
                </Relationships>""").getBytes(StandardCharsets.UTF_8));
        String types="<Default Extension=\"gif\" ContentType=\"image/gif\"/>"
                +"<Override PartName=\"/xl/tables/table1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.table+xml\"/>"
                +"<Override PartName=\"/xl/metadata.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheetMetadata+xml\"/>"
                +"<Override PartName=\"/customXml/item1.xml\" ContentType=\"application/xml\"/>";
        byte[] sapXlsx=augmentXlsx(base,extras,List.of("_rels/","xl/","xl/worksheets/","xl/tables/"),types);
        var upload=new Upload("FBL5N.XLSX",sapXlsx);
        var hints=FlowEngine.inspect(upload,0,1);
        assertEquals(1,hints.size());
        assertEquals(80,hints.get(0).fields().size());
        assertEquals("客户",hints.get(0).fields().get(0));
        var trial=new FlowEngine().run(plan(1,null),List.of(List.of(upload)));
        assertNull(trial.error());
        assertEquals(1,trial.outputs().get(0).count());
        assertEquals("420000.5",trial.outputs().get(0).rows().get(0).values().get(1));
    }

    @Test void blocksDangerousMacroEmbeddedAndExternalLinkDataXlsx()throws IOException{
        byte[] base;
        try(var book=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=book.createSheet("Sheet1");
            sheet.createRow(0).createCell(0).setCellValue("A");
            sheet.createRow(1).createCell(0).setCellValue("1");
            book.write(out);
            base=out.toByteArray();
        }
        for(String dangerous:List.of("xl/vbaProject.bin","xl/embeddings/oleObject1.bin","xl/activeX/activeX1.xml","xl/externalLinks/externalLink1.xml")){
            byte[] bad=augmentXlsx(base,Map.of(dangerous,"<x/>".getBytes(StandardCharsets.UTF_8)),List.of(),"");
            assertThrows(IOException.class,()->FlowEngine.inspect(new Upload("bad.xlsx",bad),0,1),dangerous);
        }
        byte[] extRel=augmentXlsx(base,Map.of("xl/worksheets/_rels/sheet1.xml.rels",("""
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/externalLinkPath" Target="https://evil.invalid/a.xlsx" TargetMode="External"/>
                </Relationships>""").getBytes(StandardCharsets.UTF_8)),List.of(),"");
        assertThrows(IOException.class,()->FlowEngine.inspect(new Upload("ext.xlsx",extRel),0,1));
    }
}
