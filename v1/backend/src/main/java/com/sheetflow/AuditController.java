package com.sheetflow;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
class AuditController {
    private final JdbcTemplate db;
    private final SecurityConfig.SubjectAccess access;
    AuditController(JdbcTemplate db,SecurityConfig.SubjectAccess access){this.db=db;this.access=access;}

    record Event(long id,String actor,String actorName,String subjectCode,String actionCode,String objectId,String detail,Instant createdAt){}
    @GetMapping("/api/audit")
    Object list(Authentication actor,@RequestParam(defaultValue="") String action,@RequestParam(defaultValue="") String q,
                @RequestParam(defaultValue="") String from,@RequestParam(defaultValue="") String to,
                @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size){
        access.requireAdmin(actor);
        page=Math.max(0,page);
        size=Math.max(1,Math.min(size,100));
        var start=FlowRunService.date(from);
        var end=FlowRunService.date(to);
        if(start!=null&&end!=null&&start.isAfter(end))throw new IllegalArgumentException("开始日期不能晚于结束日期");
        var sql=new StringBuilder(" FROM audit_event WHERE 1=1");
        var args=new ArrayList<Object>();
        if(start!=null){sql.append(" AND created_at>=?");args.add(Timestamp.valueOf(start.atStartOfDay()));}
        if(end!=null){sql.append(" AND created_at<?");args.add(Timestamp.valueOf(end.plusDays(1).atStartOfDay()));}
        if(!action.isBlank()){sql.append(" AND action_code=?");args.add(action);}
        if(!q.isBlank()){
            sql.append(" AND (actor LIKE ? OR actor_name LIKE ? OR subject_code LIKE ? OR object_id LIKE ? OR detail LIKE ? OR action_code LIKE ?)");
            args.addAll(Collections.nCopies(6,"%"+q.strip()+"%"));
        }
        long total=db.queryForObject("SELECT COUNT(*)"+sql,Long.class,args.toArray());
        args.add(size);args.add((long)page*size);
        var items=db.query("SELECT *"+sql+" ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",(r,i)->
                new Event(r.getLong("id"),r.getString("actor"),r.getString("actor_name"),r.getString("subject_code"),
                        r.getString("action_code"),r.getString("object_id"),r.getString("detail"),r.getTimestamp("created_at").toInstant()),args.toArray());
        return Map.of("items",items,"total",total,"page",page,"size",size,"totalPages",(total+size-1)/size);
    }
}
