package com.sheetflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.util.*;
import java.nio.file.*;
import org.springframework.test.context.*;
import org.springframework.transaction.annotation.Transactional;
import org.junit.jupiter.api.Test;

class FlowRunHistoryTest extends PlatformTest {
    @Test void studioRunnerArchiveAndOwnership()throws Exception{
        var admin=admin();var owner=create(admin,"owner","DESIGNER");
        var a=create(admin,"runnerA","OPERATOR");var b=create(admin,"runnerB","OPERATOR");
        var file=file(admin,"source0");
        String split=PLAN.substring(0,PLAN.length()-1)+"""
                ,"split":{"input":"订单","field":"客户编号","pattern":"{流水号}","serialRule":"FLOWS"}}
                """;
        ok(admin,post("/api/serials"),Map.of("code","FLOWS","name","编号","dateFormat","NONE","rangeStart",1,"rangeEnd",9,"padWidth",2));
        for(String visibility:List.of("PRIVATE","SHARED")){
            ok(owner,multipart("/api/flows/save").file(file).param("code","DEMO").param("base","0").param("name",visibility)
                    .param("visibility",visibility).param("plan",split),null);
        }
        String list="/api/flows/runnable?code=DEMO";
        var templates=ok(a,get(list),null);
        assertEquals(1,templates.size());
        assertEquals("owner",templates.at("/0/createdByName").asText());
        assertEquals(2,ok(admin,get(list),null).size());
        long hidden=db.queryForObject("SELECT id FROM flow_template WHERE name='PRIVATE'",Long.class);
        send(a,multipart("/api/flows/run/"+hidden+"/export").file(file).param("code","DEMO"),null).andExpect(status().isBadRequest());
        var designer=create(admin,"second","DESIGNER");
        send(designer,multipart("/api/flows/save").file(file).param("code","DEMO").param("name","PRIVATE")
                .param("base","1").param("changeNote","新版").param("plan",PLAN),null).andExpect(status().isForbidden());
        var studio=send(owner,multipart("/api/flows/export").file(file).param("code","DEMO").param("plan",PLAN),null)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        String path="/api/flows/run/"+templates.at("/0/id").asText();
        assertEquals("01.xlsx",ok(a,multipart(path+"/trial").file(file).param("code","DEMO"),null).at("/files/0/name").asText());
        var zip=send(a,multipart(path+"/export").file(file).param("code","DEMO"),null)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var runs="/api/flows/runs";
        assertEquals(0,ok(b,get(runs),null).path("total").asInt());
        var own=ok(a,get(runs),null);
        assertEquals(1,own.path("total").asInt());
        assertEquals("01 ~ 02",own.at("/items/0/serialRange").asText());
        assertEquals("订单.xlsx",own.at("/items/0/sourceFiles/0").asText());
        String download=runs+"/"+own.at("/items/0/id").asText()+"/download";
        send(b,get(download),null).andExpect(status().isNotFound());
        for(var user:List.of(admin,a))send(user,get(download),null).andExpect(content().bytes(zip));
        assertEquals(1,ok(admin,get("/api/audit?action=RUN_DOWNLOAD_OTHER&q="+own.at("/items/0/id").asText()),null).get("total").asInt());
        assertTrue(ok(admin,get(runs),null).path("total").asInt()>=2);
        var xlsx=ok(owner,get(runs+"?mode=STUDIO"),null).at("/items/0/id").asText();
        send(owner,get(runs+"/"+xlsx+"/download"),null).andExpect(content().bytes(studio));
        assertEquals(0,ok(admin,get(runs+"?mine=true&mode=RUNNER"),null).path("total").asInt());
    }
    static final Path ROOT=Path.of("target/test-workspace/"+UUID.randomUUID());
    @DynamicPropertySource static void root(DynamicPropertyRegistry registry){
        registry.add("sheetflow.data-root",ROOT::toString);
    }
    private String seed(String when){
        var id=UUID.randomUUID().toString();
        db.update("""
                INSERT INTO flow_run(id,subject_code,template_name,run_mode,created_by,created_by_name,source_files_json,
                  output_filename,output_type,file_count,row_count,artifact_key,created_at)
                VALUES(?,'DEMO','分页合成','STUDIO','trial','管理员','["示例.csv"]','示例.xlsx','XLSX',1,1,?,?)
                """,id,id+".xlsx",java.sql.Timestamp.valueOf(when));
        return id;
    }
    @Test @Transactional void pagesAndInclusiveDates()throws Exception{
        var a=admin();String path="/api/flows/runs?q=分页合成&size=10";
        for(int i=0;i<25;i++)seed("2025-03-01 00:00:00");
        seed("2025-03-01 23:59:59.999999");seed("2025-03-02 00:00:00");
        var first=ok(a,get(path+"&page=0"),null);
        var last=ok(a,get(path+"&page=2"),null);
        assertEquals(27,first.path("total").asInt());
        assertEquals(3,first.path("totalPages").asInt());
        assertEquals(10,first.path("items").size());
        assertEquals(7,last.path("items").size());
        var ids=new HashSet<String>();
        for(var page:List.of(first,ok(a,get(path+"&page=1"),null),last))
            for(var row:page.path("items"))assertTrue(ids.add(row.path("id").asText()));
        assertEquals(26,ok(a,get(path+"&from=2025-03-01&to=2025-03-01"),null).path("total").asInt());
        for(String dates:List.of("from=invalid","to=2025-02-29","from=2025-02-02&to=2025-01-01"))
            send(a,get(path+"&"+dates),null).andExpect(status().isBadRequest());
        assertEquals(100,ok(a,get("/api/flows/runs?size=200"),null).path("size").asInt());
    }
    @Test @Transactional void cleanupNeverFollowsStoredPaths()throws Exception{
        var admin=admin();
        Files.createDirectories(ROOT.resolve("flow-runs"));
        var protectedFile=Files.writeString(ROOT.resolve("protected.txt"),"fixture");
        db.update("UPDATE flow_run SET artifact_key='../protected.txt' WHERE id=?",seed("2020-01-02 00:00:00"));
        var result=ok(admin,post("/api/flows/runs/cleanup"),null);
        assertEquals(1,result.path("deletedRuns").asInt());
        assertEquals(0,result.path("freedBytes").asLong());
        assertEquals("fixture",Files.readString(protectedFile));
    }
    @Test @Transactional void adminStorageAndRetention()throws Exception{
        var admin=admin();var other=create(admin,"storageUser","OPERATOR");
        String path="/api/flows/runs/";
        send(other,get(path+"storage"),null).andExpect(status().isForbidden());
        send(other,post(path+"cleanup"),null).andExpect(status().isForbidden());
        for(Number days:List.of(0,3651,1.9))send(admin,post(path+"cleanup"),Map.of("olderThanDays",days)).andExpect(status().isBadRequest());
        var root=Files.createDirectories(ROOT.resolve("flow-runs"));
        var old=root.resolve(seed("2020-01-01 00:00:00")+".xlsx");
        var recent=root.resolve(seed(java.time.LocalDate.now()+" 00:00:00")+".xlsx");
        seed("2020-01-02 00:00:00");
        Files.write(old,new byte[120]);Files.write(recent,new byte[20]);
        for(var state:List.of("COMPLETED","FAILED","CANCELLED","RUNNING"))
            db.update("""
                    INSERT INTO flow_job(id,subject_code,template_name,run_mode,created_by,created_by_name,status,phase,created_at)
                    VALUES(?,'DEMO','清理','STUDIO','trial','管理员',?,'测试','2020-01-01 00:00:00')
                    """,UUID.randomUUID().toString(),state);
        var stats=ok(admin,get(path+"storage"),null);
        assertEquals(90,stats.path("retentionDays").asInt());
        assertEquals(1,stats.path("activeJobCount").asInt());
        assertTrue(stats.path("totalBytes").asLong()>=140);
        var result=ok(admin,post(path+"cleanup"),Map.of("olderThanDays",10));
        assertTrue(ok(admin,get("/api/audit?action=RUN_CLEANUP"),null).get("total").asInt()>0);
        assertEquals(2,result.path("deletedRuns").asInt());
        assertEquals(3,result.path("deletedJobs").asInt());
        assertEquals(120,result.path("freedBytes").asLong());
        assertFalse(Files.exists(old));assertTrue(Files.exists(recent));
        assertEquals(stats.path("runCount").asInt()-2,ok(admin,get(path+"storage"),null).path("runCount").asInt());
        assertEquals(List.of(recent.getFileName().toString()),db.queryForList("SELECT artifact_key FROM flow_run WHERE template_name='分页合成'",String.class));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM flow_job WHERE status='RUNNING'",Integer.class));
    }
}
