package com.sheetflow.excel;

import com.sheetflow.excel.ExcelEngine.ArLine;
import com.sheetflow.excel.ExcelEngine.LedgerLine;
import com.sheetflow.excel.ExcelEngine.Letter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import static java.math.BigDecimal.ZERO;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toList;

/** Presentation of a single letter. Source lines remain intact for audit and custom templates. */
final class LetterLayout {
    private LetterLayout() {}

    static String number(String code, java.time.LocalDate date, String group) {
        return "内测-" + code + "-" + date.getYear() + "-" + padded(group);
    }

    static String padded(String group) {
        return group.matches("[0-9]") ? "0"+group : group;
    }

    static BigDecimal shipped(Letter letter) {
        Set<String> shipped = new HashSet<>();
        for (var row : letter.arLines()) if (row.shipDate() != null) shipped.add(row.contract());
        return letter.arLines().stream().filter(r -> shipped.contains(r.contract()))
                .map(ArLine::balance).reduce(new BigDecimal("0.00"), BigDecimal::add);
    }

    static List<ArLine> equipment(Letter letter) {
        Map<String, ArLine> merged = new LinkedHashMap<>();
        for (var row : letter.arLines()) {
            merged.merge(row.contract(), row, (a,b) -> new ArLine(a.row(), a.contract(),
                    a.amount().add(b.amount()), a.received().add(b.received()), a.balance().add(b.balance()),
                    a.invoiced() == null ? b.invoiced() : b.invoiced() == null ? a.invoiced() :
                            letter.processing().sumInvoices() ? a.invoiced().add(b.invoiced()) : a.invoiced().max(b.invoiced()),
                    a.shipDate() == null ? b.shipDate() : a.shipDate(), a.zone(), a.model() == null ? b.model() : a.model()));
        }
        return List.copyOf(merged.values());
    }

    static boolean equipmentFits(Letter letter) {
        BigDecimal amount = ZERO, received = ZERO, invoiced = ZERO;
        var shipped = shipped(letter);
        if (!fits(shipped, letter.balance().subtract(shipped))) return false;
        for (var row : equipment(letter)) {
            var invoice = row.invoiced() == null ? ZERO : row.invoiced();
            if (!fits(row.amount(), row.received(), row.balance(), invoice, row.amount().subtract(invoice))) return false;
            amount = amount.add(row.amount());
            received = received.add(row.received());
            invoiced = invoiced.add(invoice);
        }
        return fits(amount, received, invoiced, amount.subtract(invoiced));
    }

    private static boolean fits(BigDecimal... amounts) {
        for (var amount : amounts)
            if (amount != null && !JxlsTemplate.fitsExcelPrecision(amount)) return false;
        return true;
    }

    static boolean postingsFit(Letter letter) {
        return postings(letter).stream().allMatch(p -> fits(p.debit(), p.credit(), p.balance()));
    }

    record Posting(LedgerLine source, String text, BigDecimal debit, BigDecimal credit,
                   BigDecimal balance, String note, boolean subtotal) {}

