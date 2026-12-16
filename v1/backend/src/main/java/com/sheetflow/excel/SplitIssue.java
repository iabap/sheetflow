package com.sheetflow.excel;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.sheetflow.excel.FlowEngine.Plan;
import com.sheetflow.excel.FlowEngine.Table;
import java.util.*;

import static com.sheetflow.excel.FlowEngine.display;

/** Evidence for the first input that actually blocked partitioning. Stage, source
 * and step are one-based; names derived from uploaded filenames stay local. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SplitIssue(int stage,Integer source,Integer step,String table,boolean primary,String field,
                         int blankRows,int rowCount,String cause,int subtotalRows,int unmatchedRows,
                         Integer filterStep,boolean filterUsable,boolean canFilter,String message) {
    public static final class EmptyKey extends IllegalArgumentException {
        private final SplitIssue issue;
        EmptyKey(SplitIssue issue,String localMessage){super(localMessage);this.issue=issue;}
        public SplitIssue issue(){return issue;}
    }

    static SplitIssue empty(FlowEngine engine,Plan plan,String input,String field,Table data){
        boolean primary=input.equals(plan.split().input());
        Integer source=null,step=null,filterStep=null;
        int filters=0;
        for(int i=0;i<plan.sources().size();i++)if(input.equals(plan.sources().get(i).name()))source=i+1;
        for(int i=0;i<plan.steps().size();i++){
            var s=plan.steps().get(i);
            if(input.equals(s.name()))step=i+1;
            if("filter".equals(s.op())&&"notEmpty".equals(s.fn())&&input.equals(s.input())&&field.equals(s.field())){
                filterStep=i+1;
                filters++;
            }
        }
        if(filters!=1)filterStep=null;
        int stage=source!=null?source:plan.sources().size()+step;
        String table=source!=null?"第 "+source+" 张来源表":"第 "+step+" 个加工步骤";
        boolean joined=step!=null&&fromRight(engine,plan,step,field);
        int blanks=0,subtotals=0,unmatched=0,trailing=0;
        boolean whitespace=false;
        var groups=new HashSet<String>();
        for(var row:data.rows()){
            engine.checkCancelled();
            String value=display(row.values().get(field));
            if(!value.isBlank()){
                trailing=0;
                if(primary&&groups.size()<=FlowEngine.MAX_SPLIT_FILES)groups.add(value);
                continue;
            }
            blanks++;
            trailing++;
            whitespace|=!value.isEmpty();
            if(row.subtotal())subtotals++;
            // A left miss leaves the right columns absent. A matched right row
            // carrying a blank value has the column present, even for null.
            else if(joined&&!row.values().containsKey(field))unmatched++;
        }
        // This only describes a possible edit. A full trial must still check
        // downstream bindings, cross-table coverage and filename uniqueness.
        boolean eligible=source!=null&&!whitespace&&blanks<data.rows().size()&&groups.size()<=FlowEngine.MAX_SPLIT_FILES;
        boolean canFilter=eligible&&filters==0;
        boolean usable=false;
        if(filterStep!=null&&eligible){
            var filtered=engine.auditTable(plan.steps().get(filterStep-1).name());
            usable=filtered.fields().contains(field)&&filtered.rows().size()==data.rows().size()-blanks
                    &&filtered.rows().stream().noneMatch(row->display(row.values().get(field)).isBlank());
        }
        String cause,reason;
        if(subtotals>0){
            cause="SUBTOTAL";
            reason="其中 "+subtotals+" 行是计算生成的小计。请核对小计的分组列是否保留了该字段。";
        }else if(unmatched>0){
            cause="JOIN";
            reason="其中 "+unmatched+" 行未关联到右表记录，请核对两表的匹配条件。";
        }else if(filters>0){
            cause="FILTER_BYPASSED";
            reason=filterStep==null?"有多个步骤筛选了这列的非空行，请确认本次应使用哪一个结果。"
                    :"第 "+filterStep+" 步已筛选该列非空，当前仍使用筛选前的表。"
                    +(usable?"请确认是否应使用筛选后的结果。":"请核对筛选结果是否适合分组。");
        }else if(source!=null){
            cause="SOURCE_BLANK";
            reason=blanks==data.rows().size()?"整列为空，请确认分组列或补齐数据。"
                    :trailing==blanks?"空值集中在表尾，请核对是否为合计行或需要补齐的明细。"
                    :"请先检查表尾合计行，若是业务明细，请补齐这一列或说明归属。";
        }else{
            cause="DERIVED_BLANK";
            reason="请核对该步骤及上游的取值和分组条件。";
        }
        String message=(primary?"分文件主表":"分文件明细表")+"（"+table+"）中「"+field+"」有空白，"
                +data.rows().size()+" 行中有 "+blanks+" 行无法分组。"+reason;
        return new SplitIssue(stage,source,step,table,primary,field,blanks,data.rows().size(),
                cause,subtotals,unmatched,filterStep,usable,canFilter,message);
    }

    // Only infer a join miss while the field can be traced unambiguously.
    private static boolean fromRight(FlowEngine engine,Plan plan,int step,String field){
        String input=plan.steps().get(step-1).name();
        for(int i=step-1;i>=0;i--){
            var s=plan.steps().get(i);
            if(!input.equals(s.name()))continue;
            if(!engine.hasColumn(s.input(),field))return "join".equals(s.op());
            if(Set.of("select","group","append").contains(s.op()))return false;
            input=s.input();
        }
        return false;
    }
}
