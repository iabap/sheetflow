package com.company.confirmation;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.IntStream;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class SerialService {
    private final JdbcTemplate db;
    SerialService(JdbcTemplate db){this.db=db;}
    record Rule(long id,String code,String name,String prefix,String dateFormat,String separator,
                long rangeStart,long rangeEnd,long currentValue,int padWidth,String resetCycle,String lastPeriod){}
    record Summary(@JsonUnwrapped Rule rule,String nextPreview,long remaining,long usedInRange){}
    static final RowMapper<Rule> READ=(r,i)->new Rule(r.getLong("id"),r.getString("code"),r.getString("name"),
            r.getString("prefix"),r.getString("date_format"),r.getString("separator"),r.getLong("range_start"),
            r.getLong("range_end"),r.getLong("current_value"),r.getInt("pad_width"),r.getString("reset_cycle"),r.getString("last_period"));

    static String period(String cycle,LocalDate date){
        return switch(cycle){
            case "NEVER","NONE" -> "";
            case "YEARLY","YYYY" -> date.format(DateTimeFormatter.ofPattern("uuuu"));
            case "MONTHLY","YYYYMM" -> date.format(DateTimeFormatter.ofPattern("uuuuMM"));
            case "DAILY","YYYYMMDD" -> date.format(DateTimeFormatter.BASIC_ISO_DATE);
            default -> throw new IllegalArgumentException("无效日期格式或重置周期");
        };
    }
    static String format(Rule rule,long value,LocalDate date){
        var parts=new StringJoiner(rule.separator);
        if(!rule.prefix.isEmpty())parts.add(rule.prefix);
        String segment=period(rule.dateFormat,date);
        if(!segment.isEmpty())parts.add(segment);
        return parts.add(String.format(Locale.ROOT,"%0"+rule.padWidth+"d",value)).toString();
    }
    static long previous(Rule r,LocalDate date){
        return period(r.resetCycle,date).equals(r.lastPeriod)?Math.max(r.currentValue,r.rangeStart-1):r.rangeStart-1;
    }
    static Summary summary(Rule r,LocalDate date){
        long previous=previous(r,date),remaining=r.rangeEnd-previous;
        return new Summary(r,remaining==0?null:format(r,previous+1,date),remaining,previous-(r.rangeStart-1));
    }
    List<String> preview(String code,int count){return numbers(code,count,false);}
    @Transactional public List<String> allocate(String code,int count){return numbers(code,count,true);}
    private List<String> numbers(String code,int count,boolean consume){
        if(count<1)throw new IllegalArgumentException("取号数量必须为正数");
        var rule=db.query("SELECT * FROM serial_rule WHERE code=?"+(consume?" FOR UPDATE":""),READ,code)
                .stream().findFirst().orElseThrow(()->new IllegalArgumentException("流水号规则不存在，请重新选择"));
        var today=LocalDate.now();
        long previous=previous(rule,today),remaining=rule.rangeEnd-previous;
        if(count>remaining)throw new IllegalArgumentException("流水号规则「"+rule.name+"」号段不足（剩余 "+remaining+" 个，本次需要 "+count+" 个），请扩大截止号或切换规则");
        if(consume)db.update("UPDATE serial_rule SET current_value=?,last_period=? WHERE id=?",previous+count,period(rule.resetCycle,today),rule.id);
        return IntStream.rangeClosed(1,count).mapToObj(i->format(rule,previous+i,today)).toList();
    }
}
