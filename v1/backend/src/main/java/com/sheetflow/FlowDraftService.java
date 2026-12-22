package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.sheetflow.excel.TabularReader;
import jakarta.annotation.PostConstruct;
import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.support.*;
import org.springframework.util.FileSystemUtils;
import org.springframework.util.MultiValueMap;
import org.springframework.web.multipart.MultipartFile;

@Service
class FlowDraftService {
    private final Path root;
    private final JdbcTemplate db;
    private final SecurityConfig.SubjectAccess access;
    private final ObjectMapper json;
    FlowDraftService(@Value("${sheetflow.data-root}") String dataRoot,JdbcTemplate db,SecurityConfig.SubjectAccess access,ObjectMapper mapper){
        root=Path.of(dataRoot).resolve("flow-drafts");
        this.db=db;
        this.access=access;
        json=mapper.copy().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }
    @PostConstruct void init()throws IOException{Files.createDirectories(root);}

    record Entry(String key,String name,long size){}
    record Manifest(List<List<Entry>> sources,Entry layout,Entry reference){
        Map<String,Entry> entries(){
            var result=new HashMap<String,Entry>();
            for(var group:sources)for(var e:group)result.put(e.key,e);
            if(layout!=null)result.put(layout.key,layout);
            if(reference!=null)result.put(reference.key,reference);
            return result;
        }
    }
    record Input(String title,Long baseTemplateId,int baseRevision,String choice,String visibility,String description,
                 String plan,String chat,boolean assistantOpen,String retainFiles){}
    record Draft(String id,String code,String title,Long baseTemplateId,int baseRevision,String choice,String visibility,
                 String description,JsonNode plan,JsonNode chat,Manifest files,boolean assistantOpen,Instant updatedAt){}
    record Item(String id,String title,Long baseTemplateId,int baseRevision,String choice,String visibility,String description,
                List<String> sourceNames,int fileCount,int stepCount,boolean hasLayout,boolean hasReference,boolean assistantOpen,Instant updatedAt){}
    record Saved(String id,Manifest files,Instant updatedAt){}
    record Download(Path path,String name){}
    private record Owner(long subject,String user){}
    private static void check(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
    static String uuid(String id){
        check(id!=null&&id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"),"草稿或文件编号无效");
        return id;
    }
    private Owner owner(Authentication actor,String code,boolean lock){
        access.requirePublisher(actor,code);
        var ids=db.queryForList("SELECT id FROM subject WHERE code=?"+(lock?" FOR UPDATE":""),Long.class,code);
        check(!ids.isEmpty(),"未找到该主体");
        return new Owner(ids.get(0),access.username(actor));
    }
    private JsonNode parse(String text){
        try{return json.readTree(text);}
        catch(IOException e){throw new IllegalArgumentException("草稿内容格式无效");}
    }
    private Manifest manifest(String text){
        try{return json.readValue(text,Manifest.class);}
        catch(IOException e){throw new IllegalStateException("草稿文件清单损坏",e);}
    }
    // MySQL may use a case-insensitive default collation, while OIDC identities are case-sensitive.
    private static final String OWNED=" FROM flow_draft WHERE subject_id=? AND owner_by=? AND CAST(owner_by AS BINARY(256))=CAST(? AS BINARY(256))";
    private static <T> T owned(List<T> rows){
        if(rows.isEmpty())throw new AccessDeniedException("无权访问该草稿");
        return rows.get(0);
    }
    List<Item> list(Authentication actor,String code){
        var owner=owner(actor,code,false);
        return db.query("""
                SELECT id,title,base_template_id,base_revision,choice,visibility,description,plan_json,files_json,assistant_open,updated_at
                """+OWNED+" ORDER BY updated_at DESC",(r,i)->{
            var plan=parse(r.getString("plan_json"));
            var files=manifest(r.getString("files_json"));
            var names=new ArrayList<String>();
            for(var source:plan.path("sources"))names.add(source.path("name").asText(""));
            return new Item(r.getString("id"),r.getString("title"),r.getObject("base_template_id",Long.class),
                    r.getInt("base_revision"),r.getString("choice"),r.getString("visibility"),r.getString("description"),
                    names,files.sources.stream().mapToInt(List::size).sum(),plan.path("steps").size(),
                    files.layout!=null,files.reference!=null,r.getBoolean("assistant_open"),r.getTimestamp("updated_at").toInstant());
        },owner.subject,owner.user,owner.user);
    }
    Draft get(Authentication actor,String code,String id){
        var owner=owner(actor,code,false);
        return owned(db.query("SELECT *"+OWNED+" AND id=?",(r,i)->new Draft(id,code,r.getString("title"),
                r.getObject("base_template_id",Long.class),r.getInt("base_revision"),r.getString("choice"),r.getString("visibility"),
                r.getString("description"),parse(r.getString("plan_json")),r.getString("chat_json")==null?null:parse(r.getString("chat_json")),
                manifest(r.getString("files_json")),r.getBoolean("assistant_open"),r.getTimestamp("updated_at").toInstant()),
                owner.subject,owner.user,owner.user,uuid(id)));
    }
    private Manifest files(Owner owner,String id,boolean lock){
        return owned(db.query("SELECT files_json"+OWNED+" AND id=?"+(lock?" FOR UPDATE":""),(r,i)->manifest(r.getString(1)),
                owner.subject,owner.user,owner.user,uuid(id)));
    }
    private record SavedPart(String field,Path path,Entry entry) implements MultipartFile {
        public String getName(){return field;}
        public String getOriginalFilename(){return entry.name;}
        public String getContentType(){return "application/octet-stream";}
        public boolean isEmpty(){return entry.size==0;}
        public long getSize(){return entry.size;}
        public byte[] getBytes()throws IOException{return Files.readAllBytes(path);}
        public InputStream getInputStream()throws IOException{return Files.newInputStream(path);}
        public void transferTo(File dest)throws IOException{Files.copy(path,dest.toPath(),StandardCopyOption.REPLACE_EXISTING);}
    }
    FlowFileStore.DraftLookup lookup(Authentication actor,String code,String id){
        var manifest=files(owner(actor,code,false),id,false);
        var entries=manifest.entries();
        return (field,kind,key)->{
            var entry=entries.get(uuid(key));
            check(entry!=null&&kind.equals(entry==manifest.layout?"layout":entry==manifest.reference?"reference":"source"),
                    "草稿文件已更换或用途不符，请重新打开草稿");
            return new SavedPart(field,root.resolve(id).resolve(key),entry);
        };
    }
    Download download(Authentication actor,String code,String id,String key){
        var entry=files(owner(actor,code,false),id,false).entries().get(uuid(key));
        check(entry!=null,"文件不属于该草稿");
        return new Download(root.resolve(id).resolve(key),entry.name.replaceAll("[\\p{Cc}\\p{Cf}<>:\"/\\\\|?*]","_"));
    }

    // Database rollback discards only newly staged files. Old files remain readable until commit.
    private void cleanup(List<Path> committed,List<Path> rolledBack){
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCompletion(int status){
                if(status==STATUS_UNKNOWN)return;
                for(var path:status==STATUS_COMMITTED?committed:rolledBack){
                    try{FileSystemUtils.deleteRecursively(path);}
                    catch(IOException ex){LoggerFactory.getLogger(FlowDraftService.class).warn("草稿文件清理失败 {}",path,ex);}
                }
            }
        });
    }
    @Transactional
    public void delete(Authentication actor,String code,String id){
        var owner=owner(actor,code,false);
        if(db.update("DELETE"+OWNED+" AND id=?",owner.subject,owner.user,owner.user,uuid(id))!=1)
            throw new AccessDeniedException("无权删除该草稿");
        cleanup(List.of(root.resolve(id)),List.of());
    }
    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public Saved save(Authentication actor,String code,String existing,Input input,MultiValueMap<String,MultipartFile> uploads)throws IOException{
        var owner=owner(actor,code,existing==null);
        String id=existing==null?UUID.randomUUID().toString():uuid(existing);
        var old=existing==null?new Manifest(List.of(),null,null):files(owner,id,true);
        if(existing==null)check(db.queryForObject("SELECT COUNT(*)"+OWNED,Integer.class,owner.subject,owner.user,owner.user)<20,"每个主体最多保存 20 份草稿");
        check(input.title.length()<=80&&input.description.length()<=400&&input.choice.length()<=32&&input.baseRevision>=0,"请核对草稿名称、简介和版本");
        check(Set.of("PRIVATE","RESTRICTED","SHARED").contains(input.visibility),"可见范围无效");
        check(input.plan.length()<=32000,"方案过长，请精简配置");
        var plan=parse(input.plan);
        check(plan.isObject()&&plan.path("sources").isArray()&&plan.path("sources").size()<=16
                &&plan.path("steps").isArray()&&plan.path("outputs").isArray(),"请核对方案结构，最多 16 个数据源");
        if(input.chat!=null)check(input.chat.length()<=262144&&parse(input.chat).isObject(),"对话格式无效或过长");
        check(input.retainFiles==null||input.retainFiles.length()<=32000,"草稿文件引用过多");
        var retain=input.retainFiles==null?json.createObjectNode():parse(input.retainFiles);
        check(retain.isObject()&&(!retain.has("sources")||retain.path("sources").isArray()),"文件引用无效");
        int groups=plan.path("sources").size();
        check(retain.path("sources").size()<=groups,"文件分组无效");
        var allowed=new HashSet<>(List.of("layout","reference"));
        for(int i=0;i<groups;i++)allowed.add("source"+i);
        check(allowed.containsAll(uploads.keySet()),"文件分组无效");
        retain.fieldNames().forEachRemaining(k->check(k.equals("sources")||allowed.contains(k),"文件引用无效"));
        var dir=Files.createDirectories(root.resolve(id));
        var obsolete=new ArrayList<Path>();
        var staged=new ArrayList<Path>();
        cleanup(obsolete,existing==null?List.of(dir):staged);
        var writer=new Writer(dir,old,uploads,staged);
        var sources=new ArrayList<List<Entry>>();
        for(int i=0;i<groups;i++){
            var field="source"+i;
            sources.add(writer.group(field,retain.has(field)?retain.get(field):retain.path("sources").path(i)));
        }
        var next=new Manifest(sources,writer.single("layout",retain.path("layout")),writer.single("reference",retain.path("reference")));
        var kept=next.entries();
        for(String key:old.entries().keySet())if(!kept.containsKey(key))obsolete.add(dir.resolve(uuid(key)));
        String sql=existing==null?"""
                INSERT INTO flow_draft(title,base_template_id,base_revision,choice,visibility,description,plan_json,chat_json,
                  files_json,assistant_open,subject_id,owner_by,id) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
                """:"""
                UPDATE flow_draft SET title=?,base_template_id=?,base_revision=?,choice=?,visibility=?,description=?,plan_json=?,
                  chat_json=?,files_json=?,assistant_open=?,updated_at=CURRENT_TIMESTAMP(6) WHERE subject_id=? AND owner_by=? AND id=?
                """;
        db.update(sql,input.title,input.baseTemplateId,input.baseRevision,input.choice,input.visibility,input.description,
                input.plan,input.chat,json.writeValueAsString(next),input.assistantOpen,owner.subject,owner.user,id);
        var updated=db.queryForObject("SELECT updated_at"+OWNED+" AND id=?",java.sql.Timestamp.class,owner.subject,owner.user,owner.user,id);
        return new Saved(id,next,updated.toInstant());
    }

