package com.sheetflow.excel;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.sheetflow.excel.FlowEngine.*;
import java.math.BigDecimal;
import java.util.*;

/** Local evidence for a completed trial. Uses all partitions, never the sampled preview rows. */
public final class TrialAudit {
    private TrialAudit() {}

    public record Response(@JsonUnwrapped TrialResult trial,Report report) {}
    public record Report(String status,Integer fileCount,Integer groupCount,Integer detailRows,Integer subtotalRows,
                         Integer emptyDetailFiles,Integer duplicateRows,Integer fallbackGroups,Integer fallbackRows,
                         List<Detail> details,List<Check> checks,List<String> warnings) {}
    public record Detail(String sheet,String input,Integer row,int rows,int subtotalRows,int emptyFiles) {}
    // Decimal strings preserve cents (and smaller differences) beyond JavaScript's integer precision.
    public record Check(String label,String before,String after,String difference,int matchedGroups,int totalGroups) {}

    static final class Totals {
        private BigDecimal before=BigDecimal.ZERO,after=BigDecimal.ZERO;
        private int count,matched;
        int count(){return count;}
        void add(BigDecimal left,BigDecimal right){
            before=before.add(left);
            after=after.add(right);
            count++;
            if(left.compareTo(right)==0)matched++;
        }
        Check check(String label){
            return new Check(label,FlowEngine.display(before),FlowEngine.display(after),FlowEngine.display(after.subtract(before)),matched,count);
        }
    }

    private record Band(String sheet,String input,Integer row) {}
    private static final class Area {
        final Set<String> fields=new LinkedHashSet<>();
        int rows,subtotals,empty;
    }
    private static final class Copies {
        // Count each allocation once, even if several sheet bands display it.
        final Set<Assignment> seen=new HashSet<>();
        final Map<String,BitSet> originals=new HashMap<>();
        final Map<String,Set<String>> fallback=new HashMap<>();
        final IdentityHashMap<Origin,Integer> lastFile=new IdentityHashMap<>();
        int duplicates,fallbackRows;
        void observe(Data row,int file,boolean trackJoins){
            var a=row.assignment();
            if(a!=null){
                if(!seen.add(a))return;
                var rows=originals.computeIfAbsent(a.step(),k->new BitSet());
                if(rows.get(a.row()))duplicates++;
                rows.set(a.row());
                if(a.fallback()){
                    fallbackRows++;
                    fallback.computeIfAbsent(a.step(),k->new HashSet<>()).add(a.group());
                }
            }else if(trackJoins&&!row.origins().isEmpty()){
                // The left source row, not a repeated dimension/lookup on the right.
                // Object identity distinguishes separate uploads even when filenames coincide.
                Integer previous=lastFile.put(row.origins().get(0),file);
                if(previous!=null&&previous!=file)duplicates++;
            }
        }
    }

    private static Report unavailable(String status,String reason){
        return new Report(status,null,null,null,null,null,null,null,null,List.of(),List.of(),List.of(reason));
    }

