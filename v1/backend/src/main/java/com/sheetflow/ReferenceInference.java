package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.sheetflow.excel.*;
import java.io.IOException;
import java.util.*;

/** Collect only writable template positions. Reference labels and cell values stay local. */
final class ReferenceInference {
    private ReferenceInference(){}
    static ObjectNode infer(AgentWorkspaceService.Workspace ws,SourceProfiler.Profile profile,
                            TemplateDesign.Survey survey,JsonNode hints)throws IOException{
        var empty=JsonNodeFactory.instance.objectNode();
        if(ws.reference()==null||ws.layout()==null)return empty;
        if(ws.referenceFiles()>64||java.nio.file.Files.size(ws.reference())>24L*1024*1024)
            return empty.put("partial",true);
        var layout=new FlowLayout(ws.layoutBytes());
        var targets=new LinkedHashMap<String,Boolean>();
        if(survey!=null)for(var regions:List.of(survey.regions(),survey.unmatched()))
            for(var r:regions)for(String address:r.targets().keySet())targets.put("P"+r.page()+"!"+address,r.detail());
        // On a later turn the draft can include valid manually mapped cells outside
        // the initially detected regions. They must still pass the writable/keep checks.
        var existing=new HashMap<String,Map<String,Boolean>>();
        if(ws.basePlan().bindings()!=null)for(var binding:ws.basePlan().bindings())
            existing.computeIfAbsent(binding.sheet(),k->new HashMap<>()).put(binding.cell(),"rows".equals(binding.mode()));
        int page=0;
        var writable=new LinkedHashMap<String,Boolean>();
        for(var sheet:layout.structure().sheets()){
            var hint=hints==null?MissingNode.getInstance():hints.path(page);
            if(!sheet.name().equals(hint.path("sheet").asText()))hint=MissingNode.getInstance();
            String prefix="P"+(++page)+"!";
            var edits=existing.getOrDefault(sheet.name(),Map.of());
            for(var row:sheet.lines())for(var cell:row.cells()){
                String address=cell.address(),at=prefix+address;
                if(!TemplateDesign.writable(cell.text())||"keep".equals(hint.path("directives").path(address).asText()))continue;
                boolean detail=hint.path("detailTargets").has(address)||!hint.path("valueTargets").has(address)
                        &&edits.getOrDefault(address,Boolean.TRUE.equals(targets.get(at)));
                if(detail||targets.containsKey(at)||edits.containsKey(address)||hint.path("valueTargets").has(address)||hint.path("labels").has(address))
                    writable.put(at,detail);
            }
        }
        return ReferenceEvidence.analyze(layout.clean(),ReferenceComparator.read(ws.referenceFilename(),ws.referenceBytes()),
                writable,ws.basePlan(),ws.inputs(),profile);
    }
}
