package com.company.confirmation.excel;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFClientAnchor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class ExcelOutput {
    private static final String MARK = "测试 / 不得正式发函";
    private static final String CUTOFF_NOTE = "R-03：截止日期仅展示；本批不按日期裁切。";
    private static final String BALANCE_NOTE = "函面余额取通过校验的底稿余额；流水净额仅供核对，不用于替换余额。";

    private ExcelOutput() {}

    static void render(ExcelEngine.Report report, String subjectName, String title, String address, String contact,
                       LocalDate cutoff, InputStream template, byte[] logo, OutputStream output) throws IOException {
        if (report == null || cutoff == null || output == null) throw new IOException("生成测试文件需提供预览结果、展示截止日和输出流");
        List<String> subtitles = template == null ? List.of("", "", "") : ExcelWorkbook.template(template);
        byte[] image = safeLogo(logo);
        // Close the compressor while leaving the caller's stream open.
        try (ZipOutputStream zip = new ZipOutputStream(new FilterOutputStream(output) {
            @Override public void close() throws IOException { flush(); }
        }, StandardCharsets.UTF_8)) {
            int ordinal = 0;
            for (ExcelEngine.Letter letter : report.letters()) {
                if (letter.blocked()) continue;
                try (XSSFWorkbook book = new XSSFWorkbook()) {
                    writeLetter(book, letter, subjectName, title, address, contact, cutoff, subtitles, image);
                    entry(zip, String.format(Locale.ROOT, "测试样张-%03d.xlsx", ++ordinal), book);
                }
            }
            try (XSSFWorkbook book = new XSSFWorkbook()) {
                writeRegister(book, report, subjectName, cutoff);
                entry(zip, "测试发函台账.xlsx", book);
            }
        }
    }

    static void renderAnchored(ExcelEngine.Report report, String subject, LocalDate cutoff, byte[] template, OutputStream output) throws IOException {
        renderTemplate(report,subject,cutoff,output,letter -> AnchorTemplate.render(template,letter,subject,cutoff));
    }
    interface LetterRenderer { byte[] render(ExcelEngine.Letter l)throws IOException; }
    static void renderTemplate(ExcelEngine.Report report,String subject,LocalDate cutoff,OutputStream output,LetterRenderer renderer)throws IOException {
        try (var zip = new ZipOutputStream(new FilterOutputStream(output) { @Override public void close() throws IOException { flush(); } }, StandardCharsets.UTF_8)) {
            int ordinal = 0;
            for (var letter : report.letters()) if (!letter.blocked()) {
                zip.putNextEntry(new ZipEntry(String.format(Locale.ROOT, "测试样张-%03d.xlsx", ++ordinal)));
                zip.write(renderer.render(letter)); zip.closeEntry();
            }
            try (var book = new XSSFWorkbook()) { writeRegister(book, report, subject, cutoff); entry(zip, "测试发函台账.xlsx", book); }
        }
    }

    static void renderJxls(ExcelEngine.Report report, String code, String name, LocalDate cutoff,
                           OutputStream output, LetterRenderer renderer) throws IOException {
        try (var zip = new ZipOutputStream(new FilterOutputStream(output) {
                 @Override public void close() throws IOException { flush(); }
             }, StandardCharsets.UTF_8); var book = new XSSFWorkbook()) {
            Styles styles = new Styles(book);
            var notes = book.createSheet("口径说明");
            notes.setColumnWidth(0, 23*256);
            notes.setColumnWidth(1, 94*256);
            headings(notes, styles, 0, "项目", "口径");
            line(notes, styles, 1, "发函主体", name + " · " + MARK);
            line(notes, styles, 2, "截止日", cutoff + "，仅展示，不按日期裁切流水或发货日期");
            line(notes, styles, 3, "出函单位", "按底稿询证函编号分函，同一编号内合并相同合同。金额单位为元。");
            var processing = report.letters().stream().findFirst().map(ExcelEngine.Letter::processing)
                    .orElse(ExcelEngine.Processing.DEFAULT);
            line(notes, styles, 4, "设备报表", "合同总价和累计收款分别相加，累计开票" +
                    (processing.sumInvoices() ? "按合同逐行相加" : "取合同最大值") + "，缺失按零。");
            line(notes, styles, 5, "函面合计", "已发货 + 未发货 = 底稿余额合计。有任一有效发货日期即视为整份合同已发货。");
            line(notes, styles, 6, "往来明细", "付款参考为空时" +
                    (processing.disableTextMatch() ? "不匹配" : "尝试按摘要唯一匹配") +
                    (processing.keepLedgerRows() ? "，逐笔列示" : "，抵消及税金调整按规则整理") + "，净额允许与函面不同。");
            line(notes, styles, 7, "列示方向", "RV、RE、DR 原符号记借方，其他类型反号记贷方。缺少凭证类型时按其他处理。");
            line(notes, styles, 8, "合计范围", "仅统计已生成函件。阻断原因及未归属流水见异常清单。");
            line(notes, styles, 9, "已知底稿余额", report.sourceTotal());
            line(notes, styles, 10, "阻断已知余额", report.blockedTotal());
            var register = book.createSheet("发函台账");
            var widths = new int[]{15,30,34,14,10,18,18,18,18,12,46};
            for (int i=0; i<widths.length; i++) register.setColumnWidth(i, widths[i]*256);
            headings(register, styles, 0, "编号","发函编号","客户名称","销区","合同数","已发货","未发货","函面合计","往来明细净额","状态","文件");
            register.createFreezePane(2,1);
            BigDecimal shippedTotal = BigDecimal.ZERO, net = BigDecimal.ZERO;
            int row = 1, count = 0;
            Set<String> used = new HashSet<>();
            var letters = new java.util.ArrayList<>(report.letters());
            if (letters.stream().allMatch(l -> l.group().matches("[0-9]+")))
                letters.sort(java.util.Comparator.comparing(l -> new java.math.BigInteger(l.group())));
            for (var letter : letters) {
                String file = "";
                BigDecimal shipped = null, unshipped = null;
                if (!letter.blocked()) {
                    var base = safePart(LetterLayout.padded(letter.group())) + " " + safePart(letter.name());
                    file = base+"-询证函.xlsx";
                    for (int k=2; !used.add(file.toLowerCase(Locale.ROOT)); k++) file = base+"-"+k+"-询证函.xlsx";
                    zip.putNextEntry(new ZipEntry("询证函/"+file));
                    zip.write(renderer.render(letter));
                    zip.closeEntry();
                    shipped = LetterLayout.shipped(letter);
                    unshipped = letter.balance().subtract(shipped);
                    shippedTotal = shippedTotal.add(shipped);
                    net = net.add(letter.ledgerNet());
                    count++;
                }
                var lines = letter.arLines();
                int contracts = (int)lines.stream().map(ExcelEngine.ArLine::contract).filter(java.util.Objects::nonNull).distinct().count();
                line(register, styles, row++, letter.group(), LetterLayout.number(code,cutoff,letter.group()), letter.name(),
                        lines.isEmpty() ? null : lines.get(0).zone(), contracts, shipped, unshipped,
                        letter.balanceComplete() ? letter.balance() : null, letter.ledgerNet(), letter.blocked() ? "阻断" : "OK", file);
            }
            line(register, styles, row, "合计", null, count+" 封", null, null, shippedTotal,
                    report.eligibleTotal().subtract(shippedTotal), report.eligibleTotal(), net);
            notes.getHeader().setCenter(MARK);
            register.getHeader().setCenter(MARK);
            writeIssues(book, styles, report);
            entry(zip, "发函台账.xlsx", book);
        }
    }

    private static String safePart(String value) {
        String clean = value.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").strip();
        return clean.substring(0, clean.offsetByCodePoints(0, Math.min(36, clean.codePointCount(0,clean.length()))));
    }

    private static void writeLetter(XSSFWorkbook book, ExcelEngine.Letter letter, String subjectName, String title,
                                    String address, String contact, LocalDate cutoff, List<String> subtitles, byte[] image) {
        Styles styles = new Styles(book);
        XSSFSheet face = sheet(book, styles, ExcelWorkbook.LETTER_SHEETS.get(0), subtitles.get(0), 24, 55, 20, 20);
        XSSFSheet equipment = sheet(book, styles, ExcelWorkbook.LETTER_SHEETS.get(1), subtitles.get(1), 12, 26, 19, 19, 19, 19, 22);
        XSSFSheet history = sheet(book, styles, ExcelWorkbook.LETTER_SHEETS.get(2), subtitles.get(2), 12, 26, 18, 18, 44, 19);
        line(face, styles, 4, "函件标题", title);
        line(face, styles, 5, "发函主体（测试）", subjectName);
        line(face, styles, 6, "客户名称", letter.name());
        line(face, styles, 7, "客户编码", letter.customer());
        line(face, styles, 8, "底稿函组（非正式号）", letter.group());
        line(face, styles, 9, "展示截止日", cutoff.toString());
        line(face, styles, 10, "经校验底稿余额", letter.balance());
        line(face, styles, 11, "回函地址（测试）", address);
        line(face, styles, 12, "回函联系人（测试）", contact);
        note(face, styles, 13, 4, BALANCE_NOTE);
        if (image != null) {
            int index = book.addPicture(image, XSSFWorkbook.PICTURE_TYPE_PNG);
            face.createDrawingPatriarch().createPicture(new XSSFClientAnchor(0, 0, 0, 0, 2, 4, 4, 9), index);
        }

        line(equipment, styles, 4, "发函主体（测试）", subjectName);
        line(equipment, styles, 5, "底稿函组 / 展示截止日", letter.group(), cutoff.toString());
        headings(equipment, styles, 7, "底稿行号", "合同号", "合同金额", "收款合计", "底稿余额", "原始已开票金额", "原始发货日期（不判定）");
        int row = 8;
        for (ExcelEngine.ArLine item : letter.arLines()) {
            line(equipment, styles, row++, item.row(), item.contract(), item.amount(), item.received(), item.balance(), item.invoiced(), item.shipDate());
        }
        line(equipment, styles, row, "底稿余额合计", null, null, null, letter.balance());
        equipment.createFreezePane(0, 8);

        line(history, styles, 4, "发函主体（测试）", subjectName);
        line(history, styles, 5, "底稿函组 / 展示截止日", letter.group(), cutoff.toString());
        note(history, styles, 6, 6, "仅列客户编码与付款参考唯一匹配且科目入选的有效流水；金额保留源符号，不推断借贷分栏。");
        headings(history, styles, 7, "源表行号", "合同号", "科目", "原始凭证日期", "源文本", "源金额");
        row = 8;
        for (ExcelEngine.LedgerLine item : letter.ledgerLines()) {
            line(history, styles, row++, item.row(), item.contract(), item.account(), item.date(), item.text(), item.amount());
        }
        if (letter.ledgerLines().isEmpty()) line(history, styles, row++, "无匹配流水");
        line(history, styles, row, "流水净额", null, null, null, null, letter.ledgerNet());
        history.createFreezePane(0, 8);
    }

    private static void writeRegister(XSSFWorkbook book, ExcelEngine.Report report, String subjectName, LocalDate cutoff) {
        Styles styles = new Styles(book);
        XSSFSheet register = sheet(book, styles, "发函台账", "仅合成数据内测，未签发，不生成正式函号。", 28, 24, 34, 22, 18, 18, 16, 24);
        line(register, styles, 4, "发函主体（测试）", subjectName);
        line(register, styles, 5, "展示截止日", cutoff.toString());
        line(register, styles, 6, "已知底稿余额合计", report.sourceTotal(), "可出样张余额", report.eligibleTotal(), "阻断已知余额", report.blockedTotal());
        headings(register, styles, 8, "底稿函组（非正式号）", "客户编码", "客户名称", "已知底稿余额", "余额是否完整", "状态", "匹配流水行数", "匹配流水净额");
        int row = 9;
        for (ExcelEngine.Letter letter : report.letters()) {
            line(register, styles, row++, letter.group(), letter.customer(), letter.name(), letter.balance(), letter.balanceComplete() ? "完整" : "不完整",
                    letter.blocked() ? "阻断，未出样张" : "已出测试样张", letter.ledgerRows(), letter.ledgerNet());
        }
        register.createFreezePane(0, 9);
        writeIssues(book, styles, report);
    }

    private static void writeIssues(XSSFWorkbook book, Styles styles, ExcelEngine.Report report) {
        XSSFSheet issues = sheet(book, styles, "异常清单", "按源工作表和 Excel 行号定位。", 15, 16, 28, 12, 77);
        headings(issues, styles, 4, "规则", "来源", "工作表", "行号", "说明");
        int row = 5;
        for (ExcelEngine.Issue issue : report.issues()) {
            line(issues, styles, row++, issue.rule(), "ar".equals(issue.source()) ? "底稿" : "明细账", issue.sheet(), issue.row(), issue.message());
        }
        issues.createFreezePane(0, 5);
    }

    private static XSSFSheet sheet(XSSFWorkbook book, Styles styles, String name, String subtitle, int... widths) {
        XSSFSheet sheet = book.createSheet(name);
        for (int i = 0; i < widths.length; i++) sheet.setColumnWidth(i, widths[i] * 256);
        sheet.getHeader().setCenter(MARK);
        sheet.getFooter().setCenter(MARK + " | &P / &N");
        sheet.setRepeatingRows(CellRangeAddress.valueOf("1:3"));
        sheet.setFitToPage(true);
        sheet.getPrintSetup().setFitWidth((short) 1);
        sheet.getPrintSetup().setFitHeight((short) 0);
        band(sheet, 0, widths.length, MARK + " | " + name, styles.banner, 29);
        if (!subtitle.isBlank()) note(sheet, styles, 1, widths.length, subtitle);
        note(sheet, styles, 2, widths.length, CUTOFF_NOTE);
        return sheet;
    }

    private static void note(XSSFSheet sheet, Styles styles, int at, int width, String text) {
        band(sheet, at, width, text, styles.note, 30);
    }

    private static void band(XSSFSheet sheet, int at, int width, String value, XSSFCellStyle style, int height) {
        Row row = sheet.createRow(at);
        row.setHeightInPoints(height);
        Cell cell = row.createCell(0);
        cell.setCellValue(value);
        cell.setCellStyle(style);
        sheet.addMergedRegion(new CellRangeAddress(at, at, 0, width - 1));
    }

    private static void headings(XSSFSheet sheet, Styles styles, int at, String... values) {
        Row row = sheet.createRow(at);
        row.setHeightInPoints(31);
        for (int i = 0; i < values.length; i++) {
            Cell cell = row.createCell(i);
            cell.setCellValue(values[i]);
            cell.setCellStyle(styles.heading);
        }
    }

    private static void line(XSSFSheet sheet, Styles styles, int at, Object... values) {
        Row row = sheet.createRow(at);
        for (int i = 0; i < values.length; i++) {
            Object value = values[i];
            if (value == null) continue;
            Cell cell = row.createCell(i);
            if (value instanceof BigDecimal money) {
                if (money.precision() > 15) cell.setCellValue(money.toPlainString());
                else {
                    cell.setCellValue(money.doubleValue());
                    cell.setCellStyle(styles.money);
                }
            } else if (value instanceof Integer number) cell.setCellValue(number);
            else {
                cell.setCellValue(value.toString()); // Even strings beginning with '=' remain text.
                cell.setCellStyle(styles.note);
            }
        }
    }

    private static void entry(ZipOutputStream out, String name, XSSFWorkbook book) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        book.write(out);
        out.closeEntry();
    }

    private static byte[] safeLogo(byte[] logo) throws IOException {
        if (logo == null || logo.length == 0) return null;
        if (logo.length > 2 * 1024 * 1024) throw new IOException("Logo 超过 2 MiB 上限");
        try (MemoryCacheImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(logo))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("Logo 仅支持 PNG 或 JPEG");
            ImageReader reader = readers.next();
            try {
                if (!List.of("png", "jpeg").contains(reader.getFormatName().toLowerCase(Locale.ROOT))) {
                    throw new IOException("Logo 仅支持 PNG 或 JPEG");
                }
                reader.setInput(input, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w <= 0 || h <= 0 || (long) w * h > 4_000_000) throw new IOException("Logo 尺寸超过 400 万像素上限");
                double scale = Math.min(1.0, Math.min(320.0 / w, 150.0 / h));
                BufferedImage clean = new BufferedImage(Math.max(1, (int) (w * scale)), Math.max(1, (int) (h * scale)), BufferedImage.TYPE_INT_ARGB);
                Graphics2D graphics = clean.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    graphics.drawImage(reader.read(0), 0, 0, clean.getWidth(), clean.getHeight(), null);
                } finally {
                    graphics.dispose();
                }
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                if (!ImageIO.write(clean, "png", bytes)) throw new IOException("无法写入安全 Logo");
                return bytes.toByteArray();
            } finally {
                reader.dispose();
            }
        } catch (RuntimeException e) {
            throw new IOException("Logo 无法解析", e);
        }
    }

    static byte[] sample(String kind) throws IOException {
        try (XSSFWorkbook book = new XSSFWorkbook(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            Styles styles = new Styles(book);
            boolean trial = kind.startsWith("trial-");
            if (trial) kind = kind.substring("trial-".length());
            if ("ar".equalsIgnoreCase(kind)) {
                XSSFSheet sheet = book.createSheet("合成底稿");
                line(sheet, styles, 0, "内测合成数据，请勿用于正式发函");
                headings(sheet, styles, 2, "询证函编号", "SAP代码", "客户名称", "合同号", "合同金额", "收款合计", "应收账款余额", "已开票金额", "车间发货日期", "销区", "型号规格");
                if (trial) {
                    line(sheet, styles, 3, "01", "0000009001", "合成客户甲", "HT100001", new BigDecimal("100"), new BigDecimal("20"), new BigDecimal("80"), new BigDecimal("80"), null, "示例一区", "设备 A");
                    line(sheet, styles, 4, "01", "0000009001", "合成客户甲", "HT100001", new BigDecimal("60"), new BigDecimal("10"), new BigDecimal("50"), new BigDecimal("80"), "2026-10-12", "示例一区", "设备 A");
                } else {
                    line(sheet, styles, 3, "TEST-A", "0000009001", "合成客户甲", "TEST000001", new BigDecimal("1000.25"), new BigDecimal("400.25"), new BigDecimal("600.00"), new BigDecimal("500.00"), "2026-11-02","示例一区","设备 A");
                    line(sheet, styles, 4, "TEST-B", "0000009001", "合成客户甲", "TEST000002", new BigDecimal("200.00"), new BigDecimal("250.00"), new BigDecimal("-50.00"), null, null,"示例一区","设备 B");
                }
            } else if ("ledger".equalsIgnoreCase(kind)) {
                XSSFSheet sheet = book.createSheet("Sheet1");
                line(sheet, styles, 0, "内测合成数据，请勿用于正式发函");
                headings(sheet, styles, 1, "客户", "付款参考", "总帐金额", "总账科目", "凭证日期", "文本", "凭证类型", "凭证编号", "反记账");
                if (trial) {
                    line(sheet, styles, 2, "0000009001", null, new BigDecimal("160"), "1122010020", "2026-10-08", "销售 HT100001", "RV", "100001", "");
                    line(sheet, styles, 3, "0000009001", "HT100001", new BigDecimal("-30"), "1122010020", "2026-10-09", "合成收款", "ZR", "100002", "");
                    line(sheet, styles, 4, "0000009001", "HT100001", new BigDecimal("15"), "1122010020", "2026-10-10", "调整", "SA", "100003", "");
                    line(sheet, styles, 5, "0000009001", "HT100001", new BigDecimal("-15"), "1122010020", "2026-10-11", "冲回调整", "SA", "100004", "");
                } else {
                    line(sheet, styles, 2, "0000009001", "TEST000001", new BigDecimal("1000.25"), "1122010020", "2026-10-08", "合成应收","RV","100001","");
                    line(sheet, styles, 3, "0000009001", "TEST000001", new BigDecimal("-400.25"), "1122010020", "2026-11-03", "合成收款（在测试展示截止日之后）","ZR","100002","");
                    line(sheet, styles, 4, "0000009001", "TEST000002", new BigDecimal("-50.00"), "2204010020", "2026-10-28", "合成预收","ZR","100003","");
                }
            } else {
                throw new IOException("未知合成样例类型；支持 ar、ledger");
            }
            book.write(bytes);
            return bytes.toByteArray();
        }
    }

    private static final class Styles {
        final XSSFCellStyle banner;
        final XSSFCellStyle heading;
        final XSSFCellStyle note;
        final XSSFCellStyle money;

        Styles(XSSFWorkbook book) {
            banner = book.createCellStyle();
            XSSFFont prominent = book.createFont();
            prominent.setBold(true);
            prominent.setColor(IndexedColors.WHITE.getIndex());
            prominent.setFontHeightInPoints((short) 16);
            banner.setFont(prominent);
            banner.setFillForegroundColor(IndexedColors.DARK_RED.getIndex());
            banner.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            heading = book.createCellStyle();
            XSSFFont bold = book.createFont();
            bold.setBold(true);
            heading.setFont(bold);
            heading.setFillForegroundColor(IndexedColors.PALE_BLUE.getIndex());
            heading.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            heading.setWrapText(true);
            note = book.createCellStyle();
            note.setWrapText(true);
            money = book.createCellStyle();
            money.setDataFormat(book.createDataFormat().getFormat("#,##0.00;-#,##0.00"));
        }
    }
}