    public static Report inspect(Plan plan,FlowEngine engine,TrialResult trial,FlowBatch batch,boolean layout){
        if(trial.error()!=null)return unavailable("ERROR","试算未完成，无法核对输出。");
        if(layout&&(plan.bindings()==null||plan.bindings().isEmpty()))
            return unavailable("UNVERIFIED","模板尚未标注，暂无实际填充结果。");
        if((plan.split()!=null)!=(batch!=null))return unavailable("UNVERIFIED","缺少实际分组，无法核对输出。");
        var groups=batch==null?List.of(engine):batch.auditGroups();
        var areas=new LinkedHashMap<Band,Area>();
        var used=new LinkedHashSet<String>();
        if(layout){
            for(var b:plan.bindings()){
                if(!"serial".equals(b.mode()))used.add(b.input());
                if(!"rows".equals(b.mode()))continue;
                var band=new Band(b.sheet(),b.input(),Integer.parseInt(b.cell().replaceAll("[^0-9]","")));
                areas.computeIfAbsent(band,k->new Area()).fields.add(b.field());
            }
        }else for(var out:plan.outputs()){
            used.add(out.input());
            areas.put(new Band(out.sheet(),out.input(),null),new Area());
        }
        // Only steps feeding the actual workbook are relevant. An unused trial
        // branch can never establish that a visible result has been checked.
        for(int i=plan.steps().size()-1;i>=0;i--){
            var step=plan.steps().get(i);
            if(!used.contains(step.name()))continue;
            used.add(step.input());
            if(Set.of("append","join","reconcile").contains(step.op()))used.add(step.right());
        }
        boolean join=groups.size()>1&&plan.steps().stream().anyMatch(s->used.contains(s.name())&&"join".equals(s.op()));
        var copies=new Copies();
        int empty=0;
        for(int file=0;file<groups.size();file++){
            var group=groups.get(file);
            group.checkCancelled();
            boolean missing=false;
            for(var entry:areas.entrySet()){
                var band=entry.getKey();
                var area=entry.getValue();
                var table=layout?group.auditTable(band.input()):group.auditOutput(band.sheet());
                Collection<String> fields=layout?area.fields:table.fields();
                int before=area.rows;
                for(var row:table.rows()){
                    if(!visible(row,fields))continue;
                    if(row.subtotal()){area.subtotals++;continue;}
                    area.rows++;
                    copies.observe(row,file,join);
                }
                if(before==area.rows){area.empty++;missing=true;}
            }
            if(missing)empty++;
        }
        var details=new ArrayList<Detail>();
        areas.forEach((band,a)->details.add(new Detail(band.sheet(),band.input(),band.row(),a.rows,a.subtotals,a.empty)));
        var checks=new ArrayList<Check>();
        var warnings=new LinkedHashSet<String>();
        if(empty>0)warnings.add(empty+" 份文件至少有一个明细区没有有效数据。");
        if(copies.fallbackRows>0)warnings.add("有分组未匹配到合同，已按规则使用该客户全部有效流水。");
        if(copies.duplicates>0)warnings.add("同一来源行分配到多个组，跨组汇总会重复计算。");
        if(engine.excludedGroupCount()>0)warnings.add("本次排除 "+engine.excludedGroupCount()+" 个分组。加工步骤金额按分文件前的范围核对。");
        for(var step:plan.steps())if(used.contains(step.name())){
            engine.checkCancelled();
            switch(step.op()){
                case "reconcile" -> {var check=engine.cleanupChecks.get(step.name());if(check!=null)checks.add(check);}
                case "ledger" -> {
                    if("columns".equals(step.fn())){
                        aggregate(engine,step,step.field(),"借方",checks,warnings);
                        aggregate(engine,step,step.match().get(0),"贷方",checks,warnings);
                    }
                    aggregate(engine,step,step.field(),"滚动余额",checks,warnings);
                }
                case "subtotal" -> step.match().forEach(f->aggregate(engine,step,f,f,checks,warnings));
                case "group" -> step.metrics().stream().filter(c->"sum".equals(c.fn()))
                        .forEach(c->aggregate(engine,step,c.field(),c.as(),checks,warnings));
            }
        }
        if(layout)compareSums(plan,engine,groups,checks,warnings);
        for(var check:checks)if(check.matchedGroups()<check.totalGroups())
            warnings.add(check.label()+"有 "+(check.totalGroups()-check.matchedGroups())+" 组差异。"
                    +("0".equals(check.difference())?"各组正负差额恰好抵消，请逐组核对。":""));
        String status=!warnings.isEmpty()?"REVIEW":checks.isEmpty()?"UNVERIFIED":"CHECKED";
        boolean assigned=!copies.seen.isEmpty();
        return new Report(status,groups.size(),batch==null?0:groups.size(),
                details.isEmpty()?null:details.stream().mapToInt(Detail::rows).sum(),
                details.isEmpty()?null:details.stream().mapToInt(Detail::subtotalRows).sum(),
                details.isEmpty()?null:empty,assigned||join?copies.duplicates:null,
                assigned?copies.fallback.values().stream().mapToInt(Set::size).sum():null,assigned?copies.fallbackRows:null,
                List.copyOf(details),List.copyOf(checks),List.copyOf(warnings));
    }

    private static boolean visible(Data row,Collection<String> fields){
        for(String field:fields)if(!FlowEngine.display(row.values().get(field)).isBlank())return true;
        return false;
    }

    private static List<String> key(Data row,List<String> fields){
        return fields.stream().map(f->FlowEngine.display(row.values().get(f))).toList();
    }

