package com.sheetflow.excel;

import com.sheetflow.excel.ExcelEngine.LedgerLine;
import com.sheetflow.excel.FlowEngine.Data;
import com.sheetflow.excel.FlowEngine.Step;
import com.sheetflow.excel.FlowEngine.Table;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** Account/date selection belongs upstream. Clean once per customer, then assign to workpaper groups. */
final class FlowReconciliation {
    private FlowReconciliation() {}

    private static final class Customer {
        final Map<String,Data> contracts = new HashMap<>();
        final Map<String,Data> groups = new LinkedHashMap<>();
        List<LedgerLine> lines = new ArrayList<>();
    }

    private static String value(Data row, String field) {
        return FlowEngine.display(row.values().get(field)).strip();
    }

    private static String optional(Data row, String field) {
        String text = value(row, field);
        return text.isEmpty() ? null : text;
    }

    // A full code token only. An ambiguous memo must not silently select the first contract.
    private static final Pattern CODE = Pattern.compile("[a-zA-Z0-9]++(?:[-_./][a-zA-Z0-9]++)*+");
    private static String contractIn(String text, Map<String,Data> contracts) {
        var matcher = CODE.matcher(text);
        String found = "";
        while (matcher.find()) {
            String token = matcher.group();
            if (!contracts.containsKey(token)) continue;
            if (!found.isEmpty() && !found.equals(token)) return "";
            found = token;
        }
        return found;
    }

