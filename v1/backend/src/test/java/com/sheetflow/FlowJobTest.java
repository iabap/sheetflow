package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.function.Predicate;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.*;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class FlowJobTest extends PlatformTest {
    static final Path ROOT=Path.of("target/test-workspace/"+UUID.randomUUID());
    @DynamicPropertySource static void root(DynamicPropertyRegistry registry){
        registry.add("sheetflow.data-root",ROOT::toString);
    }
    @Autowired FlowJobService service;
    static final String JOBS="/api/flows/jobs";
    static final String SPLIT="""
            {"sources":[{"name":"订单","sheet":"","header":1}],"steps":[],"outputs":[{"sheet":"结果","input":"订单"}],
            "split":{"input":"订单","field":"编号","pattern":"{流水号}_{分组}","serialRule":"LETTER_NO"}}
            """;
    MockMultipartFile csv(int rows){
        var input=new StringBuilder("编号,金额\n");
        for(int i=0;i<rows;i++)input.append("00").append(i).append(",1.5\n");
        return new MockMultipartFile("source0","测试.csv","text/csv",input.toString().getBytes(StandardCharsets.UTF_8));
    }
    String submit(MockHttpSession user,MockHttpServletRequestBuilder request)throws Exception{
        var response=send(user,request.param("code","DEMO"),null).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("QUEUED")).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).get("id").asText();
    }
    JsonNode await(MockHttpSession user,String id,Predicate<JsonNode> condition)throws Exception{
        long end=System.nanoTime()+15_000_000_000L;
        JsonNode job;
        do{
            job=ok(user,get(JOBS+"/"+id),null);
            if(condition.test(job))return job;
            if(!Set.of("QUEUED","RUNNING").contains(job.path("status").asText()))break;
            Thread.sleep(10);
        }while(System.nanoTime()<end);
        throw new AssertionError(job);
    }
    void clean(String id)throws Exception{
        Path dir=ROOT.resolve("flow-jobs").resolve(id);
        for(int i=0;i<500&&Files.exists(dir);i++)Thread.sleep(10);
        assertFalse(Files.exists(dir));
    }
    long current(){return db.queryForObject("SELECT current_value FROM serial_rule WHERE code='LETTER_NO'",Long.class);}
    @Test void studioAndRunnerArchiveAndIsolateOwners()throws Exception{
        var admin=admin();
        var designer=create(admin,"jobdesigner","DESIGNER");
        var operator=create(admin,"joboperator","OPERATOR");
        var source=csv(50);
        ok(designer,multipart("/api/flows/save").file(source).param("code","DEMO").param("name","批量测试")
                .param("base","0").param("plan",SPLIT),null);
        long template=db.queryForObject("SELECT id FROM flow_template WHERE name='批量测试'",Long.class);
        String path="/api/flows/run/"+template+"/jobs";
        send(operator,multipart(path).file(source).file(file(admin,"layout")).param("code","DEMO"),null).andExpect(status().isBadRequest());
        send(operator,multipart(JOBS).file(source).param("code","DEMO").param("plan",SPLIT),null).andExpect(status().isForbidden());
        for(boolean studio:List.of(true,false)){
            var user=studio?designer:operator;
            var other=studio?operator:designer;
            String id=submit(user,studio?multipart(JOBS).file(source).param("templateId",""+template).param("plan",SPLIT)
                    :multipart(path).file(source).param("plan","ignored"));
            await(user,id,j->j.path("status").asText().equals("RUNNING"));
            send(other,get(JOBS+"/"+id),null).andExpect(status().isNotFound());
            send(other,post(JOBS+"/"+id+"/cancel"),null).andExpect(status().isNotFound());
            var job=await(user,id,j->j.path("status").asText().equals("COMPLETED"));
            assertEquals(studio?"STUDIO":"RUNNER",job.get("runMode").asText());
            assertEquals(50,job.get("progressDone").asInt());
            assertEquals(id,ok(admin,get(JOBS+"/"+id),null).get("id").asText());
            for(var item:ok(other,get(JOBS),null))assertNotEquals(id,item.get("id").asText());
            String download="/api/flows/runs/"+job.get("runId").asText()+"/download";
            send(other,get(download),null).andExpect(status().isNotFound());
            var bytes=send(user,get(download),null).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
            try(var zip=new ZipInputStream(new java.io.ByteArrayInputStream(bytes))){
                for(int i=0;i<50;i++)assertTrue(zip.getNextEntry().getName().endsWith("_00"+i+".xlsx"));
                assertNull(zip.getNextEntry());
            }
            clean(id);
        }
    }
    @Test void cancellationAndFailureAfterAllocationRollback()throws Exception{
        var admin=admin();
        long before=current();
        String id=submit(admin,multipart(JOBS).file(csv(500)).param("plan",SPLIT));
        await(admin,id,j->j.get("progressDone").asInt()>0&&j.get("phase").asText().equals("生成文件"));
        assertEquals("CANCELLED",ok(admin,post(JOBS+"/"+id+"/cancel"),null).get("status").asText());
        clean(id);
        assertEquals(before,current());
        // Force the very last DB write to fail after the artifact was moved.
        db.execute("ALTER TABLE flow_job ADD CONSTRAINT fail_commit CHECK (template_name <> '模拟失败' OR status <> 'COMPLETED')");
        try{
            String failed=submit(admin,multipart(JOBS).file(csv(2)).param("name","模拟失败").param("plan",SPLIT));
            var job=await(admin,failed,j->j.path("status").asText().equals("FAILED"));
            assertEquals(2,job.path("progressDone").asInt());
            clean(failed);
            assertEquals(before,current());
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM flow_run WHERE template_name IN ('模拟失败','未命名模板')",Integer.class));
            try(var files=Files.list(ROOT.resolve("flow-runs"))){
                assertEquals(db.queryForObject("SELECT COUNT(*) FROM flow_run",Long.class),files.count());
            }
        }finally{db.execute("ALTER TABLE flow_job DROP CONSTRAINT fail_commit");}
    }
    @Test void queuedCancellationAndSaturatedQueueCleanSpools()throws Exception{
        var admin=admin();
        var workers=(ThreadPoolExecutor)ReflectionTestUtils.getField(service,"workers");
        var release=new CountDownLatch(1);
        Runnable hold=()->{
            try{release.await();}
            catch(InterruptedException e){Thread.currentThread().interrupt();}
        };
        try{
            // Occupy every thread so no workbook has to be generated to exercise rejection.
            workers.setCorePoolSize(workers.getMaximumPoolSize());
            for(int i=0;i<workers.getMaximumPoolSize();i++)workers.execute(hold);
            String id=submit(admin,multipart(JOBS).file(csv(1)).param("plan",SPLIT));
            assertEquals("QUEUED",ok(admin,get(JOBS+"/"+id),null).path("status").asText());
            while(workers.getQueue().remainingCapacity()>0)workers.execute(hold);
            send(admin,multipart(JOBS).file(csv(1)).param("code","DEMO").param("plan",SPLIT),null)
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("后台导出队列已满，请稍后再试"));
            assertEquals("CANCELLED",ok(admin,post(JOBS+"/"+id+"/cancel"),null).path("status").asText());
            clean(id);
            try(var jobs=Files.list(ROOT.resolve("flow-jobs"))){assertEquals(0,jobs.count());}
        }finally{
            release.countDown();
            workers.setCorePoolSize(2);
        }
    }
    @Test void restartRecoveryAndValidation()throws Exception{
        var admin=admin();
        for(String state:List.of("QUEUED","RUNNING")){
            String id=UUID.randomUUID().toString();
            db.update("INSERT INTO flow_job(id,subject_code,template_name,run_mode,created_by,created_by_name,status,phase) VALUES(?,'DEMO','test','STUDIO','trial','trial',?,'test')",id,state);
            Files.createDirectories(ROOT.resolve("flow-jobs").resolve(id));
            service.recover();
            var result=ok(admin,get(JOBS+"/"+id),null);
            assertEquals("FAILED",result.get("status").asText());
            assertEquals("服务已重启，请重新提交导出",result.get("errorMessage").asText());
            clean(id);
        }
        var invalid=new MockMultipartFile("layout","版式.csv","text/csv",csv(1).getBytes());
        send(admin,multipart(JOBS).file(csv(1)).file(invalid).param("plan",SPLIT).param("code","DEMO"),null)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").exists());
    }

    @Test void runtimeRulesReachWorkerAndAllEndpointsValidateBeforeExecution()throws Exception{
        var actor=admin();
        db.update("INSERT INTO flow_template(subject_id,name,revision,definition,created_by) VALUES(1,'清洗',1,?,'trial')",FlowDiagnoseTest.GROUP);
        long template=db.queryForObject("SELECT id FROM flow_template WHERE name='清洗'",Long.class);
        String path="/api/flows/run/"+template+"/";
        var file=FlowDiagnoseTest.shifted("￥1,200.50元");
        for(String action:List.of("trial","diagnose","diagnose/export","export","jobs")){
            send(actor,multipart(path+action).file(file).param("code","DEMO").param("overrides","{\"steps\":[]}"),null)
                    .andExpect(status().isBadRequest());
        }
        var id=submit(actor,multipart(path+"jobs").file(file).param("overrides",FlowDiagnoseTest.RULES));
        var job=await(actor,id,j->"COMPLETED".equals(j.path("status").asText()));
        var bytes=send(actor,get("/api/flows/runs/"+job.path("runId").asText()+"/download"),null)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try(var book=new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(bytes))){
            assertEquals(1500.5,book.getSheetAt(0).getRow(1).getCell(2).getNumericCellValue());
        }
        assertEquals(FlowDiagnoseTest.GROUP,db.queryForObject("SELECT definition FROM flow_template WHERE id=?",String.class,template));
    }

    @Test void runnerJobExcludesSecondaryRowsBeforeBuildingZip()throws Exception{
        var actor=admin();
        String plan="""
            {"sources":[{"name":"订单","header":1},{"name":"登记","header":1}],"steps":[],
             "outputs":[{"sheet":"主表","input":"订单"},{"sheet":"明细","input":"登记"}],
             "split":{"input":"订单","field":"编号","pattern":"{分组}"}}
            """;
        db.update("INSERT INTO flow_template(subject_id,name,revision,definition,created_by) VALUES(1,'排除测试',1,?,'trial')",plan);
        long template=db.queryForObject("SELECT id FROM flow_template WHERE name='排除测试'",Long.class);
        var secondary=new MockMultipartFile("source1","登记.csv","text/csv",csv(3).getBytes());
        var id=submit(actor,multipart("/api/flows/run/"+template+"/jobs").file(csv(3)).file(secondary)
                .param("overrides","{\"excludeGroups\":[\"000\",\"002\"]}"));
        var job=await(actor,id,j->"COMPLETED".equals(j.path("status").asText()));
        assertEquals(1,job.get("progressDone").asInt());
        var bytes=send(actor,get("/api/flows/runs/"+job.path("runId").asText()+"/download"),null)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try(var zip=new ZipInputStream(new java.io.ByteArrayInputStream(bytes))){
            assertEquals("001.xlsx",zip.getNextEntry().getName());
            assertNull(zip.getNextEntry());
        }
        clean(id);
    }
}
