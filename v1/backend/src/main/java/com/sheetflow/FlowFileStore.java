package com.sheetflow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sheetflow.excel.ParsedSource;
import com.sheetflow.excel.TabularReader;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.*;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.multipart.MultipartFile;

/** Immutable file handles scoped to one login, user and subject. No client-supplied paths. */
@Service
class FlowFileStore {
    record Owner(String session,String user,String code){}
    static final class Expired extends RuntimeException {
        final List<String> missing;
        Expired(List<String> missing){this.missing=List.copyOf(missing);}
    }
    private static final long MB=1024L*1024;
    private static final Duration IDLE=Duration.ofMinutes(30);
    private final Path root;
    private final HttpServletRequest request;
    private final ObjectMapper json;
    private final Map<String,Entry> active=new LinkedHashMap<>();
    private static final class Entry {
        final Owner owner;
        final String name,kind;
        final Path path;
        final long size;
        final ParsedSource parsed;
        Instant used=Instant.now();
        int readers;
        Entry(Owner owner,String kind,MultipartFile file,Path dir){
            this.owner=owner;this.kind=kind;name=file.getOriginalFilename();size=file.getSize();
            path=dir.resolve("original");
            parsed=kind.equals("source")?new ParsedSource(dir.resolve("rows"),size):null;
        }
    }
    private record Part(String field,Entry entry) implements MultipartFile {
        public String getName(){return field;}
        public String getOriginalFilename(){return entry.name;}
        public String getContentType(){return "application/octet-stream";}
        public boolean isEmpty(){return false;}
        public long getSize(){return entry.size;}
        public byte[] getBytes()throws IOException{return Files.readAllBytes(entry.path);}
        public InputStream getInputStream()throws IOException{return Files.newInputStream(entry.path);}
        public void transferTo(File dest)throws IOException{Files.copy(entry.path,dest.toPath(),StandardCopyOption.REPLACE_EXISTING);}
    }
    static ParsedSource parsed(MultipartFile file){return file instanceof Part p?p.entry.parsed:null;}

    FlowFileStore(@Value("${sheetflow.data-root}") String data,HttpServletRequest request,ObjectMapper json){
        root=Path.of(data).resolve("flow-uploads");this.request=request;this.json=json;
    }
    private Owner owner(String user,String code){return new Owner(request.getSession().getId(),user,code);}
    @PostConstruct void init()throws IOException{
        Files.createDirectories(root);
        try(var dirs=Files.list(root)){
            for(var dir:dirs.toList())if(dir.getFileName().toString().matches("[a-f0-9-]{36}"))
                FileSystemUtils.deleteRecursively(dir);
        }
    }
    @Scheduled(fixedDelay=60000) void clean()throws IOException{expire(Instant.now());}
    @PreDestroy void close()throws IOException{expire(Instant.MAX);}
    synchronized void expire(Instant now)throws IOException{
        var iter=active.values().iterator();
        while(iter.hasNext()){
            var e=iter.next();
            if(e.readers==0&&!e.used.plus(IDLE).isAfter(now)){
                FileSystemUtils.deleteRecursively(e.path.getParent());
                iter.remove();
            }
        }
    }

    static void validate(String kind,MultipartFile file){
        String name=file.getOriginalFilename();
        long size=file.getSize();
        if(name==null||name.isBlank()||name.length()>255||size<=0||size>50*MB)throw new IllegalArgumentException("文件无效或超过上限");
        switch(kind){
            case "source" -> TabularReader.validate(name,size);
            case "layout" -> {if(size>5*MB||!name.matches("(?i).+[.]xlsx"))throw new IllegalArgumentException("请选择不超过 5 MB 的 .xlsx 版式");}
            case "reference" -> {if(!name.matches("(?i).+[.]zip")&&!(size<=20*MB&&name.matches("(?i).+[.]xlsx")))
                throw new IllegalArgumentException("参考文件格式或大小无效");}
            default -> throw new IllegalArgumentException("文件用途无效");
        }
    }

