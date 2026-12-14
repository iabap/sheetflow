package com.company.confirmation.excel;

import java.math.BigDecimal;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellAddress;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFCell;

/** Only addresses of bound cells enter generated formulas. Keep the exact decimal cache for web readers. */
final class LetterFormulas {
    private LetterFormulas() {}

    private static void formula(Cell cell, String expression, BigDecimal amount) {
        if (cell == null || cell.getCellType() != CellType.NUMERIC) return;
        cell.setCellFormula(expression);
        ((XSSFCell)cell).getCTCell().setV(amount.toPlainString());
    }

    static void cover(Sheet sheet, Map<CellAddress,String> fields) {
        Map<String,Cell> cells = new HashMap<>();
        fields.forEach((at,key) -> {
            if (key.startsWith("summary.")) cells.put(key, sheet.getRow(at.getRow()).getCell(at.getColumn()));
        });
        var shipped = cells.get("summary.shippedAmount");
        var unshipped = cells.get("summary.unshippedAmount");
        var total = cells.get("summary.totalBalance");
        if (shipped != null && unshipped != null && total instanceof XSSFCell value) {
            formula(total, shipped.getAddress()+"+"+unshipped.getAddress(), new BigDecimal(value.getRawValue()));
        }
    }

    static void detail(Sheet sheet, int start, Map<String,Integer> columns, List<?> rows, boolean ledger,
                       Integer totalRow) {
        String left = ledger ? "l.debit" : "c.contractAmount";
        String right = ledger ? "l.credit" : "c.receivedAmount";
        if (!columns.containsKey(left) || !columns.containsKey(right)) return;
        String a = CellReference.convertNumToColString(columns.get(left));
        String b = CellReference.convertNumToColString(columns.get(right));
        int first = start + 1;
        List<String> totals = new ArrayList<>();
        Map<Short,CellStyle> subtotalStyles = new HashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            var data = (Map<?,?>)rows.get(i);
            Row row = sheet.getRow(start+i);
            int r = start+i+1;
            if (!ledger) {
                var balance = (BigDecimal)data.get("receivableBalance");
                // A version may explicitly permit a discrepancy. Never change an accepted source balance.
                if (columns.containsKey("c.receivableBalance") && balance.compareTo(
                        ((BigDecimal)data.get("contractAmount")).subtract((BigDecimal)data.get("receivedAmount"))) == 0)
                    formula(row.getCell(columns.get("c.receivableBalance")), a+r+"-"+b+r, balance);
                if (columns.containsKey("c.invoicedAmount") && columns.containsKey("c.uninvoicedAmount")) {
                    String f = CellReference.convertNumToColString(columns.get("c.invoicedAmount"));
                    formula(row.getCell(columns.get("c.uninvoicedAmount")), a+r+"-"+f+r,
                            (BigDecimal)data.get("uninvoicedAmount"));
                }
                continue;
            }
            if (!columns.containsKey("l.runningBalance")) continue;
            String e = CellReference.convertNumToColString(columns.get("l.runningBalance"));
            boolean subtotal = Boolean.TRUE.equals(data.get("subtotal"));
            if (subtotal) {
                formula(row.getCell(columns.get(left)), "SUM("+a+first+":"+a+(r-1)+")", (BigDecimal)data.get("debit"));
                formula(row.getCell(columns.get(right)), "SUM("+b+first+":"+b+(r-1)+")", (BigDecimal)data.get("credit"));
                totals.add(e+r);
                for (int col : columns.values()) {
                    var cell = row.getCell(col);
                    if (cell == null) continue;
                    var original = cell.getCellStyle();
                    cell.setCellStyle(subtotalStyles.computeIfAbsent(original.getIndex(), ignored -> {
                        var style = sheet.getWorkbook().createCellStyle();
                        style.cloneStyleFrom(original);
                        style.setBorderTop(BorderStyle.MEDIUM);
                        return style;
                    }));
                }
            }
            String previous = subtotal || first == r ? "" : e+(r-1)+"+";
            formula(row.getCell(columns.get("l.runningBalance")), previous+a+r+"-"+b+r, (BigDecimal)data.get("runningBalance"));
            if (subtotal) first = r+1;
        }
        if (ledger && totalRow != null && !totals.isEmpty() && totals.size() <= 128) {
            var total = (XSSFCell)sheet.getRow(totalRow).getCell(columns.get("l.runningBalance"));
            if (total != null && total.getCellType() == CellType.NUMERIC)
                formula(total, String.join("+",totals), new BigDecimal(total.getRawValue()));
        }
    }
}
