package com.company.confirmation;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@DependsOnDatabaseInitialization
class SecretBox {
    private static final String PREFIX="enc:v1:";
    private static final int IV_BYTES=12;
    private final SecureRandom random=new SecureRandom();
    private final SecretKeySpec key;
    private final JdbcTemplate db;

    SecretBox(@Value("${confirmation.secret-key:}") String configuredKey,
              @Value("${confirmation.data-root}") String root,JdbcTemplate db) throws IOException {
        this.db=db;
        String encoded=configuredKey.isBlank()?localKey(Path.of(root)):configuredKey;
        byte[] bytes;
        try{bytes=Base64.getDecoder().decode(encoded.strip());}
        catch(IllegalArgumentException e){throw new IllegalStateException("模型主密钥必须为 Base64 编码的 32 字节密钥");}
        if(bytes.length!=32)throw new IllegalStateException("模型主密钥必须为 Base64 编码的 32 字节密钥");
        key=new SecretKeySpec(bytes,"AES");
    }
    private String localKey(Path root)throws IOException{
        Files.createDirectories(root);
        Path file=root.resolve("master.key");
        if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS)){
            var temp=Files.createTempFile(root,".master-",".tmp");
            try{
                byte[] bytes=new byte[32];
                random.nextBytes(bytes);
                Files.write(temp,Base64.getEncoder().encode(bytes));
                // Publish the complete key without replacing a concurrent creator's key.
                try{Files.createLink(file,temp);}
                catch(FileAlreadyExistsException existing){throw existing;}
                catch(UnsupportedOperationException|FileSystemException unsupported){
                    // Some portable drives do not support hard links.
                    Files.move(temp,file);
                }
            }catch(FileAlreadyExistsException concurrent){
                // Read the winning key below.
            }finally{Files.deleteIfExists(temp);}
        }
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))throw new IOException("主密钥文件无效");
        try{Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"));}
        catch(UnsupportedOperationException|IOException ignored){}
        return Files.readString(file);
    }
    String encrypt(String plain){
        if(plain==null||plain.isBlank())return null;
        try{
            byte[] iv=new byte[IV_BYTES];
            random.nextBytes(iv);
            var cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,iv));
            byte[] encrypted=cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] result=Arrays.copyOf(iv,iv.length+encrypted.length);
            System.arraycopy(encrypted,0,result,iv.length,encrypted.length);
            return PREFIX+Base64.getEncoder().encodeToString(result);
        }catch(GeneralSecurityException e){throw new IllegalStateException("模型密钥加密失败",e);}
    }
    String decrypt(String stored){
        if(stored==null||stored.isBlank())return null;
        if(!stored.startsWith(PREFIX))return stored;
        try{
            byte[] data=Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            if(data.length<IV_BYTES+16)throw new IllegalArgumentException();
            var cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,data,0,IV_BYTES));
            return new String(cipher.doFinal(data,IV_BYTES,data.length-IV_BYTES),StandardCharsets.UTF_8);
        }catch(GeneralSecurityException|IllegalArgumentException e){throw new IllegalStateException("模型密钥解密失败，请检查主密钥");}
    }
    @PostConstruct
    void migrate(){
        record Legacy(long id,String value){}
        var rows=db.query("SELECT id,api_key FROM ai_model_config WHERE api_key IS NOT NULL",
                (r,i)->new Legacy(r.getLong(1),r.getString(2)));
        for(var row:rows)if(!row.value.startsWith(PREFIX))
            db.update("UPDATE ai_model_config SET api_key=? WHERE id=? AND api_key=?",encrypt(row.value),row.id,row.value);
    }
}