    synchronized String store(String user,String code,String kind,MultipartFile file)throws IOException{
        validate(kind,file);
        long size=file.getSize();
        clean();
        long total=size,own=size;
        int count=1;
        for(var e:active.values()){
            total+=e.size;
            if(e.owner.user.equals(user)){own+=e.size;count++;}
        }
        if(own>400*MB||total>1024*MB||count>320||active.size()>=1024)
            throw new IllegalArgumentException("临时文件空间已满，请稍后重试");
        String id=UUID.randomUUID().toString();
        Path dir=Files.createDirectory(root.resolve(id));
        var entry=new Entry(owner(user,code),kind,file,dir);
        try(var input=file.getInputStream()){
            Files.copy(input,entry.path);
        }catch(IOException e){FileSystemUtils.deleteRecursively(dir);throw e;}
        active.put(id,entry);
        return id;
    }

    // Resolve the complete manifest before running any operation, including job submission.
    interface DraftLookup {MultipartFile file(String field,String kind,String key);}
    MultiValueMap<String,MultipartFile> resolve(String user,String code,MultiValueMap<String,MultipartFile> raw)throws IOException{
        return resolve(user,code,raw,null);
    }
    MultiValueMap<String,MultipartFile> resolve(String user,String code,MultiValueMap<String,MultipartFile> raw,
            java.util.function.Function<String,DraftLookup> lookup)throws IOException{
        String id=request.getParameter("draftSourceId");
        // Never hold the upload store monitor while checking ownership in the database.
        return resolveFiles(user,code,raw,id==null||lookup==null?null:lookup.apply(id));
    }
    private synchronized MultiValueMap<String,MultipartFile> resolveFiles(String user,String code,MultiValueMap<String,MultipartFile> raw,DraftLookup draft)throws IOException{
        String manifest=request.getParameter("uploadIds");
        if(manifest==null)return raw;
        if(manifest.length()>8192)throw new IllegalArgumentException("文件引用过多");
        Map<String,List<String>> ids;
        try{ids=json.readValue(manifest,new TypeReference<>(){});}
        catch(IOException e){throw new IllegalArgumentException("文件引用无效");}
        if(ids==null||ids.isEmpty()||ids.size()>18||!raw.isEmpty())throw new IllegalArgumentException("文件引用无效");
        var result=new LinkedMultiValueMap<String,MultipartFile>();
        var owner=owner(user,code);
        var pinned=new HashSet<Entry>();
        var missing=new ArrayList<String>();
        int count=0;
        for(var group:ids.entrySet()){
            String field=group.getKey();
            String kind=field.matches("source([0-9]|1[0-5])|file")?"source":field;
            if(group.getValue()==null||group.getValue().isEmpty())throw new IllegalArgumentException("文件引用无效");
            for(String id:group.getValue()){
                if(++count>66)throw new IllegalArgumentException("文件引用过多");
                if(draft!=null&&id!=null&&id.startsWith("draft:")){
                    result.add(field,draft.file(field,kind,id.substring(6)));
                    continue;
                }
                if(id==null||id.length()!=36)throw new IllegalArgumentException("文件引用无效");
                Entry entry=active.get(id);
                if(entry==null||!entry.owner.equals(owner)||!entry.kind.equals(kind)
                        ||!entry.used.plus(IDLE).isAfter(Instant.now())){
                    missing.add(id);
                    continue;
                }
                pinned.add(entry);
                result.add(field,new Part(field,entry));
            }
        }
        if(!missing.isEmpty())throw new Expired(missing);
        RequestContextHolder.currentRequestAttributes().registerDestructionCallback("flow-files-"+UUID.randomUUID(),
            ()->release(pinned),RequestAttributes.SCOPE_REQUEST);
        for(var e:pinned){e.readers++;e.used=Instant.now();}
        return result;
    }
    private synchronized void release(Set<Entry> entries){
        for(var e:entries){e.readers--;e.used=Instant.now();}
    }
}
