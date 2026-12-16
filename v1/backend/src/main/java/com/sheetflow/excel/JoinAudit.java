package com.sheetflow.excel;

import java.util.*;
import static com.sheetflow.excel.FlowEngine.*;

/** Counts from the completed trial. A preview only contains the first 30 rows,
 * so never infer multiplicity from its sample values. */
public record JoinAudit(int unmatchedLeft, int reusedRight, int manyToManyGroups) {
    public static JoinAudit inspect(FlowEngine engine, Step step) {
        // One entry per distinct key, using exactly the engine's ordered string
        // comparison. Do not concatenate components or parse numeric codes.
        var index=new HashMap<List<String>,int[]>();
        for(var row:engine.profileRows(step.right())){
            engine.checkCancelled();
            var key=step.match().stream().map(c->display(row.get(c))).toList();
            index.computeIfAbsent(key,k->new int[2])[0]++;
        }
        int missing=0,reused=0,many=0;
        for(var row:engine.profileRows(step.input())){
            engine.checkCancelled();
            var key=step.keys().stream().map(c->display(row.get(c))).toList();
            var pair=index.get(key);
            if(pair==null)missing++;
            else if(++pair[1]==2){
                reused+=pair[0];
                if(pair[0]>1)many++;
            }
        }
        return new JoinAudit(missing,reused,many);
    }
}
