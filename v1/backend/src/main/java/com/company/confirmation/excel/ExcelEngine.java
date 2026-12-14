package com.company.confirmation.excel;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Offline, synthetic-data-only Excel processing for V1. */
public class ExcelEngine {
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final Set<String> DEFAULT_ACCOUNTS = Set.of("1122010020", "2204010020");
    private static final int MAX_GROUPS = 250;
    private static final int MAX_TEXT = 1024;
    private static final Pattern CONTRACT = Pattern.compile("\\b(BFGY[A-Z0-9]{6,}|[A-Z]{2,6}[0-9]{6,})\\b");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?");
    private static final List<DateTimeFormatter> DATE_FORMATS = List.of(DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.BASIC_ISO_DATE, DateTimeFormatter.ofPattern("uuuu/M/d").withResolverStyle(java.time.format.ResolverStyle.STRICT),
            DateTimeFormatter.ofPattern("uuuu.M.d").withResolverStyle(java.time.format.ResolverStyle.STRICT));
    private static final List<Field> AR = List.of(
            required("ar.group", "询证函编号", "编号"),
            required("ar.customer", "SAP代码", "客户编码"),
            required("ar.name", "客户名称"),
            required("ar.contract", "合同号"),
            required("ar.amount", "合同金额"),
            required("ar.received", "收款合计"),
            required("ar.balance", "应收账款余额", "应收帐款余额", "余额"),
            optional("ar.invoiced", "已开票金额", "累计开票"),
            optional("ar.shipDate", "车间发货日期", "发货日期"),
            optional("ar.zone", "销区"), optional("ar.model", "型号规格", "型号"));
    private static final List<Field> LEDGER = List.of(
            required("ledger.customer", "客户", "客户编码"),
            optional("ledger.contract", "付款参考"),
            required("ledger.amount", "总账金额", "总帐金额"),
            required("ledger.account", "总账科目", "总帐科目"),
            required("ledger.date", "凭证日期"),
            optional("ledger.text", "文本"), optional("ledger.type", "凭证类型"),
            optional("ledger.voucher", "凭证编号"), optional("ledger.reversal", "反记账", "反记帐"));

