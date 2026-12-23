package com.sheetflow;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Shared by every phase and model variant of one assistant task. */
final class TokenBudget {
    final ModelLimits limits;
    final long deadline;
    private long used;
    private long budget;
    synchronized void resume(JsonNode previous,boolean extend){
        if(!previous.has("used"))return;
        used=previous.path("used").asLong();
        calls=previous.path("calls").asInt();
        estimated=previous.path("estimated").asBoolean();
        budget=previous.path("budget").asLong(limits.taskTokens());
        if(extend)budget+=limits.taskTokens();
    }
    private int calls,outputCap;
    private boolean estimated;
    private int applied;
    private java.util.Queue<String> pending;
    private final java.util.List<String> additions=new java.util.ArrayList<>();
    synchronized void attach(java.util.Queue<String> queue){pending=queue;}
    synchronized String additions(){
        if(pending!=null){
            String text;
            while((text=pending.poll())!=null){
                additions.add(text);
                applied++;
                if(additions.size()>8)additions.remove(0);
            }
        }
        return String.join("\n",additions);
    }

    TokenBudget(ModelLimits limits){
        this.limits=limits;
        budget=limits.taskTokens();
        deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(limits.timeoutSeconds());
        outputCap=limits.outputTokens();
    }
    static int estimate(String text){
        return (text.getBytes(StandardCharsets.UTF_8).length+2)/3;
    }
    synchronized int allowance(int input)throws IOException{
        long left=budget-used-input;
        int room=limits.contextTokens()-input;
        if(left<1)throw new IOException("token_budget");
        if(room<1||(!limits.autoContext()&&room<outputCap))throw new IOException("context_limit");
        return (int)Math.min(left,Math.min(room,outputCap));
    }
    synchronized void reduce(int rejected)throws IOException{
        if(rejected<=1024)throw new IOException("context_limit");
        outputCap=Math.max(1024,rejected/2);
    }
    synchronized void record(JsonNode data,int input){
        var usage=data.path("usage");
        long total=usage.path("total_tokens").asLong();
        if(total<=0){
            long prompt=usage.path("prompt_tokens").asLong(data.path("prompt_eval_count").asLong(-1));
            long reply=usage.path("completion_tokens").asLong(data.path("eval_count").asLong(-1));
            if(prompt<0||reply<0)estimated=true;
            total=(prompt<0?input:prompt)+(reply<0?estimate(data.toString()):reply);
        }
        used+=total;
        calls++;
    }
    synchronized Map<String,Object> snapshot(){
        return Map.of("notesApplied",applied,"used",used,"budget",budget,"remaining",Math.max(0,budget-used),
                "estimated",estimated,"calls",calls,"outputCap",outputCap);
    }
}
