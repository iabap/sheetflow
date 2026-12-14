package com.company.confirmation;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

@Transactional
class TemplateLifecycleTest extends PlatformTest {
    private static final String PATH="/api/flows/";
    private long revision(int revision,String plan,byte[] layout){
        db.update("""
                INSERT INTO flow_template(subject_id,name,revision,definition,layout_xlsx,created_by,description,change_note)
                VALUES(1,'版本治理',?,?,?,'trial','合成示例',?)
                """,revision,plan,layout,"修订 "+revision);
        return db.queryForObject("SELECT id FROM flow_template WHERE name='版本治理' AND revision=?",Long.class,revision);
    }
    @Test void archiveRestoreAndDeleteFamily()throws Exception{
        var admin=admin();var file=file(admin,"source0");
        long v1=revision(1,PLAN,null),v2=revision(2,PLAN,null);
        String path=PATH+v1;
        assertEquals(2,ok(admin,post(path+"/archive?code=DEMO"),null).path("count").asInt());
        for(String endpoint:List.of("/api/flows","/api/flows/runnable")){
            var rows=ok(admin,get(endpoint+"?code=DEMO"),null);
            for(var row:rows)assertNotEquals("版本治理",row.path("name").asText());
            int matches=0;
            for(var row:ok(admin,get(endpoint+"?code=DEMO&includeArchived=true"),null))
                if("版本治理".equals(row.path("name").asText())){assertTrue(row.path("archived").asBoolean());matches++;}
            assertEquals(2,matches);
        }
        for(String action:List.of("trial","export","diagnose","jobs"))
            send(admin,multipart(PATH+"run/"+v2+"/"+action).file(file).param("code","DEMO"),null)
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("该模板已归档，请先恢复后再运行"));
        send(admin,post(path+"/rollback?code=DEMO"),null).andExpect(status().isBadRequest());
        send(admin,post(path+"/clone?code=DEMO"),Map.of("name","版本治理")).andExpect(status().isBadRequest());
        ok(admin,post(path+"/archive?code=DEMO&archived=false"),null);
        assertTrue(ok(admin,multipart(PATH+"run/"+v2+"/trial").file(file).param("code","DEMO"),null).path("error").isNull());
        assertEquals(2,ok(admin,delete(path+"?code=DEMO"),null).path("deleted").asInt());
    }
    @Test void historyProtectsEveryRevision()throws Exception{
        var admin=admin();
        long id=revision(1,PLAN,null),other=revision(2,PLAN,null);
        send(admin,multipart(PATH+"run/"+id+"/export").file(file(admin,"source0")).param("code","DEMO"),null).andExpect(status().isOk());
        for(String property:List.of("template_name='不同名称'","template_name='版本治理',template_id=NULL")){
            db.update("UPDATE flow_run SET "+property+" WHERE template_id=?",id);
            send(admin,delete(PATH+other+"?code=DEMO"),null).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value("该模板已有导出运行记录，无法直接删除，建议先归档以保留审计追踪"));
        }
    }
    @Test void cloneAndRollbackPreserveContent()throws Exception{
        var admin=admin();var layout=file(admin,"layout").getBytes();
        long id=revision(1,PLAN,layout);
        revision(2,PLAN.replace("结果","新结果"),null);
        String path=PATH+id;
        var copy=ok(admin,post(path+"/clone?code=DEMO"),Map.of("name","独立副本","visibility","PRIVATE","description","独立"));
        assertEquals(1,copy.path("revision").asInt());
        var rollback=ok(admin,post(path+"/rollback?code=DEMO"),null);
        assertEquals(3,rollback.path("revision").asInt());
        assertEquals(3,db.queryForObject("SELECT COUNT(*) FROM flow_template WHERE name='版本治理'",Integer.class));
        for(var row:List.of(copy,rollback)){
            long key=row.path("id").asLong();
            assertEquals(PLAN,db.queryForObject("SELECT definition FROM flow_template WHERE id=?",String.class,key));
            assertArrayEquals(layout,db.queryForObject("SELECT layout_xlsx FROM flow_template WHERE id=?",byte[].class,key));
        }
        assertEquals("回滚至 v1",db.queryForObject("SELECT change_note FROM flow_template WHERE id=?",String.class,rollback.path("id").asLong()));
        send(admin,get(path+"/diff?code=DEMO&compareTo="+copy.path("id").asLong()),null).andExpect(status().isBadRequest());
    }
    @Test void structuredDiffIsDirectional()throws Exception{
        String before="""
                {"sources":[{"name":"订单","header":1}],
                 "steps":[{"name":"筛选","op":"filter","arg":"10"},{"name":"旧","op":"group"}],
                 "outputs":[{"sheet":"结果","input":"订单"},{"sheet":"旧"}],
                 "bindings":[{"sheet":"表","cell":"A1","field":"金额"},{"sheet":"表","cell":"B1"}],
                 "split":{"input":"订单","field":"编号"}}
                """;
        String after=before.replace("旧","新").replace("\"10\"","\"20\"").replace("B1","C1")
                .replace("金额","数量").replace("编号","类型").replace("结果\",\"input\":\"订单","结果\",\"input\":\"筛选");
        long a=revision(1,before,new byte[]{1}),b=revision(2,after,new byte[]{2});
        var diff=ok(admin(),get(PATH+b+"/diff?code=DEMO&compareTo="+a),null);
        assertEquals(1,diff.path("fromRevision").asInt());
        assertEquals(2,diff.path("toRevision").asInt());
        assertTrue(diff.path("layoutChanged").asBoolean());
        assertEquals("MODIFIED",diff.at("/split/status").asText());
        assertTrue(diff.at("/steps/0/afterSummary").asText().contains("20"));
        for(String key:List.of("steps","outputs","bindings")){
            var statuses=new ArrayList<String>();
            for(var item:diff.path(key))statuses.add(item.path("status").asText());
            assertEquals(List.of("MODIFIED","REMOVED","ADDED"),statuses);
        }
    }
    @Test void operatorsAndOtherDesignersCannotMutatePrivateHistory()throws Exception{
        var admin=admin();var operator=create(admin,"lifeOperator","OPERATOR");var other=create(admin,"lifeDesigner","DESIGNER");
        long one=revision(1,PLAN,null),two=revision(2,PLAN,null);
        db.update("UPDATE flow_template SET visibility='PRIVATE' WHERE id=?",two);
        for(var actor:List.of(operator,other))for(long id:List.of(one,two)){
            send(actor,post(PATH+id+"/archive?code=DEMO"),null).andExpect(status().isForbidden());
            send(actor,post(PATH+id+"/rollback?code=DEMO"),null).andExpect(status().isForbidden());
            send(actor,delete(PATH+id+"?code=DEMO"),null).andExpect(status().isForbidden());
        }
        send(other,get(PATH+one+"/diff?code=DEMO&compareTo="+two),null).andExpect(status().isForbidden());
        send(operator,post(PATH+one+"/clone?code=DEMO"),Map.of("name","副本")).andExpect(status().isForbidden());
    }
}
