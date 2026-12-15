package com.sheetflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@WebMvcTest(controllers = WorkbenchController.class, properties = "sheetflow.group-claim=groups")
@Import(SecurityConfig.class)
class TemplatePreviewApiTest {
    @Autowired MockMvc mvc;
    @MockBean Workbench service;
    @MockBean ClientRegistrationRepository clients;
    static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    static byte[] template(boolean withBalance) throws IOException {
        try (var w = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            var s = w.createSheet("合成回函");
            s.setColumnWidth(1, 32 * 256); s.setColumnWidth(3, 24 * 256);
            s.createRow(0).createCell(1).setCellValue("隔离验证专用 · 不得发函");
            s.createRow(2).createCell(1).setCellValue("致：{{CUSTOMER_NAME}}");
            s.createRow(3).createCell(1).setCellValue("{{CUSTOMER_CODE}}");
            var balance = s.createRow(4); balance.createCell(1).setCellValue("期末余额");
            if (withBalance) balance.createCell(3).setCellValue("{{TOTAL_BALANCE}}");
            var lines = w.createSheet("合同清单");
            lines.setColumnWidth(1, 22 * 256); lines.setColumnWidth(3, 22 * 256);
            var labels = lines.createRow(1); labels.createCell(1).setCellValue("合同编号"); labels.createCell(3).setCellValue("应收余额");
            var row = lines.createRow(2); row.createCell(1).setCellValue("{{CONTRACT.CONTRACT_NO}}");
            var amount = row.createCell(3); amount.setCellValue("{{CONTRACT.RECEIVABLE_BALANCE}}");
            var style = w.createCellStyle(); style.setDataFormat(w.createDataFormat().getFormat("#,##0.00")); amount.setCellStyle(style);
            var total = lines.createRow(3); total.createCell(1).setCellValue("合计"); total.createCell(3).setCellFormula("SUM(D3:D3)"); total.getCell(3).setCellStyle(style);
            lines.createRow(4).createCell(1).setCellValue("复核签名（合成）");
            w.write(out); return out.toByteArray();
        }
    }

    ResultActions submit(String action, byte[] bytes) throws Exception {
        return mvc.perform(multipart("/api/schemes/template/" + action)
                .file(new MockMultipartFile("template", "alternate.xlsx", XLSX, bytes)).param("profileId", "42")
                .with(oidcLogin()).with(csrf()));
    }

    static void export(String name, byte[] bytes) throws IOException {
        String dir = System.getProperty("sheetflow.api.samples", System.getProperty("xzf.api.samples")); // No files written on ordinary regression runs.
        if (dir != null) Files.write(Files.createDirectories(Path.of(dir)).resolve(name), bytes);
    }

    @Test void inlinePreviewUsesPublisherScopeAndDistinguishesSampleFromUpload() throws Exception {
        mvc.perform(multipart("/api/schemes/template/view").param("profileId", "42")
                .param("templateMode", "JXLS_3").with(oidcLogin()).with(csrf()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.sheets[0].name").value("询证函"))
                .andExpect(jsonPath("$.sheets[1].lines[10].cells[4].text").value("143,000.50"));
        mvc.perform(multipart("/api/schemes/template/view")
                .file(new MockMultipartFile("template", "custom.xlsx", XLSX, template(true)))
                .param("profileId", "42").param("templateMode", "ANCHOR_V1")
                .with(oidcLogin()).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.sheets[0].name").value("合成回函"));
        verify(service,times(2)).requireTemplatePublisher(any(),eq(42L));
    }

    @Test void alternateLayoutReturnsItsOwnFilledWorkbook() throws Exception {
        byte[] input = template(true);
        submit("validate", input).andExpect(status().isOk()).andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.hits[?(@.key == 'TOTAL_BALANCE')].cell", org.hamcrest.Matchers.contains("合成回函!D5")));
        var response = submit("preview", input).andExpect(status().isOk()).andExpect(content().contentType(XLSX))
                .andExpect(header().exists("Content-Disposition")).andReturn().getResponse().getContentAsByteArray();
        try (var w = new XSSFWorkbook(new ByteArrayInputStream(response))) {
            var cover = w.getSheet("合成回函"); var detail = w.getSheet("合同清单");
            assertEquals("00001234", cover.getRow(3).getCell(1).getStringCellValue());
            var balance = cover.getRow(4).getCell(3); assertEquals(CellType.NUMERIC,balance.getCellType());
            assertEquals(0, new BigDecimal("300.30").compareTo(new BigDecimal(balance.getRawValue())));
            for(int i=0;i<3;i++) assertEquals("0000"+(i+1), detail.getRow(2+i).getCell(1).getStringCellValue());
            var sum = detail.getRow(5).getCell(3); assertEquals("SUM(D3:D5)", sum.getCellFormula());
            assertEquals(0, new BigDecimal("300.30").compareTo(new BigDecimal(sum.getRawValue())));
            assertEquals("复核签名（合成）", detail.getRow(6).getCell(1).getStringCellValue());
        }
        verify(service,times(2)).requireTemplatePublisher(any(),eq(42L)); verifyNoMoreInteractions(service);
        export("双表母版.xlsx", input); export("双表回函样张.xlsx", response);
    }

    @Test void missingBalanceIsDiagnosedAndPreviewReturnsNoWorkbook() throws Exception {
        byte[] input = template(false);
        submit("validate", input).andExpect(status().isOk()).andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.missing", org.hamcrest.Matchers.contains("TOTAL_BALANCE")));
        var bad = submit("preview", input).andExpect(status().isBadRequest()).andExpect(header().doesNotExist("Content-Disposition"))
                .andReturn().getResponse();
        assertNotEquals(XLSX,bad.getContentType());
        var bytes = bad.getContentAsByteArray(); assertFalse(bytes.length >= 2 && bytes[0]=='P' && bytes[1]=='K');
        verify(service,times(2)).requireTemplatePublisher(any(),eq(42L)); verifyNoMoreInteractions(service);
        export("缺少余额字段的母版.xlsx", input);
    }
}