    static Table run(FlowEngine engine, Step s, Table left, Table right, List<String> fields, long remainingCells) {
        var customers = new LinkedHashMap<String,Customer>();
        var keys = s.keys();
        var match = s.match();
        String groupField = match.get(2);
        int skipped = 0, processed = 0;
        for (Data row : right.rows()) {
            if (processed++ % 256 == 0) engine.checkCancelled();
            String customer = value(row, match.get(0));
            String contract = value(row, match.get(1));
            String group = value(row, groupField);
            if (customer.isEmpty() && contract.isEmpty() && group.isEmpty()) {
                skipped++;
                continue;
            }
            if (customer.isEmpty() || group.isEmpty())
                throw new IllegalArgumentException("底稿的客户或分组为空，请先补齐或筛除非明细行");
            var owner = customers.computeIfAbsent(customer, k -> new Customer());
            owner.groups.putIfAbsent(group, row);
            if (contract.isEmpty()) continue;
            Data existing = owner.contracts.putIfAbsent(contract, row);
            if (existing != null && !value(existing, groupField).equals(group))
                throw new IllegalArgumentException("底稿中同一客户的同一合同对应多个分组，请先明确归属，避免重复计算");
        }
        if (customers.isEmpty()) throw new IllegalArgumentException("底稿中没有可匹配的客户和分组，请检查上游筛选");
        int outside = 0, inferred = 0;
        for (int i = 0; i < left.rows().size(); i++) {
            if (i % 256 == 0) engine.checkCancelled();
            Data row = left.rows().get(i);
            Customer owner = customers.get(value(row, keys.get(0)));
            if (owner == null) {
                outside++;
                continue;
            }
            String contract = value(row, keys.get(1));
            String text = value(row, s.arg());
            if (contract.isEmpty()) {
                contract = contractIn(text, owner.contracts);
                if (!contract.isEmpty()) inferred++;
            }
            // Input ordinal, not Excel row number: one source may contain several files.
            owner.lines.add(new LedgerLine(i, contract, engine.decimal(row.values().get(s.field()), s.field()),
                    value(row, keys.get(2)), optional(row, keys.get(5)), text, value(row, keys.get(3)),
                    optional(row, keys.get(4)), "X".equalsIgnoreCase(value(row, keys.get(6)))));
        }

        var matchedGroups = new HashSet<String>();
        int removed = 0;
        var totals = new TrialAudit.Totals();
        for (var owner : customers.values()) {
            engine.checkCancelled();
            int before = owner.lines.size();
            if (before == 0) continue;
            BigDecimal original = net(owner.lines);
            owner.lines = LetterLayout.displayed(owner.lines);
            totals.add(original, net(owner.lines));
            removed += before - owner.lines.size();
            for (var line : owner.lines) {
                Data target = owner.contracts.get(line.contract());
                if (target != null) matchedGroups.add(value(target, groupField));
            }
        }
        if (totals.count() > 0) engine.cleanupChecks.put(s.name(),
                totals.check(s.name()+" · 匹配到底稿客户的流水清洗前后净额（分配前）"));

        // Decide fallback only after checking the entire group, including any other customers.
        var emptyGroups = new HashSet<String>();
        var fallbackGroups = new HashSet<String>();
        long size = 0, fallbackRows = 0;
        for (var owner : customers.values()) {
            for (var group : owner.groups.keySet()) {
                if (matchedGroups.contains(group)) continue;
                emptyGroups.add(group);
                if ("fallback".equals(s.fn()) && !owner.lines.isEmpty()) {
                    fallbackRows += owner.lines.size();
                    fallbackGroups.add(group);
                }
            }
            for (var line : owner.lines) if (owner.contracts.containsKey(line.contract())) size++;
        }
        size += fallbackRows;
        if (size > TabularReader.MAX_ROWS || size * fields.size() > remainingCells)
            throw new IllegalArgumentException("分配流水后行数或单元格过多，请检查无匹配分组的回退范围，或先拆分文件");

        var rows = new ArrayList<Data>((int)size);
        var assigned = new BitSet();
        for (var owner : customers.values()) {
            var fallback = new ArrayList<Data>();
            if ("fallback".equals(s.fn())) owner.groups.forEach((group, row) -> {
                if (fallbackGroups.contains(group)) fallback.add(row);
            });
            for (var line : owner.lines) {
                if (line.row() % 256 == 0) engine.checkCancelled();
                Data target = owner.contracts.get(line.contract());
                if (target == null && fallback.isEmpty()) continue;
                assigned.set(line.row());
                Data source = left.rows().get(line.row());
                if (target != null) rows.add(assigned(s, source, line, target, false));
                for (Data group : fallback) {
                    if (rows.size() % 256 == 0) engine.checkCancelled();
                    rows.add(assigned(s, source, line, group, true));
                }
            }
        }

        int unused = left.rows().size() - outside - removed - assigned.cardinality();
        var notes = new ArrayList<String>();
        notes.add("按客户清洗，净额不变，减少 "+removed+" 行。合同匹配 "+matchedGroups.size()+" 组，未匹配 "+emptyGroups.size()+" 组。");
        if (inferred > 0) notes.add("根据摘要中的唯一合同号补齐 "+inferred+" 行。");
        if (skipped > 0) notes.add("跳过客户、合同和分组均为空的底稿 "+skipped+" 行。");
        if (outside > 0 || unused > 0) notes.add("客户不在底稿中 "+outside+" 行，清洗后未分配 "+unused+" 行。");
        if (fallbackRows > 0) notes.add(fallbackGroups.size()+" 组无匹配，回退至客户全部有效流水 "+fallbackRows+" 行。跨组重复 "
                +(rows.size()-assigned.cardinality())+" 行，请勿直接跨文件汇总。");
        int empty = emptyGroups.size() - fallbackGroups.size();
        if (empty > 0) notes.add(empty+" 组无可分配流水，未生成明细行。");
        return new Table(fields, rows, notes);
    }

    private static BigDecimal net(List<LedgerLine> lines) {
        return lines.stream().map(LedgerLine::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static Data assigned(Step s, Data source, LedgerLine line, Data group, boolean fallback) {
        var values = new LinkedHashMap<>(source.values());
        if (value(source, s.keys().get(1)).isEmpty())
            values.put(s.keys().get(1), line.contract().isEmpty() ? "未指定合同" : line.contract());
        values.put(s.field(), line.amount());
        values.put(s.arg(), line.text());
        values.put(s.as(), group.values().get(s.match().get(2)));
        var assignment = new FlowEngine.Assignment(s.name(),line.row(),value(group,s.match().get(2)),fallback);
        return FlowEngine.derived(values, List.of(source, group),source.subtotal(),assignment);
    }
}
