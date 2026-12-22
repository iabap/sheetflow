package com.sheetflow.excel;

import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.WorkbookView.Trace;
import java.util.*;
import org.apache.poi.ss.util.CellAddress;

/** Bounded, value-free links from a designer's selected workbook back to the full trial. */
public final class WorkbookTrace {
    private final FlowEngine full,selected;
    private final Map<String,List<Integer>> positions=new HashMap<>();
    private final List<Trace> traces=new ArrayList<>();

    private WorkbookTrace(FlowEngine full,FlowEngine selected){
        this.full=full;
        this.selected=selected;
    }

    public static TrialResult attach(FlowEngine engine,Plan plan,TrialResult trial,FlowBatch batch,boolean layout){
        if(trial.error()!=null)return trial;
        if(trial instanceof FlowBatch.Trial split){
            var trace=new WorkbookTrace(engine,batch.auditGroups().get(split.index()));
            return new FlowBatch.Trial(split.stages(),split.outputs(),null,trace.view(split.workbook(),plan,layout),
                    split.files(),split.index());
        }
        var single=(Preview)trial;
        if(single.workbook()==null)return single;
        var trace=new WorkbookTrace(engine,engine);
        return new Preview(single.stages(),single.outputs(),null,trace.view(single.workbook(),plan,layout));
    }

    private WorkbookView view(WorkbookView book,Plan plan,boolean layout){
        if(layout){
            for(var sheet:book.sheets())bindings(sheet.name(),plan.bindings());
        }else for(var output:plan.outputs()){
            // Projection can rename/reorder columns or hide the key used for partitioning.
            var fields=output.columns()==null||output.columns().isEmpty()
                    ? selected.auditTable(output.input()).fields()
                    : output.columns().stream().map(Column::field).toList();
            for(int col=0;col<fields.size();col++){
                var address=new CellAddress(1,col).formatAsString();
                add(output.sheet(),address,address,output.input(),"rows",fields.get(col));
            }
        }
        return new WorkbookView(book.sheets(),List.copyOf(traces));
    }

    private void bindings(String sheet,List<FlowLayout.Binding> bindings){
        var marks=bindings.stream().filter(b->sheet.equalsIgnoreCase(b.sheet())&&!"serial".equals(b.mode())).toList();
        var counts=new TreeMap<Integer,Integer>();
        var regions=new TreeMap<Integer,FlowLayout.Binding>();
        for(var b:marks)if(b.endRow()!=null)regions.put(new CellAddress(b.cell()).getRow(),b);
        for(var b:marks)if("rows".equals(b.mode()))
            counts.put(new CellAddress(b.cell()).getRow(),selected.auditTable(b.input()).rows().size());
        for(var b:marks){
            var at=new CellAddress(b.cell());
            int row=FlowLayout.placedRow(at.getRow(),counts,regions);
            String start=new CellAddress(row,at.getColumn()).formatAsString();
            add(sheet,b.cell(),start,b.input(),b.mode(),b.field());
        }
    }

    private void add(String sheet,String cell,String start,String input,String mode,String field){
        int count=selected.auditTable(input).rows().size();
        if("first".equals(mode))count=Math.min(count,1);
        var offsets=positions.computeIfAbsent(input,this::index);
        int limit=Math.min(count,"rows".equals(mode)?WorkbookView.MAX_ROWS:30);
        traces.add(new Trace(sheet,cell,start,input,mode,field,count,offsets.subList(0,limit)));
    }

    private List<Integer> index(String input){
        // Partitioning keeps the original Data instances in order, even when equal records
        // or repeated references occur. Match each occurrence exactly once before projection.
        var all=full.auditTable(input).rows();
        var part=selected.auditTable(input).rows();
        int limit=Math.min(part.size(),WorkbookView.MAX_ROWS);
        var offsets=new ArrayList<Integer>(limit);
        for(int i=0;i<all.size()&&offsets.size()<limit;i++){
            if(all.get(i)==part.get(offsets.size()))offsets.add(i);
        }
        return List.copyOf(offsets);
    }
}
