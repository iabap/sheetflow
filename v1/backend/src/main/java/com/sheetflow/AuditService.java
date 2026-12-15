package com.sheetflow;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;

@org.springframework.stereotype.Service
record AuditService(JdbcTemplate db, SecurityConfig.SubjectAccess access) {
    // Callers supply only identifiers, enum values and counts, never request bodies or files.
    void record(Authentication actor,String subjectCode,String actionCode,String objectId,String detail){
        db.update("""
                INSERT INTO audit_event(actor,actor_name,subject_code,action_code,object_id,detail)
                VALUES(?,?,?,?,?,?)
                """,actor==null?"system":limit(access.username(actor),255),actor==null?"系统":limit(access.displayName(actor),80),
                subjectCode,actionCode,objectId==null?null:limit(objectId,80),limit(detail,500));
    }
    private static String limit(String value,int size){
        if(value==null)return "";
        return value.codePointCount(0,value.length())<=size?value:value.substring(0,value.offsetByCodePoints(0,size));
    }
}
