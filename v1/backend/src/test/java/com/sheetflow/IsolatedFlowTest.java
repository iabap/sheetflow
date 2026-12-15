package com.sheetflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.io.*;
import java.net.ServerSocket;
import java.nio.file.*;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import com.fasterxml.jackson.databind.*;

/** Starts its OWN disposable server. Never accepts a database URL, credentials or existing datadir. */
class IsolatedFlowTest {
    @TempDir Path temp;
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules(); MockMvc mvc;long profile;Authentication actor;
    static Authentication actor(String...groups){var token=OidcIdToken.withTokenValue("synthetic").subject("test-operator").claim("groups",List.of(groups)).build();var user=new DefaultOidcUser(List.of(),token);return new UsernamePasswordAuthenticationToken(user,null,List.of());}
    static MockMultipartFile f(String name,byte[] bytes){return new MockMultipartFile(name,name+".xlsx",TemplatePreviewApiTest.XLSX,bytes);}
    JsonNode result(ResultActions r,int status)throws Exception{return json.readTree(r.andExpect(status().is(status)).andReturn().getResponse().getContentAsByteArray());}
    JsonNode batch(byte[] ar,byte[] ledger,String mapping,String remark)throws Exception{return result(mvc.perform(multipart("/api/batches").file(f("ar",ar)).file(f("ledger",ledger)).param("profileId",""+profile).param("cutoff","2026-10-31").param("remark",remark).param("adHocColumnMapping",mapping).principal(actor)),201);}
    byte[] change(byte[] bytes,Consumer<XSSFWorkbook> edit)throws Exception{try(var w=new XSSFWorkbook(new ByteArrayInputStream(bytes));var out=new ByteArrayOutputStream()){edit.accept(w);w.write(out);return out.toByteArray();}}
    @Test void migratesExistingHistoryAndRunsFiveApiScenarios() throws Exception {
        String mysqld = System.getenv("SHEETFLOW_ISOLATED_MYSQLD");
        if (mysqld == null || mysqld.isBlank()) mysqld = System.getenv("XZF_ISOLATED_MYSQLD");
        Assumptions.assumeTrue(mysqld != null && !mysqld.isBlank(), "SHEETFLOW_ISOLATED_MYSQLD not set");
        Path exe=Path.of(mysqld).toAbsolutePath(), data=temp.resolve("data"), init=temp.resolve("init.sql");String pw=UUID.randomUUID().toString();
        int port;try(var s=new ServerSocket(0,1,java.net.InetAddress.getLoopbackAddress())){port=s.getLocalPort();}assertNotEquals(13306,port);
        var args=List.of(exe.toString(),"--no-defaults","--basedir="+exe.getParent().getParent(),"--datadir="+data);
        var setup=new ArrayList<>(args);setup.add("--initialize-insecure");Process prepare=new ProcessBuilder(setup).redirectErrorStream(true).redirectOutput(temp.resolve("initialize.log").toFile()).start();
        try{assertTrue(prepare.waitFor(90,TimeUnit.SECONDS));assertEquals(0,prepare.exitValue(),"isolated MySQL initialize failed");}finally{if(prepare.isAlive())prepare.destroyForcibly().waitFor();}
        Files.writeString(init,"ALTER USER 'root'@'localhost' IDENTIFIED BY '"+pw+"';\nCREATE DATABASE sheetflow_isolated CHARACTER SET utf8mb4;\n");var start=new ArrayList<>(args);start.addAll(List.of("--bind-address=127.0.0.1","--socket="+temp.resolve("mysqld.sock"),"--mysqlx=OFF","--port="+port,"--skip-log-bin","--init-file="+init,"--innodb-buffer-pool-size=64M"));
        Process dbp=new ProcessBuilder(start).redirectErrorStream(true).redirectOutput(temp.resolve("server.log").toFile()).start();String url="jdbc:mysql://127.0.0.1:"+port+"/sheetflow_isolated?allowPublicKeyRetrieval=true&sslMode=DISABLED&connectTimeout=500";
        try{boolean ready=false;for(int i=0;i<150&&dbp.isAlive();i++){try(var con=DriverManager.getConnection(url,"root",pw);var st=con.createStatement();var rs=st.executeQuery("select @@datadir")){rs.next();assertTrue(Files.isSameFile(data,Path.of(rs.getString(1))));ready=true;break;}catch(java.sql.SQLException notReady){Thread.sleep(200);}}assertTrue(ready,"isolated MySQL did not start");Files.delete(init);
            var ds=new DriverManagerDataSource(url,"root",pw);var db=new JdbcTemplate(ds);Flyway.configure().dataSource(ds).target("1").load().migrate();
            UUID old=UUID.randomUUID();Path artifacts=Files.createDirectory(temp.resolve("artifacts"));String oldKey=UUID.randomUUID()+".zip";try(var z=new ZipOutputStream(Files.newOutputStream(artifacts.resolve(oldKey)))){z.putNextEntry(new ZipEntry("synthetic.txt"));z.write(1);z.closeEntry();}byte[] prior=Files.readAllBytes(artifacts.resolve(oldKey));
            db.update("INSERT INTO batch(id,profile_id,cutoff,status,ar_sha256,ledger_sha256,report_json,artifact_key) VALUES(?,1,'2026-10-31','GENERATED',?,?,?,?)",old.toString(),"0".repeat(64),"1".repeat(64),"{\"letters\":[],\"issues\":[],\"sourceTotal\":0,\"eligibleTotal\":0,\"blockedTotal\":0}",oldKey);
            Flyway.configure().dataSource(ds).target("10").load().migrate();
            db.update("""
                    INSERT INTO flow_template(subject_id,name,revision,definition,created_by)
                    VALUES(1,'legacy',5,'{}','editor'),(1,'legacy',2,'{}','original')
                    """);
            Flyway.configure().dataSource(ds).load().migrate();
            assertEquals(List.of("original","original"),db.queryForList("SELECT owner_by FROM flow_template WHERE name='legacy'",String.class));
            db.update("DELETE FROM flow_template WHERE name='legacy'");
            var access=new SecurityConfig.SubjectAccess("groups",false,db);
            var target=new Workbench(db,json,access,artifacts.toString(),new AuditService(db,access));var pf=new ProxyFactory(target);pf.setProxyTargetClass(true);pf.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(ds),new AnnotationTransactionAttributeSource()));var work=(Workbench)pf.getProxy();mvc=MockMvcBuilders.standaloneSetup(new WorkbenchController(work)).build();actor=actor("sheetflow:DEMO:operator","sheetflow:DEMO:publisher","sheetflow:0004:publisher");
            mvc.perform(post("/api/subjects").param("code","0004").param("name","合成四号").principal(actor("ROLE_ADMIN"))).andExpect(status().isCreated());assertThrows(org.springframework.security.access.AccessDeniedException.class,()->work.addSubject(actor,"OTHER","越权"));
            var ver=result(mvc.perform(multipart("/api/profiles/1/versions").file(f("template",TemplatePreviewApiTest.template(true))).param("templateMode","ANCHOR_V1").param("subjectName","合成主体").param("title","合成函").param("accounts","1122010020,2204010020").param("rules","{}").principal(actor)),201);profile=ver.get("id").asLong();assertEquals(2,ver.get("version").asInt());assertEquals(1,work.detail(actor,old).version());assertArrayEquals(prior,Files.readAllBytes(work.download(actor,old)));
            byte[] ar=work.sample("ar"), ledger=work.sample("ledger");var good=batch(ar,ledger,"{}","十月合成");assertEquals(2,good.path("eligibleCount").asInt());String id=good.path("id").asText();assertTrue(good.path("businessNo").asText().matches("DEMO-\\d{8}-01"));
            mvc.perform(post("/api/batches/"+id+"/generate").principal(actor)).andExpect(status().isOk());var reg=mvc.perform(get("/api/batches/"+id+"/exports/register").principal(actor)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();try(var w=new XSSFWorkbook(new ByteArrayInputStream(reg))){assertNotNull(w.getSheet("发函台账"));}
            var mismatch=batch(change(ar,w->w.getSheetAt(0).getRow(3).getCell(6).setCellValue(590)),ledger,"{}","余额不平");assertEquals(1,mismatch.path("eligibleCount").asInt());assertEquals("10.00",mismatch.at("/report/contractDifference").asText());
            var mixed=batch(change(ar,w->{var r=w.getSheetAt(0).getRow(4);r.getCell(0).setCellValue("TEST-A");r.getCell(1).setCellValue("0000009999");}),ledger,"{}","混客户");assertEquals(0,mixed.path("eligibleCount").asInt());mvc.perform(post("/api/batches/"+mixed.path("id").asText()+"/generate").principal(actor)).andExpect(status().isConflict());
            var missing=batch(ar,change(ledger,w->w.getSheetAt(0).getRow(2).getCell(1).setBlank()),"{}","缺参考");assertEquals(2,missing.path("eligibleCount").asInt());assertTrue(missing.at("/report/issues/0/message").asText().contains("付款参考"));
            byte[] renamed=change(ar,w->w.getSheetAt(0).getRow(2).getCell(6).setCellValue("合成布局余额"));var scan=result(mvc.perform(multipart("/api/batches/inspect").file(f("file",renamed)).param("profileId",""+profile).param("kind","auto").principal(actor)),200);assertEquals("ar",scan.path("kind").asText());assertEquals("ar.balance",scan.at("/missing/0").asText());assertEquals(2,batch(renamed,ledger,"{\"ar.balance\":\"合成布局余额\"}","纠偏").path("eligibleCount").asInt());
            assertEquals(1,work.batches(actor,"DEMO","GENERATED","十月").size());assertTrue(work.batches(actor,"0004",null,null).isEmpty());assertFalse(work.versions(actor,profile).get(0).columns().contains("合成布局余额"));
            byte[] standard=mvc.perform(get("/api/schemes/template/standard").param("profileId",""+profile).principal(actor)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
            int beforeTrial = db.queryForObject("SELECT COUNT(*) FROM batch", Integer.class);
            var trial = result(mvc.perform(multipart("/api/schemes/trial")
                    .file(f("ar", renamed)).file(f("ledger", ledger)).file(f("template", standard))
                    .param("profileId", ""+profile).param("subjectName", "试算主体").param("cutoff", "2026-10-31")
                    .param("columns", "{\"ar.balance\":\"合成布局余额\"}").param("accounts", "1122010020")
                    .param("rules", "{\"keepLedgerRows\":true}").principal(actor)), 200);
            assertEquals("600.00", trial.path("balance").asText());
            assertEquals(4, trial.at("/contracts/0/row").asInt());
            assertEquals(2, trial.path("postings").size());
            assertEquals("设备报表", trial.at("/book/sheets/1/name").asText());
            assertEquals(beforeTrial, db.queryForObject("SELECT COUNT(*) FROM batch", Integer.class));
            assertThrows(org.springframework.security.access.AccessDeniedException.class, () ->
                    work.trial(actor("sheetflow:DEMO:operator"), profile, "试算", java.time.LocalDate.of(2026,10,31),
                            ar, ledger, "{}", "1122010020", "{}", standard));
            mvc.perform(multipart("/api/schemes/trial").file(f("ar", ar))
                    .param("profileId", ""+profile).param("subjectName", "试算主体").param("cutoff", "2026-10-31")
                    .param("columns", "{}").param("accounts", "1122010020").param("rules", "{}").principal(actor))
                    .andExpect(status().isBadRequest());
            mvc.perform(multipart("/api/schemes/template/validate").file(f("template",standard)).param("profileId",""+profile).param("templateMode","JXLS_3").principal(actor)).andExpect(status().isOk()).andExpect(jsonPath("$.valid").value(true));
            mvc.perform(multipart("/api/schemes/template/preview").file(f("template",standard)).param("profileId",""+profile).param("templateMode","JXLS_3").param("rows","0").principal(actor)).andExpect(status().isOk());
            var published=result(mvc.perform(multipart("/api/profiles/"+profile+"/versions").file(f("template",standard)).param("templateMode","JXLS_3").param("subjectName","合成主体").param("title","内测").param("accounts","1122010020,2204010020").principal(actor)),201);profile=published.path("id").asLong();assertEquals(3,published.path("version").asInt());var jb=batch(ar,ledger,"{}","JXLS核对");UUID jid=UUID.fromString(jb.path("id").asText());work.generate(actor,jid);
            try(var zip=new ZipFile(work.download(actor,jid).toFile());var x=new XSSFWorkbook(zip.getInputStream(zip.getEntry("询证函/TEST-A 合成客户甲-询证函.xlsx")))){assertEquals("客户编码：0000009001",x.getSheet("询证函").getRow(2).getCell(5).getStringCellValue());assertNotNull(zip.getEntry("发函台账.xlsx"));}
            assertArrayEquals(prior,Files.readAllBytes(work.download(actor,old)));

            byte[] largeAr = change(ar, w -> {
                var sheet = w.getSheetAt(0);
                for (int i = 0; i < 11; i++) {
                    var row = sheet.createRow(5 + i);
                    var values = List.of("TEST-A", "0000009001", "合成客户甲", "LARGE-" + i,
                            "999999999999.99", "0", "999999999999.99");
                    for (int j = 0; j < values.size(); j++) row.createCell(j).setCellValue(values.get(j));
                }
            });
            var precision = batch(largeAr, ledger, "{}", "精度阻断");
            assertEquals(1, precision.path("eligibleCount").asInt());
            assertEquals("JXLS-PRECISION", precision.at("/report/issues/0/rule").asText());
            mvc.perform(post("/api/batches/" + precision.path("id").asText() + "/generate").principal(actor))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("GENERATED"));

            var strict = result(mvc.perform(multipart("/api/profiles/" + profile + "/versions")
                    .param("subjectName", "合成主体").param("title", "内测").param("accounts", "1122010020,2204010020")
                    .param("rules", "{\"allOrNothing\":true}").principal(actor)), 201);
            profile = strict.path("id").asLong();
            var strictBatch = batch(change(ar, w -> w.getSheetAt(0).getRow(3).getCell(6).setCellValue(590)),
                    ledger, "{}", "整批锁定");
            assertEquals(1, strictBatch.path("eligibleCount").asInt());
            String strictId = strictBatch.path("id").asText();
            mvc.perform(multipart("/api/profiles/" + profile + "/versions").param("subjectName", "合成主体")
                    .param("title", "内测").param("accounts", "1122010020,2204010020").param("rules", "{}")
                    .principal(actor)).andExpect(status().isCreated());
            mvc.perform(get("/api/batches/" + strictId).principal(actor)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.allOrNothing").value(true));
            mvc.perform(post("/api/batches/" + strictId + "/generate").principal(actor)).andExpect(status().isConflict());
            mvc.perform(get("/api/batches/" + missing.path("id").asText()).principal(actor)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.allOrNothing").value(false));
            mvc.perform(post("/api/batches/" + missing.path("id").asText() + "/generate").principal(actor))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("GENERATED"));
            verifyRunner(db);
        }finally{if(dbp.isAlive()){try(var con=DriverManager.getConnection(url,"root",pw);var st=con.createStatement()){st.execute("SHUTDOWN");}catch(java.sql.SQLException ignored){} if(!dbp.waitFor(15,TimeUnit.SECONDS)) dbp.destroyForcibly().waitFor();} Files.deleteIfExists(init);}
    }

