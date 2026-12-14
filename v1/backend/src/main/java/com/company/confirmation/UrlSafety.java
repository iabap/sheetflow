package com.company.confirmation;

import java.net.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class UrlSafety {
    private final boolean allowPrivate;
    UrlSafety(@Value("${confirmation.model.allow-private-network:false}") boolean allowPrivate){
        this.allowPrivate=allowPrivate;
    }
    String base(String provider,String value){
        String url=Objects.toString(value,"").strip().replaceFirst("/+$","");
        if(url.length()>512)throw invalid();
        check(provider,url);
        return url;
    }
    private IllegalArgumentException invalid(){
        return new IllegalArgumentException("请填写有效的 HTTP 或 HTTPS 地址，不要在地址中填写凭据或查询参数");
    }
    URI check(String provider,String url){
        try{
            var uri=new URI(url);
            if(uri.getHost()==null||uri.getUserInfo()!=null||uri.getQuery()!=null||uri.getFragment()!=null
                    ||uri.getPort()>65535||!Set.of("http","https").contains(Objects.toString(uri.getScheme(),"")))throw invalid();
            for(var address:InetAddress.getAllByName(uri.getHost())){
                byte[] bytes=address.getAddress();
                boolean carrier=bytes.length==4&&bytes[0]==100&&(bytes[1]&0xc0)==64;
                boolean ula=bytes.length==16&&(bytes[0]&0xfe)==0xfc;
                if(address.isLinkLocalAddress()||carrier)
                    throw new IllegalArgumentException("禁止访问云元数据或链路本地地址");
                if(address.isAnyLocalAddress()||address.isMulticastAddress()||
                        (!allowPrivate&&(ula||address.isSiteLocalAddress()||
                                (address.isLoopbackAddress()&&!"OLLAMA".equals(provider)))))
                    throw new IllegalArgumentException("禁止访问内网或元数据地址，如需连接企业私有模型请联系管理员开启内网访问");
            }
            return uri;
        }catch(URISyntaxException e){throw invalid();}
        catch(UnknownHostException e){throw new IllegalArgumentException("无法解析模型地址，请检查主机名");}
    }
}