    // Recompute per-group amounts independently from the upstream rows. Comparing
    // only the grand total would hide equal and opposite errors in different groups.
    private static void aggregate(FlowEngine engine,Step step,String field,String result,List<Check> checks,Set<String> warnings){
        var source=engine.auditTable(step.input());
        if(source.rows().isEmpty())return;
        var sums=new HashMap<List<String>,BigDecimal>();
        for(var row:source.rows()){
            if(row.subtotal()){
                warnings.add("「"+step.name()+"」的输入已含小计，无法独立核对明细金额。");
                return;
            }
            boolean separate="ledger".equals(step.op())&&"columns".equals(step.fn());
            var value=separate&&FlowEngine.display(row.values().get(field)).isBlank()?BigDecimal.ZERO:engine.decimal(row.values().get(field),field);
            if("ledger".equals(step.op())&&"columns".equals(step.fn())&&"滚动余额".equals(result)){
                String credit=step.match().get(0);
                if(!FlowEngine.display(row.values().get(credit)).isBlank())value=value.subtract(engine.decimal(row.values().get(credit),credit));
            }
            sums.merge(key(row,step.keys()),value,BigDecimal::add);
        }
        var totals=new Totals();
        for(var row:engine.auditTable(step.name()).rows()){
            if(!"group".equals(step.op())&&!row.subtotal())continue;
            var key=key(row,step.keys());
            if("subtotal".equals(step.op())&&key.contains(""))continue; // outer level
            BigDecimal before=sums.remove(key);
            if(before==null){warnings.add("「"+step.name()+"」无法逐组对应上游记录。");return;}
            totals.add(before,(BigDecimal)row.values().get(result));
        }
        if(!sums.isEmpty()){warnings.add("「"+step.name()+"」缺少分组结果。");return;}
        if(totals.count()>0)checks.add(totals.check(step.name()+" · "+field+"明细合计与"+result+"分组结果"));
    }

    private static void partitionSum(FlowEngine engine,Step a,Step b,String amount,List<Check> checks){
        var source=engine.auditTable(a.input());
        if(source.rows().isEmpty()||source.rows().stream().anyMatch(Data::subtotal))return;
        var total=BigDecimal.ZERO;
        var parts=BigDecimal.ZERO;
        for(var row:source.rows())total=total.add(engine.decimal(row.values().get(amount),amount));
        for(String name:List.of(a.name(),b.name()))for(var row:engine.auditTable(name).rows())
            parts=parts.add(engine.decimal(row.values().get(amount),amount));
        var value=new Totals();
        value.add(total,parts);
        checks.add(value.check(amount+" · "+a.input()+"与两类合计（"+a.name()+"、"+b.name()+"）"));
    }

    // Compare only explicitly summed columns with the same name. Never combine
    // unrelated measures or treat an absent group as a measured zero.
    private static void compareSums(Plan plan,FlowEngine engine,List<FlowEngine> groups,List<Check> checks,Set<String> warnings){
        var roots=new HashMap<String,Set<String>>();
        var steps=new HashMap<String,Step>();
        for(var source:plan.sources())roots.put(source.name(),Set.of(source.name()));
        for(var s:plan.steps()){
            steps.put(s.name(),s);
            var inputs=new HashSet<>(roots.get(s.input()));
            if(Set.of("append","join","reconcile").contains(s.op()))inputs.addAll(roots.get(s.right()));
            roots.put(s.name(),inputs);
        }
        var sums=new LinkedHashMap<String,Map<String,FlowLayout.Binding>>();
        for(var b:plan.bindings())if("sum".equals(b.mode()))
            sums.computeIfAbsent(b.field(),k->new LinkedHashMap<>()).putIfAbsent(b.input(),b);
        for(var entries:sums.values()){
            if(entries.size()<2)continue;
            var first=entries.values().iterator().next();
            for(var other:entries.values()){
                if(first==other)continue;
                // Two branches from a shared source may intentionally select different
                // populations. For exhaustive complementary filters check their sum
                // against the parent, never the two category subtotals against each other.
                if(!Collections.disjoint(roots.get(first.input()),roots.get(other.input()))){
                    var a=steps.get(first.input());
                    var b=steps.get(other.input());
                    if(a!=null&&b!=null&&"filter".equals(a.op())&&"filter".equals(b.op())
                            &&a.input().equals(b.input())&&a.field().equals(b.field())
                            &&("empty".equals(a.fn())&&"notEmpty".equals(b.fn())||"notEmpty".equals(a.fn())&&"empty".equals(b.fn())))
                        partitionSum(engine,a,b,first.field(),checks);
                    continue;
                }
                var totals=new Totals();
                for(var g:groups){
                    var left=g.auditTable(first.input()).rows();
                    var right=g.auditTable(other.input()).rows();
                    if(left.isEmpty()||right.isEmpty()||left.stream().anyMatch(Data::subtotal)||right.stream().anyMatch(Data::subtotal))continue;
                    totals.add((BigDecimal)g.values(first).get(0),(BigDecimal)g.values(other).get(0));
                }
                String label=first.field()+" · "+first.input()+"与"+other.input()+"同名合计对照";
                if(totals.count()!=groups.size())warnings.add(label+"有 "+(groups.size()-totals.count())+" 份文件缺少明细或含小计，未计入比较。");
                if(totals.count()>0)checks.add(totals.check(label));
            }
        }
    }
}
