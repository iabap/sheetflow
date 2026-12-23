package com.sheetflow;

import com.fasterxml.jackson.databind.ObjectMapper;

record ModelLimits(int contextTokens,int outputTokens,int taskTokens,int timeoutSeconds,int maxRounds,
                   boolean autoContext,boolean retryTruncated,boolean staged) {
    private static final ObjectMapper JSON=new ObjectMapper();
    static final int MAX_REPLY_CHARS=131072*6;
    ModelLimits {
        if(contextTokens<4096||contextTokens>1_000_000||outputTokens<256||outputTokens>131072
                ||outputTokens>=contextTokens||taskTokens<outputTokens||taskTokens>1_000_000
                ||timeoutSeconds<15||timeoutSeconds>1800||maxRounds<1||maxRounds>60)
            throw new IllegalArgumentException("请检查模型预算，单次输出须小于上下文且不能超过任务预算");
    }
    static ModelLimits decode(String provider,String value){
        if(value==null){
            boolean local="OLLAMA".equals(provider);
            return new ModelLimits(local?16384:128000,local?4000:32768,1_000_000,1800,30,true,true,true);
        }
        try{return JSON.readValue(value,ModelLimits.class);}
        catch(java.io.IOException e){throw new IllegalArgumentException("模型预算配置无效",e);}
    }
    String encode(){
        try{return JSON.writeValueAsString(this);}
        catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
}
