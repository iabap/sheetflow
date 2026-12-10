package com.company.confirmation;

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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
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
@EnabledIfEnvironmentVariable(named="XZF_ISOLATED_MYSQLD",matches=".+")
class IsolatedFlowTest {
    @TempDir Path temp;
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules(); MockMvc mvc;long profile;Authentication actor;
    static Authentication actor(String...groups){var token=OidcIdToken.withTokenValue("synthetic").subject("test-operator").claim("groups",List.of(groups)).build();var user=new DefaultOidcUser(List.of(),token);return new UsernamePasswordAuthenticationToken(user,null,List.of());}
    static MockMultipartFile f(String name,byte[] bytes){return new MockMultipartFile(name,name+".xlsx",TemplatePreviewApiTest.XLSX,bytes);}
    JsonNode result(ResultActions r,int status)throws Exception{return json.readTree(r.andExpect(status().is(status)).andReturn().getResponse().getContentAsByteArray());}
    JsonNode batch(byte[] ar,byte[] ledger,String mapping,String remark)throws Exception{return result(mvc.perform(multipart("/api/batches").file(f("ar",ar)).file(f("ledger",ledger)).param("profileId",""+profile).param("cutoff","2026-10-31").param("remark",remark).param("adHocColumnMapping",mapping).principal(actor)),201);}
    byte[] change(byte[] bytes,Consumer<XSSFWorkbook> edit)throws Exception{try(var w=new XSSFWorkbook(new ByteArrayInputStream(bytes));var out=new ByteArrayOutputStream()){edit.accept(w);w.write(out);return out.toByteArray();}}
    @Test void migratesExistingHistoryAndRunsFiveApiScenarios() throws Exception {
        Path exe=Path.of(System.getenv("XZF_ISOLATED_MYSQLD")).toAbsolutePath(), data=temp.resolve("data"), init=temp.resolve("init.sql");String pw=UUID.randomUUID().toString();
        int port;try(var s=new ServerSocket(0,1,java.net.InetAddress.getLoopbackAddress())){port=s.getLocalPort();}assertNotEquals(13306,port);
        var args=List.of(exe.toString(),"--no-defaults","--basedir="+exe.getParent().getParent(),"--datadir="+data);
        var setup=new ArrayList<>(args);setup.add("--initialize-insecure");Process prepare=new ProcessBuilder(setup).redirectErrorStream(true).redirectOutput(temp.resolve("initialize.log").toFile()).start();
        try{assertTrue(prepare.waitFor(90,TimeUnit.SECONDS));assertEquals(0,prepare.exitValue(),"isolated MySQL initialize failed");}finally{if(prepare.isAlive())prepare.destroyForcibly().waitFor();}
        Files.writeString(init,"ALTER USER 'root'@'localhost' IDENTIFIED BY '"+pw+"';\nCREATE DATABASE xzf_isolated CHARACTER SET utf8mb4;\n");var start=new ArrayList<>(args);start.addAll(List.of("--bind-address=127.0.0.1","--mysqlx=OFF","--port="+port,"--skip-log-bin","--init-file="+init,"--innodb-buffer-pool-size=64M"));
        Process dbp=new ProcessBuilder(start).redirectErrorStream(true).redirectOutput(temp.resolve("server.log").toFile()).start();String url="jdbc:mysql://127.0.0.1:"+port+"/xzf_isolated?allowPublicKeyRetrieval=true&sslMode=DISABLED&connectTimeout=500";
        try{boolean ready=false;for(int i=0;i<150&&dbp.isAlive();i++){try(var con=DriverManager.getConnection(url,"root",pw);var st=con.createStatement();var rs=st.executeQuery("select @@datadir")){rs.next();assertTrue(Files.isSameFile(data,Path.of(rs.getString(1))));ready=true;break;}catch(java.sql.SQLException notReady){Thread.sleep(200);}}assertTrue(ready,"isolated MySQL did not start");Files.delete(init);
            var ds=new DriverManagerDataSource(url,"root",pw);var db=new JdbcTemplate(ds);Flyway.configure().dataSource(ds).target("1").load().migrate();
            UUID old=UUID.randomUUID();Path artifacts=Files.createDirectory(temp.resolve("artifacts"));String oldKey=UUID.randomUUID()+".zip";try(var z=new ZipOutputStream(Files.newOutputStream(artifacts.resolve(oldKey)))){z.putNextEntry(new ZipEntry("synthetic.txt"));z.write(1);z.closeEntry();}byte[] prior=Files.readAllBytes(artifacts.resolve(oldKey));
            db.update("INSERT INTO batch(id,profile_id,cutoff,status,ar_sha256,ledger_sha256,report_json,artifact_key) VALUES(?,1,'2026-10-31','GENERATED',?,?,?,?)",old.toString(),"0".repeat(64),"1".repeat(64),"{\"letters\":[],\"issues\":[],\"sourceTotal\":0,\"eligibleTotal\":0,\"blockedTotal\":0}",oldKey);
            Flyway.configure().dataSource(ds).load().migrate();var target=new Workbench(db,json,new SecurityConfig.SubjectAccess("groups",false),artifacts.toString());var pf=new ProxyFactory(target);pf.setProxyTargetClass(true);pf.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(ds),new AnnotationTransactionAttributeSource()));var work=(Workbench)pf.getProxy();mvc=MockMvcBuilders.standaloneSetup(new WorkbenchController(work)).build();actor=actor("xzf:DEMO:operator","xzf:DEMO:publisher","xzf:0004:publisher");
            mvc.perform(post("/api/subjects").param("code","0004").param("name","合成四号").principal(actor)).andExpect(status().isCreated());assertThrows(org.springframework.security.access.AccessDeniedException.class,()->work.addSubject(actor,"OTHER","越权"));
            var ver=result(mvc.perform(multipart("/api/profiles/1/versions").file(f("template",TemplatePreviewApiTest.template(true))).param("templateMode","ANCHOR_V1").param("subjectName","合成主体").param("title","合成函").param("accounts","1122010020,2204010020").param("rules","{}").principal(actor)),201);profile=ver.get("id").asLong();assertEquals(2,ver.get("version").asInt());assertEquals(1,work.detail(actor,old).version());assertArrayEquals(prior,Files.readAllBytes(work.download(actor,old)));
            byte[] ar=work.sample("ar"), ledger=work.sample("ledger");var good=batch(ar,ledger,"{}","十月合成");assertEquals(2,good.path("eligibleCount").asInt());String id=good.path("id").asText();assertTrue(good.path("businessNo").asText().matches("DEMO-\\d{8}-01"));
            mvc.perform(post("/api/batches/"+id+"/generate").principal(actor)).andExpect(status().isOk());var reg=mvc.perform(get("/api/batches/"+id+"/exports/register").principal(actor)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();try(var w=new XSSFWorkbook(new ByteArrayInputStream(reg))){assertNotNull(w.getSheet("发函台账"));}
            var mismatch=batch(change(ar,w->w.getSheetAt(0).getRow(3).getCell(6).setCellValue(590)),ledger,"{}","余额不平");assertEquals(1,mismatch.path("eligibleCount").asInt());assertEquals("10.00",mismatch.at("/report/contractDifference").asText());
            var mixed=batch(change(ar,w->{var r=w.getSheetAt(0).getRow(4);r.getCell(0).setCellValue("TEST-A");r.getCell(1).setCellValue("0000009999");}),ledger,"{}","混客户");assertEquals(0,mixed.path("eligibleCount").asInt());mvc.perform(post("/api/batches/"+mixed.path("id").asText()+"/generate").principal(actor)).andExpect(status().isConflict());
            var missing=batch(ar,change(ledger,w->w.getSheetAt(0).getRow(2).getCell(1).setBlank()),"{}","缺参考");assertEquals(2,missing.path("eligibleCount").asInt());assertTrue(missing.at("/report/issues/0/message").asText().contains("付款参考"));
            byte[] renamed=change(ar,w->w.getSheetAt(0).getRow(2).getCell(6).setCellValue("合成布局余额"));var scan=result(mvc.perform(multipart("/api/batches/inspect").file(f("file",renamed)).param("profileId",""+profile).param("kind","auto").principal(actor)),200);assertEquals("ar",scan.path("kind").asText());assertEquals("ar.balance",scan.at("/missing/0").asText());assertEquals(2,batch(renamed,ledger,"{\"ar.balance\":\"合成布局余额\"}","纠偏").path("eligibleCount").asInt());
            assertEquals(1,work.batches(actor,"DEMO","GENERATED","十月").size());assertTrue(work.batches(actor,"0004",null,null).isEmpty());assertFalse(work.versions(actor,profile).get(0).columns().contains("合成布局余额"));
            byte[] standard=mvc.perform(get("/api/schemes/template/standard").param("profileId",""+profile).principal(actor)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
            mvc.perform(multipart("/api/schemes/template/validate").file(f("template",standard)).param("profileId",""+profile).param("templateMode","JXLS_3").principal(actor)).andExpect(status().isOk()).andExpect(jsonPath("$.valid").value(true));
            mvc.perform(multipart("/api/schemes/template/preview").file(f("template",standard)).param("profileId",""+profile).param("templateMode","JXLS_3").param("rows","0").principal(actor)).andExpect(status().isOk());
            var published=result(mvc.perform(multipart("/api/profiles/"+profile+"/versions").file(f("template",standard)).param("templateMode","JXLS_3").param("subjectName","合成主体").param("title","内测").param("accounts","1122010020,2204010020").principal(actor)),201);profile=published.path("id").asLong();assertEquals(3,published.path("version").asInt());var jb=batch(ar,ledger,"{}","JXLS核对");UUID jid=UUID.fromString(jb.path("id").asText());work.generate(actor,jid);
            try(var zip=new ZipFile(work.download(actor,jid).toFile());var x=new XSSFWorkbook(zip.getInputStream(zip.getEntry("测试样张-001.xlsx")))){assertEquals("0000009001",x.getSheet("函面").getRow(2).getCell(0).getStringCellValue());assertNotNull(zip.getEntry("测试发函台账.xlsx"));}
            assertArrayEquals(prior,Files.readAllBytes(work.download(actor,old)));
        }finally{if(dbp.isAlive()){try(var con=DriverManager.getConnection(url,"root",pw);var st=con.createStatement()){st.execute("SHUTDOWN");}catch(java.sql.SQLException ignored){} if(!dbp.waitFor(15,TimeUnit.SECONDS)) dbp.destroyForcibly().waitFor();} Files.deleteIfExists(init);}
    }
}
