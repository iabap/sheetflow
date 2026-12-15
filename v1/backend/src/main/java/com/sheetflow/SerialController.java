package com.sheetflow;

import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/serials")
class SerialController {
    private final AuditService audit;
    private final JdbcTemplate db;
    private final SecurityConfig.SubjectAccess access;
    private final com.fasterxml.jackson.databind.ObjectMapper json;
    SerialController(JdbcTemplate db,SecurityConfig.SubjectAccess access,com.fasterxml.jackson.databind.ObjectMapper json,AuditService audit){
        this.audit=audit;
        this.json=json;this.db=db;this.access=access;}
    record Edit(String code,String name,String prefix,String dateFormat,String separator,long rangeStart,
                long rangeEnd,Long currentValue,int padWidth,String resetCycle){
        Edit {
            prefix=Objects.requireNonNullElse(prefix,"");
            separator=Objects.requireNonNullElse(separator,"-");
            dateFormat=Objects.requireNonNullElse(dateFormat,"YYYY");
            resetCycle=Objects.requireNonNullElse(resetCycle,"YEARLY");
        }
        void validate(long current){
            if(code==null||!code.matches("[A-Z0-9_-]{2,40}"))throw new IllegalArgumentException("编码为 2–40 位大写字母、数字、下划线或横线");
            if(name==null||name.isBlank()||name.length()>80||prefix.length()>40||separator.length()>8)
                throw new IllegalArgumentException("请核对规则名称、前缀和分隔符长度");
            if(!Set.of("NONE","YYYY","YYYYMM","YYYYMMDD").contains(dateFormat)||!Set.of("NEVER","YEARLY","MONTHLY","DAILY").contains(resetCycle))
                throw new IllegalArgumentException("请选择有效日期格式和重置周期");
            if(rangeStart<1||rangeEnd<rangeStart||padWidth<1||padWidth>12)
                throw new IllegalArgumentException("起始号至少为 1，截止号不能小于起始号，补零位数为 1–12");
            if(current!=0&&(current<rangeStart-1||current>rangeEnd))throw new IllegalArgumentException("当前值应在号段内，或填 0 重置");
        }
    }
    @GetMapping Object list(){
        var date=LocalDate.now();
        return db.query("SELECT * FROM serial_rule ORDER BY id",SerialService.READ).stream().map(r->SerialService.summary(r,date)).toList();
    }
    @Transactional
    @PostMapping public Object create(Authentication a,@RequestBody Edit e){
        access.requireAdmin(a);
        long current=Objects.requireNonNullElse(e.currentValue,0L);
        e.validate(current);
        db.update("""
                INSERT INTO serial_rule(code,name,prefix,date_format,`separator`,range_start,range_end,current_value,pad_width,reset_cycle,last_period,created_by)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                """,e.code,e.name,e.prefix,e.dateFormat,e.separator,e.rangeStart,e.rangeEnd,current,e.padWidth,e.resetCycle,
                SerialService.period(e.resetCycle,LocalDate.now()),access.username(a));
        audit.record(a,null,"SERIAL_CREATE",e.code,"");
        return Map.of("id",db.queryForObject("SELECT id FROM serial_rule WHERE code=?",Long.class,e.code));
    }
    private void assertUnused(String code){
        for(String definition:db.queryForList("""
                SELECT f.definition FROM flow_template f WHERE f.archived=FALSE AND f.revision=(
                    SELECT MAX(v.revision) FROM flow_template v WHERE v.subject_id=f.subject_id AND v.name=f.name)
                """,String.class)){
            try{
                if(code.equalsIgnoreCase(json.readValue(definition,com.sheetflow.excel.FlowEngine.Plan.class).activeRule()))
                    throw new IllegalArgumentException("仍有在用模板引用该流水号规则，无法删除或更改编码");
            }catch(com.fasterxml.jackson.core.JsonProcessingException ex){
                throw new IllegalArgumentException("模板定义无效，无法检查流水号引用");
            }
        }
    }
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    @PutMapping("/{id}") public Object update(Authentication a,@PathVariable long id,@RequestBody Edit e){
        access.requireAdmin(a);
        // Lock subjects before serial_rule to match delete() and template publisher lock ordering.
        db.queryForList("SELECT id FROM subject ORDER BY id FOR UPDATE",Long.class);
        var old=db.query("SELECT * FROM serial_rule WHERE id=? FOR UPDATE",SerialService.READ,id).stream().findFirst()
                .orElseThrow(()->new IllegalArgumentException("规则不存在"));
        var today=LocalDate.now();
        long current=e.currentValue!=null?e.currentValue:SerialService.summary(old,today).usedInRange()==0?0:old.currentValue();
        e.validate(current);
        if(!old.code().equalsIgnoreCase(e.code))assertUnused(old.code());
        db.update("""
                UPDATE serial_rule SET code=?,name=?,prefix=?,date_format=?,`separator`=?,range_start=?,range_end=?,
                current_value=?,pad_width=?,reset_cycle=?,last_period=? WHERE id=?
                """,e.code,e.name,e.prefix,e.dateFormat,e.separator,e.rangeStart,e.rangeEnd,current,e.padWidth,e.resetCycle,
                SerialService.period(e.resetCycle,today),id);
        audit.record(a,null,"SERIAL_UPDATE",e.code,"");
        return Map.of("id",id);
    }
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    @DeleteMapping("/{id}") public Object delete(Authentication a,@PathVariable long id){
        access.requireAdmin(a);
        // Template writers take the same subject locks before publishing.
        db.queryForList("SELECT id FROM subject ORDER BY id FOR UPDATE",Long.class);
        String code=db.queryForList("SELECT code FROM serial_rule WHERE id=? FOR UPDATE",String.class,id)
                .stream().findFirst().orElseThrow(()->new IllegalArgumentException("规则不存在"));
        assertUnused(code);
        db.update("DELETE FROM serial_rule WHERE id=?",id);
        audit.record(a,null,"SERIAL_DELETE",code,"");
        return Map.of("deleted",1);
    }
}
