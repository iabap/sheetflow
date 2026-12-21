package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.sheetflow.excel.FlowEngine;
import com.sheetflow.excel.FlowEngine.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DesignSourcePrivacyTest {
    @TempDir Path root;
    final ObjectMapper json=new ObjectMapper();

    @ParameterizedTest @ValueSource(booleans={false,true})
    void duplicateJoinColumnRoundTripsInRepairFormulaAndOutput(boolean disclosed)throws Exception{
        String secret="仅本地右表",field=(disclosed?secret:"S2")+".金额";
        var sources=List.of(new Source("左表","",1),new Source(secret,"",1));
        var base=new Plan(sources,List.of(),List.of(new Output("原表","左表",List.of())),"",List.of());
        var files=new ArrayList<List<AgentWorkspaceService.Stored>>();
        for(int i=1;i<=2;i++){
            var file=Files.writeString(root.resolve(i+".csv"),"编号,金额\nA,"+i+"\n");
            files.add(List.of(new AgentWorkspaceService.Stored(i+".csv",file)));
        }
        var ws=new AgentWorkspaceService.Workspace("test","user","A",base,files,null,null,null,0,Instant.now(),Instant.now());
        var request=json.createObjectNode();
        request.putArray("messages").addObject().put("role","user").put("content","按编号关联并求差额");
        var state=request.putObject("state").put("imported",true).put("designVersion",1);
        if(disclosed)state.set("plan",json.valueToTree(base));
        var replies=new ArrayDeque<>(List.of(
            """
            {"version":1,"goal":"求差额","scope":"single","process":"reshape","rules":[],"questions":[]}
            """,
            """
            {"version":1,"steps":[{"op":"join","from":"S1","right":"S2","name":"关联","on":[{"left":"编号","right":"编号"}],"relation":"oneToOne"},
              {"op":"sort","from":"关联","name":"排序","column":"缺列","order":"asc"},
              {"op":"formula","from":"排序","name":"计算","expression":"[%s]-[金额]","as":"差额"}]}
            """.formatted(field),
            """
            {"version":1,"step":{"op":"sort","from":"关联","name":"排序","column":"%s","order":"asc"}}
            """.formatted(field),
            """
            {"version":1,"outputs":[{"sheet":"结果","from":"计算","columns":[{"column":"%s","as":"右侧"},{"column":"差额"}]}]}
            """.formatted(field)));
        var client=new ModelClient(json){
            @Override String structured(Model m,List<Map<String,String>> messages,JsonNode schema)throws IOException{
                if(!disclosed)assertFalse((messages.toString()+schema).contains(secret));
                var facts=json.readTree(messages.get(1).get("content"));
                if(replies.size()==2)assertTrue(facts.at("/actualInput/columns").toString().contains(field));
                if(replies.size()==1)assertTrue(facts.at("/tables/计算/columns").toString().contains(field));
                return replies.removeFirst();
            }
        };
        var events=new StringBuilder();
        new FlowAssistant(json,client,"测试",new AgentTools(json,null)).stream(request,ws,events::append);
        assertTrue(replies.isEmpty(),events.toString());
        if(!disclosed)assertFalse(events.toString().contains(secret));
        for(String line:events.toString().split("\n"))if(line.startsWith("data: ")){
            var p=json.readTree(line.substring(6)).at("/snapshot/proposal");
            if(!p.has("steps"))continue;
            var plan=new Plan(sources,Arrays.asList(json.treeToValue(p.get("steps"),Step[].class)),
                    Arrays.asList(json.treeToValue(p.get("outputs"),Output[].class)),"",List.of());
            var preview=new FlowEngine().run(plan,ws.inputs());
            assertNull(preview.error());
            assertEquals(List.of("2","1"),preview.outputs().get(0).rows().get(0).values());
            return;
        }
        fail(events.toString());
    }
}