    public record Report(List<Letter> letters, List<Issue> issues, @com.fasterxml.jackson.annotation.JsonFormat(shape=com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) BigDecimal sourceTotal,
                         @com.fasterxml.jackson.annotation.JsonFormat(shape=com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) BigDecimal eligibleTotal, @com.fasterxml.jackson.annotation.JsonFormat(shape=com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) BigDecimal blockedTotal) {
        @com.fasterxml.jackson.annotation.JsonProperty(access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public String getContractDifference(){BigDecimal sum=ZERO;for(Letter l:letters)for(ArLine a:l.arLines()){if(a.amount()==null||a.received()==null||a.balance()==null)return null;sum=sum.add(a.amount().subtract(a.received()).subtract(a.balance()));}return sum.toPlainString();}
        public Report {
            letters = List.copyOf(letters);
            issues = List.copyOf(issues);
        }
    }

    public record Processing(boolean sumInvoices, boolean keepLedgerRows, boolean disableTextMatch) {
        static final Processing DEFAULT = new Processing(false, false, false);
        public static Processing from(Map<String, Boolean> rules) {
            return new Processing(rules.getOrDefault("sumInvoices", false),
                    rules.getOrDefault("keepLedgerRows", false), rules.getOrDefault("disableTextMatch", false));
        }
    }

    public record Letter(String group, String customer, String name, @com.fasterxml.jackson.annotation.JsonFormat(shape=com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) BigDecimal balance, boolean blocked,
                         int ledgerRows, @com.fasterxml.jackson.annotation.JsonFormat(shape=com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) BigDecimal ledgerNet, List<ArLine> arLines, List<LedgerLine> ledgerLines,
                         boolean balanceComplete, Processing processing) {
        public Letter(String group, String customer, String name, BigDecimal balance, boolean blocked,
                      int ledgerRows, BigDecimal ledgerNet, List<ArLine> arLines, List<LedgerLine> ledgerLines,
                      boolean balanceComplete) {
            this(group, customer, name, balance, blocked, ledgerRows, ledgerNet, arLines, ledgerLines,
                    balanceComplete, Processing.DEFAULT);
        }
        @com.fasterxml.jackson.annotation.JsonProperty(access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public String getShippedAmount() { return blocked ? null : LetterLayout.shipped(this).toPlainString(); }
        @com.fasterxml.jackson.annotation.JsonProperty(access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public String getUnshippedAmount() { return blocked ? null : balance.subtract(LetterLayout.shipped(this)).toPlainString(); }
        public Letter {
            // Older locked reports predate configurable processing.
            if (processing == null) processing = Processing.DEFAULT;
            arLines = List.copyOf(arLines);
            ledgerLines = List.copyOf(ledgerLines);
        }
    }

    public record Issue(String rule, String source, String sheet, int row, String message,List<String> groups) {}
    public record ArLine(int row, String contract, BigDecimal amount, BigDecimal received,
                         BigDecimal balance, BigDecimal invoiced, String shipDate, String zone, String model) {
        public ArLine(int row, String contract, BigDecimal amount, BigDecimal received,
                      BigDecimal balance, BigDecimal invoiced, String shipDate) {
            this(row, contract, amount, received, balance, invoiced, shipDate, null, null);
        }
    }
    public record LedgerLine(int row, String contract, BigDecimal amount, String account, String date, String text,
                             String type, String voucher, boolean reversal) {
        public LedgerLine(int row, String contract, BigDecimal amount, String account, String date, String text) {
            this(row, contract, amount, account, date, text, null, null, false);
        }
    }

    public Report preview(InputStream ar, InputStream ledger, Map<String, String> columns, Set<String> accounts)
            throws IOException {
        return preview(ar,ledger,columns,accounts,false,false);
    }

    public Report preview(InputStream ar, InputStream ledger, Map<String,String> columns, Set<String> accounts, boolean warnBalance, boolean blockUnmatched) throws IOException {
        return preview(ar, ledger, columns, accounts, warnBalance, blockUnmatched, false);
    }

    public Report preview(InputStream ar, InputStream ledger, Map<String, String> columns, Set<String> accounts,
                          boolean warnBalance, boolean blockUnmatched, boolean jxls) throws IOException {
        return preview(ar, ledger, columns, accounts, warnBalance, blockUnmatched, jxls, Processing.DEFAULT);
    }

    public Report preview(InputStream ar, InputStream ledger, Map<String, String> columns, Set<String> accounts,
                          boolean warnBalance, boolean blockUnmatched, boolean jxls, Processing processing) throws IOException {
        boolean matchText = jxls && !processing.disableTextMatch();
        Map<String, String> overrides = columns == null ? Map.of() : columns;
        Set<String> allowed = allowedAccounts(accounts);
        List<Issue> issues = new ArrayList<>();
        Map<String, Group> named = new LinkedHashMap<>();
        List<Group> groups = new ArrayList<>();
        Map<CustomerContract, Set<Group>> owners = new HashMap<>();
        String arSheet;
        String ledgerSheet;
        try (XSSFWorkbook book = ExcelWorkbook.open(ar, "底稿")) {
            XSSFSheet sheet = book.getSheetAt(0);
            arSheet = sheet.getSheetName();
            Header header = header(sheet, AR, overrides);
            for (Row row : sheet) {
                if (row.getRowNum() <= header.row || !header.hasData(row)) continue;
                String groupId = identifier(header.cell(row, "ar.group"));
                Group group = groupId == null ? null : named.get(groupId);
                if (group == null) {
                    if (groups.size() >= MAX_GROUPS) throw new IOException("底稿每批最多支持 " + MAX_GROUPS + " 个函组");
                    group = new Group(groupId == null ? "缺失函组（底稿第 " + excelRow(row) + " 行）" : groupId);
                    if (groupId != null) named.put(groupId, group);
                    groups.add(group);
                }
                String customer = identifier(header.cell(row, "ar.customer"));
                String name = text(header.cell(row, "ar.name"));
                String contract = identifier(header.cell(row, "ar.contract"));
                if (groupId == null || customer == null || name == null || contract == null) {
                    block(group, issues, "R-01", "ar", row, "函组、客户编码、客户名称或合同号缺失或无效");
                }
                if (customer != null && name != null) {
                    if (group.customer.isEmpty()) {
                        group.customer = customer;
                        group.name = name;
                    } else if (!group.customer.equals(customer) || !group.name.equals(name)) {
                        block(group, issues, "R-01", "ar", row, "同一函组包含不同客户编码或客户名称");
                    }
                }
                if (customer != null && contract != null) {
                    // Repeated rows of a contract in the same letter do not create additional owners.
                    owners.computeIfAbsent(new CustomerContract(customer, contract), k -> new LinkedHashSet<>()).add(group);
                }
                BigDecimal amount = money(header.cell(row, "ar.amount"));
                BigDecimal received = money(header.cell(row, "ar.received"));
                BigDecimal balance = money(header.cell(row, "ar.balance"));
                Cell invoice = header.cell(row, "ar.invoiced");
                BigDecimal invoiced = money(invoice);
                if (amount == null || received == null || balance == null || (!blank(invoice) && invoiced == null)) {
                    block(group, issues, "AMOUNT", "ar", row, "合同金额、收款合计、余额不能为空；金额须为两位以内的常量数值");
                }
                if (amount != null && received != null && balance != null && amount.subtract(received).compareTo(balance) != 0) {
                    String message="底稿余额不等于合同金额减收款合计："+amount+" − "+received+" − "+balance+" = "+amount.subtract(received).subtract(balance);
                    if(warnBalance) issues.add(issue("AMOUNT-WARN","ar",row,message)); else block(group, issues, "AMOUNT", "ar", row,message);
                }
                if (balance == null) group.balanceComplete = false;
                else group.balance = group.balance.add(balance);
                String shipDate = optionalData(issues, "ar", row, header.cell(row, "ar.shipDate"), "发货日期", true);
                group.arLines.add(new ArLine(excelRow(row), contract, amount, received, balance, invoiced, shipDate,
                        text(header.cell(row, "ar.zone")), text(header.cell(row, "ar.model"))));
            }
        }
        try (XSSFWorkbook book = ExcelWorkbook.open(ledger, "明细账")) {
            XSSFSheet sheet = book.getSheet("Sheet1");
            if (sheet == null) sheet = book.getSheetAt(0);
            ledgerSheet = sheet.getSheetName();
            Header header = header(sheet, LEDGER, overrides);
            for (Row row : sheet) {
                if (row.getRowNum() <= header.row || !header.hasData(row)) continue;
                String account = identifier(header.cell(row, "ledger.account"));
                if (account != null && !allowed.contains(account)) continue;
                String customer = identifier(header.cell(row, "ledger.customer"));
                String contract = identifier(header.cell(row, "ledger.contract"));
                BigDecimal amount = money(header.cell(row, "ledger.amount"));
                if (matchText && customer != null && blank(header.cell(row, "ledger.contract"))) {
                    var found = CONTRACT.matcher(Objects.toString(text(header.cell(row, "ledger.text")), ""))
                            .results().map(java.util.regex.MatchResult::group).distinct().limit(2).toList();
                    if (found.size() == 1 && owners.getOrDefault(new CustomerContract(customer, found.get(0)), Set.of()).size() == 1) {
                        contract = found.get(0);
                        issues.add(issue("R-02", "ledger", row, "付款参考为空，按摘要唯一匹配合同 " + contract));
                    }
                }
                Set<Group> matches = customer == null || contract == null ? Set.of()
                        : owners.getOrDefault(new CustomerContract(customer, contract), Set.of());
                Group owner = matches.size() == 1 ? matches.iterator().next() : null;
                if (account == null) {
                    block(owner, issues, "R-02", "ledger", row, "总账科目缺失或无效，未归属该笔流水");
                }
                if (amount == null) {
                    block(owner, issues, "AMOUNT", "ledger", row, "流水金额为空、非法或不是常量数值");
                }
                if (owner == null) {
                    if(blockUnmatched) { // Never assign the amount to a guessed contract. Hold all potentially affected letters.
                        for(Group g:groups) if(customer==null || customer.equals(g.customer)) g.blocked=true;
                    }
                    var affected=groups.stream().filter(g->customer==null||customer.equals(g.customer)).map(g->g.id).toList();
                    issues.add(new Issue("R-02","ledger",sheet.getSheetName(),excelRow(row),customer == null ? "客户编码为空或无效，未归属"
                            : contract == null ? (matchText ? "付款参考为空或无效，摘要未唯一匹配，未归属" : "付款参考为空或无效，不解析摘要，未归属")
                            : matches.isEmpty() ? "客户与合同未匹配任何函组，未归属" : "客户与合同匹配多个函组，未归属",affected));
                    continue;
                }
                if (account == null || amount == null) continue;
                String date = optionalData(issues, "ledger", row, header.cell(row, "ledger.date"), "凭证日期", true);
                String description = optionalData(issues, "ledger", row, header.cell(row, "ledger.text"), "流水文本", false);
                owner.ledgerLines.add(new LedgerLine(excelRow(row), contract, amount, account, date, description,
                        text(header.cell(row, "ledger.type")), identifier(header.cell(row, "ledger.voucher")),
                        "X".equalsIgnoreCase(text(header.cell(row, "ledger.reversal")))));
                owner.ledgerNet = owner.ledgerNet.add(amount);
            }
        }
        List<Letter> letters = new ArrayList<>();
        BigDecimal eligible = ZERO;
        BigDecimal blocked = ZERO;
        for (Group group : groups) {
            if (jxls && !group.blocked) {
                if (!JxlsTemplate.fitsExcelPrecision(group.balance)) {
                    group.blocked = true;
                    issues.add(new Issue("JXLS-PRECISION", "ar", arSheet, group.arLines.get(0).row(),
                            "本函组的底稿余额合计超过 Excel 的 15 位有效数字精度", List.of(group.id)));
                }
                if (!JxlsTemplate.fitsExcelPrecision(group.ledgerNet)) {
                    group.blocked = true;
                    issues.add(new Issue("JXLS-PRECISION", "ledger", ledgerSheet, group.ledgerLines.get(0).row(),
                            "本函组的流水净额超过 Excel 的 15 位有效数字精度", List.of(group.id)));
                }
            }
            if (jxls && !group.blocked) {
                var candidate = group.letter(processing);
                if (!LetterLayout.equipmentFits(candidate)) {
                    group.blocked = true;
                    issues.add(new Issue("JXLS-PRECISION", "ar", arSheet, group.arLines.get(0).row(),
                            "合并合同、发货分类或设备报表金额超过 Excel 的 15 位有效数字精度", List.of(group.id)));
                }
                if (!LetterLayout.postingsFit(candidate)) {
                    group.blocked = true;
                    issues.add(new Issue("JXLS-PRECISION", "ledger", ledgerSheet, group.ledgerLines.get(0).row(),
                            "流水滚动余额或合同小计超过 Excel 的 15 位有效数字精度", List.of(group.id)));
                }
            }
            letters.add(group.letter(processing));
            if (group.blocked) blocked = blocked.add(group.balance);
            else eligible = eligible.add(group.balance);
        }
        return new Report(letters, issues, eligible.add(blocked), eligible, blocked);
    }

    public void render(Report report, String subjectName, String title, String address, String contact, LocalDate cutoff,
                       InputStream template, byte[] logo, OutputStream output) throws IOException {
        ExcelOutput.render(report, subjectName, title, address, contact, cutoff, template, logo, output);
    }

    public void renderJxls(Report report,String code,String name,String batch,LocalDate cutoff,byte[] template,OutputStream output)throws IOException {
        ExcelOutput.renderJxls(report,code,name,cutoff,output,letter -> JxlsTemplate.letter(template,letter,code,name,batch,cutoff));
    }
    public void renderAnchored(Report report, String subject, LocalDate cutoff, byte[] template, OutputStream output) throws IOException {
        ExcelOutput.renderAnchored(report,subject,cutoff,template,output);
    }

    public void validateTemplate(InputStream template) throws IOException {
        ExcelWorkbook.template(template);
    }

    public byte[] sample(String kind) throws IOException {
        return ExcelOutput.sample(kind);
    }

    public record Sample(String kind,String sheet,int headerRow,int rows,List<String> headers,Map<String,List<String>> examples,Map<String,String> matched,List<String> missing,int score) {}
    public Sample inspect(InputStream input,String kind,Map<String,String> overrides) throws IOException {
        try(var book=ExcelWorkbook.open(input,"样本")) {
            Sample ar=inspectSheet(book.getSheetAt(0),"ar",AR,overrides);
            Sample ledger=inspectSheet(book.getSheet("Sheet1")==null?book.getSheetAt(0):book.getSheet("Sheet1"),"ledger",LEDGER,overrides);
            if("ar".equals(kind))return ar; if("ledger".equals(kind))return ledger;
            if(ar.score()==ledger.score() || Math.max(ar.score(),ledger.score())<2) throw new IOException("不能唯一识别文件类型，请分别放入对应槽位");
            return ar.score()>ledger.score()?ar:ledger;
        }
    }
    private static Sample inspectSheet(XSSFSheet sheet,String kind,List<Field> fields,Map<String,String> overrides) {
        Sample best=null; var fmt=new org.apache.poi.ss.usermodel.DataFormatter(Locale.ROOT);
        for(int i=0;i<6;i++){Row row=sheet.getRow(i); if(row==null)continue;
            Map<String,List<String>> examples=new LinkedHashMap<>(); List<String> heads=new ArrayList<>();
            for(Cell c:row){String label=text(c);if(label==null||label.length()>80)continue;heads.add(label);
                List<String> vals=new ArrayList<>();for(int j=i+1;j<=i+3;j++){Row rr=sheet.getRow(j);Cell cc=rr==null?null:rr.getCell(c.getColumnIndex()); if(cc!=null&&cc.getCellType()!=CellType.FORMULA){String v=fmt.formatCellValue(cc); vals.add(v.substring(0,Math.min(v.length(),100)));}}examples.put(label,vals);}
            Map<String,String> found=new LinkedHashMap<>();List<String> absent=new ArrayList<>();
            for(Field f:fields){List<String> aliases=overrides.containsKey(f.key)?List.of(overrides.get(f.key)):f.labels;var hits=heads.stream().filter(h->aliases.stream().anyMatch(a->normalize(h).equals(normalize(a)))).toList();if(hits.size()==1)found.put(f.key,hits.get(0));else if(f.required||overrides.containsKey(f.key))absent.add(f.key);}
            var sample=new Sample(kind,sheet.getSheetName(),i+1,Math.max(0,sheet.getLastRowNum()-i),heads,examples,found,absent,found.size());if(best==null||sample.score()>best.score()) best=sample;
        }return best!=null?best:new Sample(kind,sheet.getSheetName(),0,0,List.of(),Map.of(),Map.of(),fields.stream().filter(Field::required).map(Field::key).toList(),0);
    }

    private static Set<String> allowedAccounts(Set<String> accounts) throws IOException {
        if (accounts == null) return DEFAULT_ACCOUNTS;
        Set<String> result = new LinkedHashSet<>();
        for (String account : accounts) {
            if (account == null || account.isBlank() || account.length() > MAX_TEXT) throw new IOException("科目白名单包含无效值");
            result.add(account.strip());
        }
        return result;
    }

    private static Header header(XSSFSheet sheet, List<Field> fields, Map<String, String> overrides) throws IOException {
        List<String> missing = List.of();
        String ambiguity = null;
        int best = -1;
        for (int i = 0; i < 6; i++) {
            Row row = sheet.getRow(i);
            Map<String, List<Integer>> headings = new HashMap<>();
            if (row != null) for (Cell cell : row) {
                if (cell.getCellType() == CellType.STRING) {
                    headings.computeIfAbsent(normalize(cell.getStringCellValue()), k -> new ArrayList<>()).add(cell.getColumnIndex());
                }
            }
            Map<String, Integer> positions = new LinkedHashMap<>();
            Set<Integer> used = new LinkedHashSet<>();
            List<String> absent = new ArrayList<>();
            String duplicate = null;
            for (Field field : fields) {
                String override = overrides.get(field.key);
                boolean explicit = override != null && !override.isBlank();
                List<String> labels = explicit ? List.of(override) : field.labels;
                Set<Integer> hits = new LinkedHashSet<>();
                for (String label : labels) hits.addAll(headings.getOrDefault(normalize(label), List.of()));
                if (hits.isEmpty()) {
                    if (field.required || explicit) absent.add(field.key + "（" + labels.get(0) + "）");
                } else {
                    int col = hits.iterator().next();
                    if (hits.size() != 1 || !used.add(col)) duplicate = field.key;
                    positions.put(field.key, col);
                }
            }
            if (absent.isEmpty() && duplicate == null) return new Header(i, positions);
            if (absent.size() < best || best == -1) {
                best = absent.size();
                missing = absent;
                ambiguity = duplicate;
            }
        }
        throw new HeaderMismatch(inspectSheet(sheet, fields==AR?"ar":"ledger",fields,overrides),"工作表「" + sheet.getSheetName() + "」前 6 行没有明确的表头："
                + (missing.isEmpty() ? "重复或共用列 " + ambiguity : "缺少 " + String.join("、", missing)));
    }

    public static final class HeaderMismatch extends IOException {public final Sample sample;public HeaderMismatch(Sample sample,String message){super(message);this.sample=sample;}}
    private static String optionalData(List<Issue> issues, String source, Row row, Cell cell, String label, boolean date) {
        String value = date ? date(cell) : text(cell);
        if (value == null && !blank(cell)) {
            issues.add(issue(date ? "R-03" : "R-02", source, row, label + "非法或不是常量，已留空"));
        }
        return value;
    }

    private static String normalize(String label) {
        return label.replaceAll("[\\s\\p{Z}]", "").toLowerCase(Locale.ROOT);
    }

    private static String text(Cell cell) {
        if (cell == null || cell.getCellType() != CellType.STRING) return null;
        String value = cell.getStringCellValue().strip();
        return value.isEmpty() || value.length() > MAX_TEXT ? null : value;
    }

    private static String identifier(Cell cell) {
        String text = text(cell);
        if (text != null) return text;
        BigDecimal decimal = rawNumber(cell);
        if (decimal == null || decimal.precision() > 15 || decimal.signum() < 0) return null;
        decimal = decimal.stripTrailingZeros();
        if (decimal.scale() > 0 || decimal.precision() - decimal.scale() > 15) return null;
        String digits = decimal.toPlainString();
        String mask = cell.getCellStyle().getDataFormatString();
        if (mask != null && mask.matches("0{2,32}")) return "0".repeat(Math.max(0, mask.length()-digits.length())) + digits;
        return digits;
    }

    private static BigDecimal rawNumber(Cell cell) {
        if (!(cell instanceof XSSFCell xssf) || cell.getCellType() != CellType.NUMERIC) return null;
        String raw = xssf.getRawValue();
        if (raw == null || raw.length() > 64) return null;
        try {
            BigDecimal value = new BigDecimal(raw);
            return value.scale() < -24 || value.scale() > 24 ? null : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal money(Cell cell) {
        String text = text(cell);
        BigDecimal value;
        if (text != null) {
            if (text.length() > 32 || !DECIMAL.matcher(text).matches()) return null;
            value = new BigDecimal(text.replace(",", ""));
        } else {
            if (cell != null && cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) return null;
            value = rawNumber(cell);
        }
        if (value == null || value.precision() - value.scale() > 12 || value.stripTrailingZeros().scale() > 2) return null;
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }

    private static String date(Cell cell) {
        if (cell == null) return null;
        if (cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
            BigDecimal number = rawNumber(cell);
            if (number != null && number.signum() >= 0 && number.compareTo(BigDecimal.valueOf(2958465)) <= 0) {
                return cell.getLocalDateTimeCellValue().toLocalDate().toString();
            }
        }
        String text = text(cell);
        if (text == null || text.length() > 16) return null;
        for (DateTimeFormatter format : DATE_FORMATS) {
            try {
                return LocalDate.parse(text, format).toString();
            } catch (DateTimeParseException ignored) {
                // Try the next supported representation.
            }
        }
        return null;
    }

    private static boolean blank(Cell cell) {
        return cell == null || cell.getCellType() == CellType.BLANK
                || (cell.getCellType() == CellType.STRING && cell.getStringCellValue().isBlank());
    }

    private static int excelRow(Row row) {
        return row.getRowNum() + 1;
    }

    private static Issue issue(String rule, String source, Row row, String message) {
        return new Issue(rule, source, row.getSheet().getSheetName(), excelRow(row), message,List.of());
    }

    private static void block(Group group, List<Issue> issues, String rule, String source, Row row, String message) {
        if (group != null) group.blocked = true;
        issues.add(new Issue(rule,source,row.getSheet().getSheetName(),excelRow(row),message,group==null?List.of():List.of(group.id)));
    }

    private static Field required(String key, String... labels) {
        return new Field(key, true, List.of(labels));
    }

    private static Field optional(String key, String... labels) {
        return new Field(key, false, List.of(labels));
    }

    private record Field(String key, boolean required, List<String> labels) {}
    private record CustomerContract(String customer, String contract) {}

    private record Header(int row, Map<String, Integer> positions) {
        Cell cell(Row data, String key) {
            Integer col = positions.get(key);
            return col == null ? null : data.getCell(col);
        }
        boolean hasData(Row data) {
            return positions.values().stream().map(data::getCell).filter(Objects::nonNull).anyMatch(c -> !blank(c));
        }
    }

    private static final class Group {
        final String id;
        final List<ArLine> arLines = new ArrayList<>();
        final List<LedgerLine> ledgerLines = new ArrayList<>();
        String customer = "";
        String name = "";
        boolean blocked;
        boolean balanceComplete = true;
        BigDecimal balance = ZERO;
        BigDecimal ledgerNet = ZERO;

        Group(String id) {
            this.id = id;
        }

        Letter letter(Processing processing) {
            return new Letter(id, customer, name, balance, blocked, ledgerLines.size(), ledgerNet,
                    arLines, ledgerLines, balanceComplete, processing);
        }
    }
}