    static List<Posting> postings(Letter letter) {
        var groups = letter.ledgerLines().stream().collect(groupingBy(LedgerLine::contract));
        var result = new ArrayList<Posting>();
        for (var contract : equipment(letter)) {
            var rows = groups.get(contract.contract());
            if (rows == null) continue;
            if (!letter.processing().keepLedgerRows()) rows = displayed(rows);
            if (rows.isEmpty()) continue;
            rows.sort(Comparator.comparing(LedgerLine::date, Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparingInt(LedgerLine::row));
            BigDecimal debit = ZERO, credit = ZERO;
            for (var line : rows) {
                boolean invoice = Set.of("RV","RE","DR").contains(type(line));
                BigDecimal d = invoice ? line.amount() : ZERO;
                BigDecimal c = invoice ? ZERO : line.amount().negate();
                debit = debit.add(d);
                credit = credit.add(c);
                String text = line.text() == null || line.text().isBlank() ? fallback(line) : line.text().strip();
                result.add(new Posting(line, text, d.signum() == 0 ? null : d, c.signum() == 0 ? null : c,
                        debit.subtract(credit), text.contains("全电普票") ? "全电普票" : "", false));
            }
            result.add(new Posting(null, contract.contract()+"合同应收小计", debit, credit, debit.subtract(credit), "", true));
        }
        return result;
    }

    private static String type(LedgerLine line) {
        return Objects.toString(line.type(), "").toUpperCase(Locale.ROOT);
    }

    private static String fallback(LedgerLine line) {
        boolean advance = "2204010020".equals(line.account());
        return switch (type(line)) {
            case "RV" -> "开具发票";
            case "ZR" -> advance ? "收取预收款" : "收回应收";
            case "ZP" -> "付款";
            case "AB" -> advance ? "预收清账" : "应收清账";
            case "SA" -> advance ? "预收调整" : "预收转应收";
            case "DA","DZ" -> advance ? "凭证"+type(line) : "应收清账";
            case "ZS" -> advance ? "凭证ZS" : "冲销";
            default -> "凭证"+type(line);
        };
    }

    private static BigDecimal net(List<LedgerLine> rows) {
        return rows.stream().map(LedgerLine::amount).reduce(ZERO, BigDecimal::add);
    }

    private static void dropBalanced(List<LedgerLine> rows, Predicate<LedgerLine> match) {
        if (net(rows.stream().filter(match).toList()).signum() == 0) rows.removeIf(match);
    }

    private record Voucher(String number, String date) {}
    private record Correction(String contract, String date, BigDecimal amount) {}
    private static final Pattern TAX = Pattern.compile("只确认税金|冲销提前开票已确认销项");
    private static final Pattern ADJUSTMENT = Pattern.compile("提前开票未确认应收账款|冲销.*提前开票确认税金");

    // The standard letter passes one contract. A flow may pass a whole customer,
    // but a reversal still requires a known, identical contract on both sides.
    static List<LedgerLine> displayed(List<LedgerLine> source) {
        var rows = new ArrayList<>(source);
        dropBalanced(rows, e -> type(e).equals("SA"));
        var paired = new HashSet<Integer>();
        var candidates = new HashMap<Correction,List<LedgerLine>>();
        for (var line : rows) {
            if (line.contract() == null || line.contract().isBlank() || line.date() == null
                    || line.voucher() == null || line.amount().signum() == 0) continue;
            var bucket = candidates.computeIfAbsent(new Correction(line.contract(), line.date(),
                    line.amount().abs().stripTrailingZeros()), k -> new ArrayList<>());
            for (var previous : bucket) {
                if ((line.reversal() || previous.reversal()) && !line.voucher().equals(previous.voucher())
                        && line.amount().signum() != previous.amount().signum() && !paired.contains(previous.row())) {
                    paired.add(previous.row());
                    paired.add(line.row());
                    break;
                }
            }
            if (!paired.contains(line.row())) bucket.add(line);
        }
        rows.removeIf(e -> paired.contains(e.row()));
        var vouchers = rows.stream().filter(e -> e.voucher() != null && e.date() != null)
                .collect(groupingBy(e -> new Voucher(e.voucher(), e.date()), LinkedHashMap::new, toList()));
        for (var group : vouchers.values()) {
            boolean clearing = group.stream().allMatch(e -> Set.of("AB","DA","DZ").contains(type(e)));
            boolean empty = group.size() > 1 && group.stream().allMatch(e -> e.text() == null || e.text().isBlank());
            if ((clearing || empty) && net(group).signum() == 0) group.forEach(e -> paired.add(e.row()));
        }
        rows.removeIf(e -> paired.contains(e.row()));
        dropBalanced(rows, e -> TAX.matcher(Objects.toString(e.text(), "")).find());
        restoreInvoice(rows);
        if (net(rows).compareTo(net(source)) != 0) throw new IllegalStateException("列示前后流水净额不一致");
        return rows;
    }

    private static void restoreInvoice(List<LedgerLine> rows) {
        var adjustments = rows.stream().filter(e -> ADJUSTMENT.matcher(Objects.toString(e.text(), "")).find()).toList();
        if (adjustments.isEmpty()) return;
        var replacements = new HashMap<Integer,LedgerLine>();
        BigDecimal delta = ZERO;
        for (var e : rows) {
            if (!"1122010020".equals(e.account()) || e.amount().signum() <= 0 || e.text() == null
                    || !e.text().contains("只确认税金应收")) continue;
            if (ADJUSTMENT.matcher(e.text()).find()) return;
            var full = e.amount().multiply(BigDecimal.valueOf(113)).divide(BigDecimal.valueOf(13), 0, RoundingMode.HALF_EVEN);
            delta = delta.add(full.subtract(e.amount()));
            String text = e.text().replaceFirst("[（(][^（）()]*(?:税金|提前开票)[^（）()]*[）)]$", "").strip();
            replacements.put(e.row(), new LedgerLine(e.row(), e.contract(), full, e.account(), e.date(), text,
                    e.type(), e.voucher(), e.reversal()));
        }
        if (replacements.isEmpty() || delta.compareTo(net(adjustments)) != 0) return;
        rows.removeAll(new HashSet<>(adjustments));
        rows.replaceAll(e -> replacements.getOrDefault(e.row(), e));
    }
}
