package com.sheetflow;

import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.FlowLayout.Binding;
import com.sheetflow.excel.FlowBatch.Split;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

record TemplateDiff(long fromId,long toId,int fromRevision,int toRevision,String fromChangeNote,String toChangeNote,
                    boolean layoutChanged,List<Change> sources,List<Change> steps,List<Change> outputs,
                    List<Change> bindings,SplitChange split) {
    record Change(String status,String key,String summary,String beforeSummary,String afterSummary){}
    record SplitChange(String status,String before,String after){}
    static TemplateDiff compare(FlowController.Revision from,Plan a,FlowController.Revision to,Plan b){
        return new TemplateDiff(from.id(),to.id(),from.revision(),to.revision(),from.note(),to.note(),
                !Arrays.equals(from.layout(),to.layout()),
                changes(a.sources(),b.sources(),Source::name,s->text(s.sheet(),"第一张表")+" · 第 "+s.header()+" 行表头"),
                changes(a.steps(),b.steps(),Step::name,TemplateDiff::step),
                changes(a.outputs(),b.outputs(),Output::sheet,o->o.input()+" · "+text(columns(o.columns()),"全部字段")),
                changes(a.bindings(),b.bindings(),v->v.sheet()+"!"+v.cell(),v->join(label(v.mode()),v.input(),v.field(),
                        v.endRow()==null?null:"整行替换至 "+v.endRow(),v.subtotalRow()==null?null:"小计样式 "+v.subtotalRow(),
                        v.replaceFormula()?"覆盖公式":null)),
                new SplitChange(status(a.split(),b.split()),splitSummary(a.split()),splitSummary(b.split())));
    }
    private static String status(Object a,Object b){
        return Objects.equals(a,b)?"UNCHANGED":a==null?"ADDED":b==null?"REMOVED":"MODIFIED";
    }
    private static <T> Map<String,T> index(List<T> values,Function<T,String> key){
        var map=new LinkedHashMap<String,T>();
        if(values!=null)for(var v:values)map.put(key.apply(v),v);
        return map;
    }
    private static <T> List<Change> changes(List<T> before,List<T> after,Function<T,String> key,Function<T,String> describe){
        var left=index(before,key);
        var right=index(after,key);
        var keys=new LinkedHashSet<>(left.keySet());
        keys.addAll(right.keySet());
        var oldOrder=left.keySet().stream().filter(right::containsKey).toList();
        var newOrder=right.keySet().stream().filter(left::containsKey).toList();
        var result=new ArrayList<Change>();
        for(String k:keys){
            T a=left.get(k),b=right.get(k);
            String status=status(a,b);
            boolean moved=oldOrder.indexOf(k)!=newOrder.indexOf(k);
            if(status.equals("UNCHANGED")&&!moved)continue;
            String prior=a==null?"":describe.apply(a),next=b==null?"":describe.apply(b);
            if(moved){
                status="MODIFIED";
                prior="第 "+(before.indexOf(a)+1)+" 项 · "+prior;
                next="第 "+(after.indexOf(b)+1)+" 项 · "+next;
            }
            result.add(new Change(status,k,k+" · "+(b==null?prior:next),prior,next));
        }
        return result;
    }
    private static String text(String value,String fallback){return value==null||value.isBlank()?fallback:value;}
    private static String label(String key){
        return switch(text(key,"")){
            case "append"->"追加";case "join"->"关联";case "group"->"分组汇总";case "ledger"->"明细账";
            case "reconcile"->"清理流水与合同匹配";case "fallback"->"整组无匹配时保留客户全部有效流水";case "matched"->"仅保留匹配流水";
            case "ffill"->"向下填充空白";case "pivot"->"交叉透视";case "unpivot"->"逆透视";
            case "nonEmpty"->"跳过空白";case "all"->"保留空白";
            case "subtotal"->"小计";case "formula"->"公式";case "sort"->"排序";case "dedup"->"去重";
            case "calc"->"计算";case "filter"->"筛选";case "if"->"条件";case "select"->"选列";
            case "rows"->"逐行";case "first"->"首项";case "sum"->"求和";case "count"->"计数";case "serial"->"流水号";
            case "avg"->"平均";case "min"->"最小";case "max"->"最大";case "asc"->"升序";case "desc"->"降序";
            case "numAsc"->"数字升序";case "numDesc"->"数字降序";case "last"->"末项";
            case "in"->"属于";case "notIn"->"不属于";case "concat"->"拼接";case "coalesce"->"空值替换";
            case "eq"->"等于";case "ne"->"不等于";case "gt"->"大于";case "gte"->"大于等于";
            case "lt"->"小于";case "lte"->"小于等于";case "contains"->"包含";case "empty"->"为空";case "notEmpty"->"非空";
            case "add"->"+";case "sub"->"−";case "mul"->"×";case "div"->"÷";default->key;
        };
    }
    private static String join(String...parts){
        return Arrays.stream(parts).filter(s->s!=null&&!s.isBlank()).collect(Collectors.joining(" · "));
    }
    private static String columns(List<Column> values){
        if(values==null)return "";
        return values.stream().map(c->join(c.field(),label(c.fn()))+(text(c.as(),"").isEmpty()?"":" → "+c.as()))
                .collect(Collectors.joining("、"));
    }
    private static String step(Step s){
        return join(label(s.op()),s.input(),s.right(),s.keys()==null?"":String.join("、",s.keys()),
                s.match()==null?"":String.join("、",s.match()),columns(s.metrics()),s.field(),label(s.fn()),
                s.constant()?"常量":null,s.arg(),s.as()==null?null:"写入 "+s.as(),
                s.yes()==null?null:"满足时 "+s.yes(),s.no()==null?null:"否则 "+s.no());
    }
    private static String splitSummary(Split s){
        if(s==null)return "不拆分";
        String fields=s.keys()==null?"":s.keys().entrySet().stream().map(e->e.getKey()+" → "+e.getValue()).collect(Collectors.joining("、"));
        return join(s.input(),"按「"+s.field()+"」拆分",text(s.pattern(),"{序号}_{分组}"),fields,s.serialRule());
    }
}
