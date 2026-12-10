package com.company.confirmation.excel;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.common.usermodel.HyperlinkType;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipInputStream;

import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExcelEngineTest {
    private static final LocalDate CUTOFF = LocalDate.of(2026, 10, 31);
    private static final String[] AR_HEADERS = {"编号", "SAP 代码", "客户名称", "合同号", "合同金额", "收款合计", "应收帐款余额", "累计开票", "发货日期"};
    private static final String[] LEDGER_HEADERS = {"客户", "付款参考", "总帐金额", "总帐科目", "凭证日期", "文本"};
    private final ExcelEngine engine = new ExcelEngine();

    @Test
    void syntheticSamplesRoundTripWithoutCutoffFilteringOrFormalNumber() throws Exception {
        ExcelEngine.Report report = preview(engine.sample("ar"), engine.sample("ledger"), Map.of(), null);
        assertThat(report.sourceTotal()).isEqualByComparingTo("550.00");
        assertThat(report.eligibleTotal()).isEqualByComparingTo("550.00");
        assertThat(report.issues()).isEmpty();
        assertThat(report.letters()).extracting(ExcelEngine.Letter::ledgerRows).containsExactly(2, 1);
        assertThat(report.letters()).extracting(ExcelEngine.Letter::customer).containsOnly("0000009001");
        String json = new ObjectMapper().writeValueAsString(report);
        assertThat(new ObjectMapper().readValue(json, ExcelEngine.Report.class)).isEqualTo(report);

        Map<String, byte[]> books = zip(render(report, null, null));
        assertThat(books.keySet()).containsExactly("测试样张-001.xlsx", "测试样张-002.xlsx", "测试发函台账.xlsx");
        try (XSSFWorkbook letter = new XSSFWorkbook(in(books.get("测试样张-001.xlsx")))) {
            assertThat(letter.getNumberOfSheets()).isEqualTo(3);
            assertThat(letter.getSheetAt(0).getRow(10).getCell(1).getNumericCellValue()).isEqualTo(600.00);
            assertThat(letter.getSheetAt(0).getRow(9).getCell(1).getStringCellValue()).isEqualTo("2026-10-31");
            assertThat(letter.getSheetAt(1).getRow(8).getCell(6).getStringCellValue()).isEqualTo("2026-11-02");
            assertThat(letter.getSheetAt(2).getRow(9).getCell(3).getStringCellValue()).isEqualTo("2026-11-03");
            assertThat(letter.getSheetAt(2).getRow(9).getCell(5).getNumericCellValue()).isEqualTo(-400.25);
        }
        for (byte[] book : books.values()) try (XSSFWorkbook result = new XSSFWorkbook(in(book))) {
            for (Sheet sheet : result) {
                assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).contains("测试", "不得正式发函");
                assertThat(sheet.getRow(2).getCell(0).getStringCellValue()).contains("仅展示", "不按日期裁切");
                assertThat(sheet.getHeader().getCenter()).contains("测试");
                assertThat(sheet.getFooter().getCenter()).contains("测试");
                for (Row row : sheet) for (Cell cell : row) assertThat(cell.getCellType()).isNotEqualTo(CellType.FORMULA);
            }
        }
    }

    @Test
    void blocksMixedCustomersEvenWhenEveryAmountReconcilesAndBlocksOffsettingAmountErrors() throws Exception {
        byte[] ar = excel(book -> {
            Sheet sheet = book.createSheet("底稿");
            row(sheet, 5, (Object[]) AR_HEADERS);
            row(sheet, 6, "混函", "001", "合成甲", "A", 100, 30, 70);
            row(sheet, 7, "混函", "002", "合成乙", "B", 200, 50, 150);
            row(sheet, 8, "抵消", "003", "合成丙", "C", 100, 20, 81);
            row(sheet, 9, "抵消", "003", "合成丙", "D", 100, 20, 79);
            row(sheet, 10, "有效", "004", "合成丁", "E", 80, 60, 20);
        });
        ExcelEngine.Report report = preview(ar, emptyLedger(), Map.of(), null);
        assertThat(report.letters()).extracting(ExcelEngine.Letter::blocked).containsExactly(true, true, false);
        assertThat(report.sourceTotal()).isEqualByComparingTo("400.00");
        assertThat(report.eligibleTotal()).isEqualByComparingTo("20.00");
        assertThat(report.blockedTotal()).isEqualByComparingTo("380.00");
        assertThat(report.issues()).extracting(ExcelEngine.Issue::row).containsExactly(8, 9, 10);
        assertThat(report.issues()).extracting(ExcelEngine.Issue::rule).containsExactly("R-01", "AMOUNT", "AMOUNT");
        assertThat(zip(render(report, null, null))).hasSize(2);
    }

    @Test
    void logsUnassignedOrAmbiguousReferencesWithoutGuessingAndUsesOnlyExactPair() throws Exception {
        byte[] ar = excel(book -> {
            Sheet s = book.createSheet("底稿");
            row(s, 0, (Object[]) AR_HEADERS);
            row(s, 1, "A", "0001", "合成甲", "C1", 10, 0, 10);
            row(s, 2, "A", "0001", "合成甲", "C1", 20, 0, 20);
            row(s, 3, "B", "0001", "合成甲", "C2", 10, 0, 10);
            row(s, 4, "C", "0001", "合成甲", "C2", 10, 0, 10);
            row(s, 5, "D", "0002", "合成乙", "C1", 10, 0, 10);
        });
        byte[] ledger = excel(book -> {
            book.createSheet("指引");
            Sheet s = book.createSheet("Sheet1");
            row(s, 3, (Object[]) LEDGER_HEADERS);
            row(s, 4, "0001", "C1", "9.99", "1122010020", "2026/11/1", "合成");
            row(s, 5, "0001", null, 10, "1122010020", "2026-10-31", "C1");
            row(s, 6, "0001", "C2", 10, "1122010020", "2026-10-31", "合成");
            row(s, 7, 1, "C1", 10, "1122010020", "2026-10-31", "前导零不可猜测");
            row(s, 8, "0001", "C1", 100, "1121010050", "2026-10-31", "科目不在默认白名单");
            row(s, 9, "0002", "C1", "-4.50", "2204010020", "2026.11.01", "合成");
        });
        ExcelEngine.Report report = preview(ar, ledger, Map.of(), null);
        assertThat(report.letters()).extracting(ExcelEngine.Letter::ledgerRows).containsExactly(1, 0, 0, 1);
        assertThat(report.letters().get(0).ledgerNet()).isEqualByComparingTo("9.99");
        assertThat(report.letters().get(0).balance()).isEqualByComparingTo("30.00");
        assertThat(report.letters().get(3).ledgerNet()).isEqualByComparingTo("-4.50");
        assertThat(report.issues()).extracting(ExcelEngine.Issue::row).containsExactly(6, 7, 8);
        assertThat(report.issues()).extracting(ExcelEngine.Issue::message).anyMatch(x -> x.contains("不解析摘要"))
                .anyMatch(x -> x.contains("多个函组"));
    }

    @Test
    void appliesAllHeaderOverridesAndAnExplicitAccountWhitelist() throws Exception {
        String[] arKeys = {"group", "customer", "name", "contract", "amount", "received", "balance", "invoiced", "shipDate"};
        String[] ledgerKeys = {"customer", "contract", "amount", "account", "date", "text"};
        Map<String, String> mapping = new LinkedHashMap<>();
        String[] ah = new String[arKeys.length];
        String[] lh = new String[ledgerKeys.length];
        for (int i = 0; i < ah.length; i++) mapping.put("ar." + arKeys[i], ah[i] = "A" + i);
        for (int i = 0; i < lh.length; i++) mapping.put("ledger." + ledgerKeys[i], lh[i] = "L" + i);
        byte[] ar = excel(book -> {
            Sheet s = book.createSheet("底稿");
            row(s, 5, (Object[]) ah);
            row(s, 6, "A", "001", "合成甲", "C", "1,000.90", 900, "100.90", "5.00", "20261102");
        });
        byte[] ledger = excel(book -> {
            Sheet s = book.createSheet("流水");
            row(s, 5, (Object[]) lh);
            row(s, 6, "001", "C", 321, "1122010020", "2026-10-01", "默认科目不入本次");
            row(s, 7, "001", "C", 111, "TESTACCT", "2026-11-01", "配置科目");
        });
        ExcelEngine.Report report = preview(ar, ledger, mapping, Set.of("TESTACCT"));
        assertThat(report.eligibleTotal()).isEqualByComparingTo("100.90");
        assertThat(report.letters().get(0).ledgerNet()).isEqualByComparingTo("111.00");
        assertThat(report.letters().get(0).arLines().get(0).invoiced()).isEqualByComparingTo("5.00");
        assertThat(report.letters().get(0).arLines().get(0).shipDate()).isEqualTo("2026-11-02");
        assertThat(report.letters().get(0).ledgerLines().get(0).text()).isEqualTo("配置科目");
        assertThat(preview(ar, ledger, mapping, Set.of()).letters().get(0).ledgerRows()).isZero();
        mapping.put("ar.shipDate", "wrong");
        assertThatThrownBy(() -> preview(ar, ledger, mapping, Set.of("TESTACCT"))).isInstanceOf(IOException.class).hasMessageContaining("ar.shipDate");
    }

    @Test
    void refusesCachedFormulaAmountsAndNeverInventsMissingBalance() throws Exception {
        byte[] ar = excel(book -> {
            Sheet s = book.createSheet("底稿");
            row(s, 0, (Object[]) AR_HEADERS);
            row(s, 1, "A", "001", "合成甲", "C", 10, 2, null);
            Cell formula = s.getRow(1).createCell(6);
            formula.setCellFormula("10-2");
            book.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(formula);
            row(s, 2, "B", "002", "合成乙", "D", "错误", null, "9.99");
            row(s, 3, "C", "003", "合成丙", "E", "1.001", 0, 1);
        });
        ExcelEngine.Report report = preview(ar, emptyLedger(), Map.of(), null);
        assertThat(report.letters()).extracting(ExcelEngine.Letter::blocked).containsOnly(true);
        assertThat(report.letters()).extracting(ExcelEngine.Letter::balanceComplete).containsExactly(false, true, true);
        assertThat(report.letters().get(0).arLines().get(0).balance()).isNull();
        assertThat(report.sourceTotal()).isEqualByComparingTo("10.99");
        assertThat(report.eligibleTotal()).isEqualByComparingTo("0");
        assertThat(report.blockedTotal()).isEqualByComparingTo("10.99");
        assertThat(zip(render(report, null, null))).containsOnlyKeys("测试发函台账.xlsx");
    }

    @Test
    void refusesBlankLedgerAmountForUniquelyIdentifiedGroup() throws Exception {
        byte[] ledger = excel(book -> {
            Sheet s = book.createSheet("Sheet1");
            row(s, 0, (Object[]) LEDGER_HEADERS);
            row(s, 1, "0000009001", "TEST000002", null, "1122010020", "2026-10-31", "合成");
        });
        ExcelEngine.Report report = preview(engine.sample("ar"), ledger, Map.of(), null);
        assertThat(report.letters()).extracting(ExcelEngine.Letter::blocked).containsExactly(false, true);
        assertThat(report.blockedTotal()).isEqualByComparingTo("-50.00");
        assertThat(report.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.rule()).isEqualTo("AMOUNT");
            assertThat(issue.row()).isEqualTo(2);
        });
    }

    @Test
    void acceptsRestrictedTemplateSubtitlesAndEmbedsSanitizedLogo() throws Exception {
        byte[] template = template(book -> book.getSheetAt(0).getRow(0).getCell(0).setCellValue("=静态副标题"));
        engine.validateTemplate(in(template));
        ByteArrayOutputStream logo = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(12, 6, BufferedImage.TYPE_INT_RGB), "png", logo);
        ExcelEngine.Report report = preview(engine.sample("ar"), engine.sample("ledger"), Map.of(), null);
        Map<String, byte[]> result = zip(render(report, template, logo.toByteArray()));
        try (XSSFWorkbook letter = new XSSFWorkbook(in(result.get("测试样张-001.xlsx")))) {
            Cell subtitle = letter.getSheetAt(0).getRow(1).getCell(0);
            assertThat(subtitle.getCellType()).isEqualTo(CellType.STRING);
            assertThat(subtitle.getStringCellValue()).isEqualTo("=静态副标题");
            assertThat(letter.getAllPictures()).hasSize(1);
        }
    }

    @Test
    void rejectsUnsupportedTemplateContentsMalformedFilesAndLargeDimensions() throws Exception {
        assertThatThrownBy(() -> engine.validateTemplate(in(template(book -> book.getSheetAt(0).getRow(0).getCell(0).setCellFormula("1+1")))))
                .isInstanceOf(IOException.class).hasMessageContaining("静态副标题");
        assertThatThrownBy(() -> engine.validateTemplate(in(template(book -> {
            var link = book.getCreationHelper().createHyperlink(HyperlinkType.URL);
            link.setAddress("https://example.invalid/");
            book.getSheetAt(1).getRow(0).getCell(0).setHyperlink(link);
        })))).isInstanceOf(IOException.class).hasMessageContaining("外链");
        assertThatThrownBy(() -> engine.validateTemplate(in(template(book -> book.setSheetHidden(0, true)))))
                .isInstanceOf(IOException.class).hasMessageContaining("可见");
        assertThatThrownBy(() -> engine.validateTemplate(in(template(book -> book.getSheetAt(1).createRow(10001).createCell(0).setCellValue("远处")))))
                .isInstanceOf(IOException.class).hasMessageContaining("最大行号");
        assertThatThrownBy(() -> engine.validateTemplate(in(new byte[]{1, 2, 3}))).isInstanceOf(IOException.class).hasMessageContaining(".xlsx");
    }

    private ExcelEngine.Report preview(byte[] ar, byte[] ledger, Map<String, String> headers, Set<String> accounts) throws IOException {
        return engine.preview(in(ar), in(ledger), headers, accounts);
    }

    private byte[] render(ExcelEngine.Report report, byte[] template, byte[] logo) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        engine.render(report, "合成主体", "测试往来询证函", "合成地址", "合成联系人", CUTOFF,
                template == null ? null : in(template), logo, buffer);
        return buffer.toByteArray();
    }

    private static Map<String, byte[]> zip(byte[] bytes) throws IOException {
        Map<String, byte[]> result = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(in(bytes))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) result.put(entry.getName(), zip.readAllBytes());
        }
        return result;
    }

    private static byte[] emptyLedger() throws IOException {
        return excel(book -> row(book.createSheet("Sheet1"), 0, (Object[]) LEDGER_HEADERS));
    }

    private static byte[] template(Change change) throws IOException {
        return excel(book -> {
            for (String name : List.of("询证函", "设备报表", "往来明细")) row(book.createSheet(name), 0, "副标题");
            change.apply(book);
        });
    }

    private static byte[] excel(Change callback) throws IOException {
        try (var book = new XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            callback.apply(book);
            book.write(bytes);
            return bytes.toByteArray();
        }
    }

    @FunctionalInterface
    private interface Change { void apply(XSSFWorkbook book); }

    private static ByteArrayInputStream in(byte[] bytes) {
        return new ByteArrayInputStream(bytes);
    }

    private static void row(Sheet sheet, int at, Object... values) {
        Row row = sheet.createRow(at);
        for (int i = 0; i < values.length; i++) {
            if (values[i] == null) continue;
            Cell cell = row.createCell(i);
            if (values[i] instanceof Number number) cell.setCellValue(number.doubleValue());
            else cell.setCellValue(values[i].toString());
        }
    }
}
