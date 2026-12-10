package com.company.confirmation.excel;
import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
class BrowserFixturesTest {
 static byte[] edit(byte[] bytes, Consumer<XSSFWorkbook> edit)throws Exception{try(var w=new XSSFWorkbook(new ByteArrayInputStream(bytes));var out=new ByteArrayOutputStream()){edit.accept(w);w.write(out);return out.toByteArray();}}
 @Test void createSyntheticUiCases()throws Exception{var e=new ExcelEngine();Path dir=Files.createDirectories(Path.of("target/ui-fixtures"));byte[] ar=e.sample("ar"), ledger=e.sample("ledger");var files=Map.of("ar",ar,"ledger",ledger,"mismatch",edit(ar,w->w.getSheetAt(0).getRow(3).getCell(6).setCellValue(590)),"mixed",edit(ar,w->{var row=w.getSheetAt(0).getRow(4);row.getCell(0).setCellValue("TEST-A");row.getCell(1).setCellValue("0000009999");}),"missing",edit(ledger,w->w.getSheetAt(0).getRow(2).getCell(1).setBlank()),"rename",edit(ar,w->w.getSheetAt(0).getRow(2).getCell(6).setCellValue("合成布局余额")),"invalid",JxlsTemplateTest.fixture("${customer.unknown}"));for(var it:files.entrySet())Files.write(dir.resolve(it.getKey()+".xlsx"),it.getValue());assertTrue(JxlsTemplate.validate(files.get("invalid")).errors().stream().anyMatch(x->x.contains("函面!A2")));}
}
