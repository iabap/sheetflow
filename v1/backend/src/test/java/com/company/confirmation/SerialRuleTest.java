package com.company.confirmation;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.io.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SerialRuleTest extends PlatformTest {
    @Autowired SerialService serial;
    @Test void resetPreviewAndExhaustion() throws Exception {
        var admin=admin();
        for(String cycle:List.of("YEARLY","MONTHLY")){
            var id=ok(admin,post("/api/serials"),Map.of("code",cycle,"name","测试","prefix","ABC","rangeStart",12,
                    "rangeEnd",13,"padWidth",3,"dateFormat","YYYYMMDD","resetCycle",cycle)).get("id").asLong();
            db.update("UPDATE serial_rule SET current_value=13,last_period='1999' WHERE id=?",id);
            String prefix="ABC-"+LocalDate.now().toString().replace("-","")+"-";
            assertEquals(List.of(prefix+"012",prefix+"013"),serial.preview(cycle,2));
            assertEquals(13,db.queryForObject("SELECT current_value FROM serial_rule WHERE id=?",Long.class,id));
            assertEquals(serial.preview(cycle,2),serial.allocate(cycle,2));
            assertTrue(assertThrows(IllegalArgumentException.class,()->serial.allocate(cycle,1)).getMessage().contains("剩余 0 个"));
            assertEquals(SerialService.period(cycle,LocalDate.now()),db.queryForObject("SELECT last_period FROM serial_rule WHERE id=?",String.class,id));
        }
        assertEquals("202612",SerialService.period("MONTHLY",LocalDate.of(2026,12,31)));
        assertEquals("2026",SerialService.period("YEARLY",LocalDate.of(2026,12,31)));
    }
    @Test void calibrationAndSettingsChanges()throws Exception{
        var admin=admin();
        var data=new HashMap<String,Object>(Map.of("code","CAL","name","校准","dateFormat","NONE","prefix","X",
                "separator","","rangeStart",11,"rangeEnd",15,"padWidth",3,"resetCycle","NEVER"));
        String url="/api/serials/"+ok(admin,post("/api/serials"),data).path("id").asLong();
        serial.allocate("CAL",2);
        data.put("prefix","Y");
        ok(admin,put(url),data);
        assertEquals(List.of("Y013"),serial.preview("CAL",1));
        data.put("currentValue",16);
        send(admin,put(url),data).andExpect(status().isBadRequest());
        data.put("currentValue",0);
        ok(admin,put(url),data);
        assertEquals(List.of("Y011"),serial.preview("CAL",1));
        ok(admin,delete(url),null);
        assertThrows(IllegalArgumentException.class,()->serial.preview("CAL",1));
    }

    @Test void parallelAllocationsNeverOverlap()throws Exception{
        db.update("INSERT INTO serial_rule(code,name,reset_cycle,date_format) VALUES('CONCURRENT','并行','NEVER','NONE')");
        var pool=Executors.newFixedThreadPool(4);
        try{
            var futures=new ArrayList<Future<List<String>>>();
            for(int i=0;i<8;i++)futures.add(pool.submit(()->serial.allocate("CONCURRENT",2)));
            var all=new HashSet<String>();
            for(var f:futures)all.addAll(f.get(10,TimeUnit.SECONDS));
            assertEquals(16,all.size());
            assertEquals(List.of("0017"),serial.preview("CONCURRENT",1));
        }finally{pool.shutdownNow();}
    }
    @Test void singleCellAndRollback()throws Exception{
        var a=admin();
        var plan=json.readTree(PLAN);
        ((com.fasterxml.jackson.databind.node.ObjectNode)plan).put("serialRule","LETTER_NO").putArray("bindings")
                .addObject().put("sheet","示例").put("cell","F2").put("mode","serial").put("field","编号：");
        var src=file(a,"source0");var layout=file(a,"layout");
        String first=serial.preview("LETTER_NO",1).get(0);
        ok(a,multipart("/api/flows/trial").file(src).file(layout).param("code","DEMO").param("plan",plan.toString()),null);
        send(a,multipart("/api/flows/export").file(src).file(layout).param("code","DEMO").param("plan",plan.toString().replace("F2","F999")),null)
                .andExpect(status().isBadRequest());
        assertEquals(first,serial.preview("LETTER_NO",1).get(0));
        var res=send(a,multipart("/api/flows/export").file(src).file(layout).param("code","DEMO").param("plan",plan.toString()),null)
                .andExpect(status().isOk()).andReturn().getResponse();
        try(var x=new XSSFWorkbook(new ByteArrayInputStream(res.getContentAsByteArray()))){
            assertEquals("编号："+first,x.getSheetAt(0).getRow(1).getCell(5).getStringCellValue());
        }
        assertNotEquals(first,serial.preview("LETTER_NO",1).get(0));
        assertEquals(first,ok(a,get("/api/flows/runs"),null).at("/items/0/serialRange").asText());
    }
}