    private static class Writer {
        final Path dir;
        final Manifest old;
        final Map<String,Entry> known;
        final MultiValueMap<String,MultipartFile> uploads;
        final List<Path> staged;
        int count;
        long bytes;
        Writer(Path dir,Manifest old,MultiValueMap<String,MultipartFile> uploads,List<Path> staged){
            this.dir=dir;this.old=old;known=old.entries();this.uploads=uploads;this.staged=staged;
        }
        Entry single(String field,JsonNode retained)throws IOException{
            check(uploads.getOrDefault(field,List.of()).size()<=1&&(!retained.isArray()||retained.size()<=1),"只允许一份版式或参考文件");
            var entries=group(field,retained);
            check(entries.size()<=1,"只允许一份版式或参考文件");
            return entries.isEmpty()?null:entries.get(0);
        }
        // Null slots interleave new uploads with retained keys without changing source row order.
        List<Entry> group(String field,JsonNode retained)throws IOException{
            boolean source=field.startsWith("source");
            var result=new ArrayList<Entry>();
            var pending=uploads.getOrDefault(field,List.of()).iterator();
            if(!retained.isMissingNode()&&!retained.isNull()){
                check(!source||retained.isArray(),"数据源文件引用无效");
                Iterable<JsonNode> slots=retained.isArray()?retained:List.of(retained);
                for(var slot:slots){
                    if(slot.isNull()){
                        check(pending.hasNext(),"缺少新上传的文件");
                        result.add(write(source?"source":field,pending.next()));
                    }else{
                        var entry=known.get(uuid(slot.isObject()?slot.path("key").asText():slot.asText()));
                        check(entry!=null&&(source?entry!=old.layout&&entry!=old.reference:
                                entry==("layout".equals(field)?old.layout:old.reference)),"草稿文件引用无效");
                        if(source)countSource(entry.size);
                        result.add(entry);
                    }
                }
            }
            while(pending.hasNext())result.add(write(source?"source":field,pending.next()));
            return result;
        }
        void countSource(long size){
            bytes+=size;
            check(++count<=TabularReader.MAX_FILES&&bytes<=TabularReader.MAX_BATCH_BYTES,"最多 64 份源文件，合计最多 100 MB");
        }
        Entry write(String kind,MultipartFile file)throws IOException{
            FlowFileStore.validate(kind,file);
            if("source".equals(kind))countSource(file.getSize());
            String key=UUID.randomUUID().toString();
            Path path=dir.resolve(key);
            staged.add(path);
            try(var in=file.getInputStream()){Files.copy(in,path);}
            return new Entry(key,file.getOriginalFilename(),file.getSize());
        }
    }
}