    private void verifyRunner(JdbcTemplate db) throws Exception {
        var publisher=actor("sheetflow:DEMO:publisher");
        var operator=actor("sheetflow:DEMO:operator");
        var other=actor("sheetflow:0004:operator");
        var access=new SecurityConfig.SubjectAccess("groups",false,db);
        var audit=new AuditService(db,access);
        var target=new FlowController(access,db,json,new FlowAssistant(json,"unused"),new SerialService(db),
                new FlowRunService(db,json,access,temp.toString(),90,audit),null,audit);
        var factory=new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(db.getDataSource()),new AnnotationTransactionAttributeSource()));
        var controller=(FlowController)factory.getProxy();
        mvc=MockMvcBuilders.standaloneSetup(controller).build();
        var source=f("source0",controller.example(publisher,"DEMO","orders1").getBody());
        var layout=f("layout",controller.example(publisher,"DEMO","stock").getBody());
        for(int i=0;i<4;i++){
            boolean split=(i&1)!=0,custom=(i&2)!=0;
            var plan=json.createObjectNode();
            plan.putArray("sources").addObject().put("name","订单").put("sheet","示例").put("header",1);
            plan.putArray("steps");
            plan.putArray("outputs").addObject().put("sheet","订单结果").put("input","订单").putArray("columns");
            if(split)plan.putObject("split").put("input","订单").put("field","客户编号");
            if(custom)plan.putArray("bindings").addObject().put("sheet","示例").put("cell","A1")
                    .put("input","订单").put("field","客户编号").put("mode","first");
            var save=multipart("/api/flows/save").file(source);
            if(custom)save.file(layout);
            mvc.perform(save.param("code","DEMO").param("name","订单/表").param("base",""+i).param("changeNote","调整输出")
                    .param("plan",plan.toString()).principal(publisher)).andExpect(status().isOk());
            var list=result(mvc.perform(get("/api/flows/runnable").param("code","DEMO").principal(operator)),200);
            assertEquals(i+1,list.size());
            var latest=list.get(0);
            assertEquals(i+1,latest.get("revision").asInt());
            assertEquals(custom,latest.get("hasLayout").asBoolean());
            assertEquals(split,latest.get("split").asBoolean());
            assertEquals("订单",latest.at("/sources/0/name").asText());
            assertFalse(latest.has("definition")||latest.has("layout"));
            String path="/api/flows/run/"+latest.get("id").asLong();
            for(String action:List.of("/trial","/export")){
                mvc.perform(multipart(path+action).file(source).param("code","0004").principal(other)).andExpect(status().isBadRequest());
                mvc.perform(multipart(path+action).file(source).file(layout).param("code","DEMO").principal(operator)).andExpect(status().isBadRequest());
            }
            mvc.perform(get(path+"/layout").param("code","0004").principal(other)).andExpect(status().isBadRequest());
            mvc.perform(get(path+"/layout").param("code","DEMO").principal(operator)).andExpect(status().is(custom?200:400));
            var preview=result(mvc.perform(multipart(path+"/trial").file(source).param("code","DEMO").param("plan","invalid")
                    .param("previewIndex",split?"1":"0").principal(operator)),200);
            assertTrue(preview.path("error").isNull(),preview.toString());
            assertEquals(custom?"示例":"订单结果",preview.at("/workbook/sheets/0/name").asText());
            if(split)assertEquals("C02",preview.at("/files/1/key").asText());
            var download=mvc.perform(multipart(path+"/export").file(source).param("code","DEMO").principal(operator))
                    .andExpect(status().isOk()).andReturn().getResponse();
            var disposition=org.springframework.http.ContentDisposition.parse(download.getHeader("Content-Disposition"));
            assertEquals("订单_表_v"+(i+1)+(split?".zip":".xlsx"),disposition.getFilename());
            var bytes=new ByteArrayInputStream(download.getContentAsByteArray());
            if(split){
                try(var zip=new ZipInputStream(bytes)){
                    for(String key:List.of("C01","C02")){
                        assertTrue(zip.getNextEntry().getName().contains(key));
                        try(var book=new XSSFWorkbook(new ByteArrayInputStream(zip.readAllBytes()))){
                            assertEquals(key,book.getSheetAt(0).getRow(custom?0:1).getCell(0).getStringCellValue());
                        }
                    }
                    assertNull(zip.getNextEntry());
                }
            }else try(var book=new XSSFWorkbook(bytes)){
                assertEquals("C01",book.getSheetAt(0).getRow(custom?0:1).getCell(0).getStringCellValue());
            }
        }
    }
}
