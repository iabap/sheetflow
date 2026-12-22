package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import jakarta.servlet.http.HttpServletRequest;
import java.io.*;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import static com.sheetflow.McpProtocol.check;

/** Stateless Streamable HTTP. One JSON response per request, no server-initiated stream. */
@RestController
@RequestMapping("/api/mcp/rpc")
class RemoteMcpController {
    private static final List<String> VERSIONS=List.of("2025-11-25","2025-06-18","2025-03-26","2024-11-05");
    private static final int MAX_BODY=4*1024*1024;
    private final McpController api;
    private final FlowDraftService drafts;
    private final ObjectMapper json;
    private final Map<String,Tool> tools=new LinkedHashMap<>();
    record Tool(String name,String description,Map<String,Object> inputSchema){}
    private void tool(String name,String description,String required,String optional){
        var properties=new LinkedHashMap<String,Object>();
        for(String key:(required+" "+optional).trim().split(" +")){
            if(key.isEmpty())continue;
            Object schema=switch(key){
                case "id","header","startRow","rowCount","previewIndex","sheetIndex","sourceIndex","fileIndex" ->
                    Map.of("type","integer","minimum",Set.of("id","header","startRow","rowCount").contains(key)?1:0);
                case "preview" -> Map.of("type","string","enum",List.of("none","selectedSheet","full"));
                case "rowLimit" -> Map.of("type","integer","minimum",1,"maximum",100);
                case "validate","compare","includeGrid" -> Map.of("type","boolean");
                case "copyFromDraftId" -> Map.of("type","string","description","另存新草稿，复制本人同主体草稿的文件，不能与 draftId 同传");
                case "plan" -> Map.of("type","object","description","完整方案或 {baseRef:上次 planRef,patch:可选修改列表}");
                case "file","layoutFile","referenceFile" -> FILE;
                case "sourceFiles" -> Map.of("type","array","maxItems",16,"items",Map.of("type","array","items",FILE));
                case "visibility" -> Map.of("type","string","enum",List.of("PRIVATE","SHARED","RESTRICTED"));
                default -> Map.of("type","string","minLength",1);
            };
            properties.put(key,schema);
        }
        String full="sheetflow_"+name;
        tools.put(full,new Tool(full,description,Map.of("type","object","properties",properties,
                "required",required.isEmpty()?List.of():List.of(required.split(" ")),"additionalProperties",false)));
    }
    private static final Map<String,Object> FILE=Map.of("type","object","description","小文件对象，整个请求最多 4 MiB。大文件请使用网页草稿",
            "properties",Map.of("name",Map.of("type","string"),"base64",Map.of("type","string")),
            "required",List.of("name","base64"),"additionalProperties",false);
    RemoteMcpController(McpController api,FlowDraftService drafts,ObjectMapper mapper){
        this.api=api;this.drafts=drafts;
        json=mapper.copy().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        tool("get_schema","查询可用主体、算子、规则协议和示例","","");
        tool("list_templates","查询可见模板","code","");
        tool("get_template","读取模板方案","code id","");
        tool("list_drafts","查询本人草稿及数据源顺序","code","");
        tool("get_draft","读取本人草稿的方案、planRef 和文件清单","code draftId","");
        tool("inspect_source","读取 file 或本人 draftId 中的源表，sourceIndex 和 fileIndex 从 0 开始","code",
                "file draftId sourceIndex fileIndex sheetIndex header includeGrid startRow rowCount");
        tool("inspect_layout","解析 xlsx 版式，传 file 或本人 draftId","code","file draftId");
        String files="draftId sourceFiles layoutFile";
        tool("analyze_regions","识别版式候选明细区、小计、合计和可疑公式，传 file 或 draftId","code","file draftId");
        tool("render_preview","按实际导出逻辑渲染一个工作簿，返回前 100 行","code plan",files+" previewIndex");
        tool("validate_formulas","重算成品公式，检查引用和简单合计范围，非完整业务审计","code plan",files+" previewIndex");
        tool("compare_reference","与单份历史 xlsx 的缓存值逐格对比，返回前 100 处差异及总数","code plan",files+" previewIndex referenceFile");
        tool("export_sample","导出一份样本 xlsx 的 base64，最多 2 MiB，不占用正式流水号","code plan",files+" previewIndex");
        tool("dry_run","推荐 preview=none 精简试算。selectedSheet 需 sheet。validate=true 同时检查公式，compare=true 比较草稿参考文件。返回 planRef 和命名问题 namingIssues","code plan",files+" previewIndex preview sheet rowLimit validate compare referenceFile");
        tool("sync_draft","保存个人草稿。先修正 namingIssues，使用中文业务名并更新引用。draftId 更新原稿，copyFromDraftId 复制文件另存，无需重传。核对 verified 并返回 url",
                "code title plan",files+" description visibility referenceFile copyFromDraftId");
    }

    @GetMapping
    ResponseEntity<Void> noStream(){return ResponseEntity.status(405).header("Allow","POST").build();}

    private ResponseEntity<?> error(JsonNode id,int code,String message){
        return ResponseEntity.ok(Map.of("jsonrpc","2.0","id",id==null?json.nullNode():id,
                "error",Map.of("code",code,"message",message)));
    }
    @PostMapping(consumes="application/json",produces="application/json")
    ResponseEntity<?> rpc(Authentication actor,HttpServletRequest request)throws IOException{
        String version=request.getHeader("MCP-Protocol-Version");
        if(version!=null&&!VERSIONS.contains(version))return ResponseEntity.badRequest().build();
        byte[] bytes=request.getInputStream().readNBytes(MAX_BODY+1);
        if(bytes.length>MAX_BODY)return ResponseEntity.status(413).build();
        JsonNode msg;
        try{msg=json.readTree(bytes);}catch(IOException e){return error(null,-32700,"Parse error");}
        var id=msg.get("id");
        if(!"2.0".equals(msg.path("jsonrpc").asText())||!msg.path("method").isTextual()
                ||id!=null&&!id.isTextual()&&!id.isIntegralNumber())return error(null,-32600,"Invalid request");
        if(id==null)return ResponseEntity.accepted().build();
        var params=msg.path("params");
        if(msg.has("params")&&!params.isObject())return error(id,-32602,"Invalid params");
        Object result;
        switch(msg.get("method").asText()){
            case "initialize" -> {
                String v=params.path("protocolVersion").asText();
                result=Map.of("protocolVersion",VERSIONS.contains(v)?v:VERSIONS.get(0),
                    "capabilities",Map.of("tools",Map.of()),"serverInfo",Map.of("name","sheetflow","version","1.1.0"),
                    "instructions","先获取 schema。远程文件使用本人 draftId 或小文件对象，不接受本机路径。制单按用户授权同步个人草稿，只分析时不写入。用中文业务名，先修正试算返回的 namingIssues。");
            }
            case "ping" -> result=Map.of();
            case "tools/list" -> result=Map.of("tools",tools.values());
            case "tools/call" -> {
                var spec=tools.get(params.path("name").asText());
                var args=params.has("arguments")?params.get("arguments"):json.createObjectNode();
                if(spec==null||!valid(spec,args))return error(id,-32602,"请按 tools/list 中的工具名称和参数类型调用");
                try{
                    var data=invoke(actor,spec.name(),args,request);
                    result=content(json.writeValueAsString(data),false);
                }catch(IllegalArgumentException e){result=content(Objects.toString(e.getMessage(),"参数错误"),true);}
                catch(AccessDeniedException e){result=content("没有该主体或草稿的访问权限",true);}
                catch(IOException e){result=content("无法读取文件或处理方案",true);}
            }
            default -> {return error(id,-32601,"Method not found");}
        }
        return ResponseEntity.ok(Map.of("jsonrpc","2.0","id",id,"result",result));
    }
    private static Object content(String text,boolean error){
        return Map.of("isError",error,"content",List.of(Map.of("type","text","text",text)));
    }
    private static boolean valid(Tool tool,JsonNode args){
        if(!args.isObject())return false;
        for(var field:(List<?>)tool.inputSchema.get("required"))if(!args.has(field.toString()))return false;
        var properties=(Map<?,?>)tool.inputSchema.get("properties");
        for(var it=args.fields();it.hasNext();){
            var field=it.next();
            var schema=(Map<?,?>)properties.get(field.getKey());
            if(schema==null)return false;
            var value=field.getValue();
            boolean ok=switch(schema.get("type").toString()){
                case "integer" -> value.isIntegralNumber()&&value.canConvertToInt()&&value.intValue()>=(int)schema.get("minimum");
                case "boolean" -> value.isBoolean();
                case "array" -> value.isArray()&&value.size()<=16;
                case "object" -> value.isObject();
                default -> value.isTextual()&&!value.asText().isBlank();
            };
            if(!ok)return false;
        }
        return true;
    }

    private record Inline(String field,String name,byte[] data) implements MultipartFile {
        public String getName(){return field;}
        public String getOriginalFilename(){return name;}
        public String getContentType(){return "application/octet-stream";}
        public boolean isEmpty(){return data.length==0;}
        public long getSize(){return data.length;}
        public byte[] getBytes(){return data;}
        public InputStream getInputStream(){return new ByteArrayInputStream(data);}
        public void transferTo(File dest)throws IOException{java.nio.file.Files.write(dest.toPath(),data);}
    }
    private static MultipartFile inline(String field,JsonNode file){
        var name=file.path("name").asText("");
        check(file.size()==2&&file.path("name").isTextual()&&!name.isBlank()&&name.length()<=255
                &&!name.contains("/")&&!name.contains("\\")&&file.path("base64").isTextual(),"请传文件名和 base64 内容，不能传路径");
        byte[] data;
        try{data=Base64.getDecoder().decode(file.get("base64").asText());}
        catch(IllegalArgumentException e){throw new IllegalArgumentException("文件 base64 无效");}
        check(data.length>0,"文件为空");
        return new Inline(field,name,data);
    }
    private MultipartFile inspectFile(Authentication actor,String code,JsonNode args,boolean layout){
        check(args.has("file")!=args.has("draftId"),"请选择 file 或 draftId 其中之一");
        if(args.has("file"))return inline(layout?"layout":"file",args.get("file"));
        var draft=drafts.get(actor,code,args.get("draftId").asText());
        var lookup=drafts.lookup(actor,code,draft.id());
        if(layout){
            check(draft.files().layout()!=null,"草稿没有版式");
            return lookup.file("layout","layout",draft.files().layout().key());
        }
        int i=args.path("sourceIndex").asInt(),j=args.path("fileIndex").asInt();
        var groups=draft.files().sources();
        check(i<groups.size()&&j<groups.get(i).size(),"草稿中没有对应的源文件");
        return lookup.file("source"+i,"source",groups.get(i).get(j).key());
    }
    private Object invoke(Authentication actor,String name,JsonNode a,HttpServletRequest request)throws IOException{
        String code=a.path("code").asText(),id=a.path("draftId").asText(null);
        switch(name){
            case "sheetflow_get_schema":return api.schema(actor);
            case "sheetflow_list_templates":return api.templates(actor,code);
            case "sheetflow_get_template":return api.template(actor,code,a.get("id").longValue());
            case "sheetflow_list_drafts":return drafts.list(actor,code);
            case "sheetflow_get_draft":{
                var draft=drafts.get(actor,code,id);
                return Map.of("draftId",id,"title",draft.title(),"plan",draft.plan(),"planRef",api.rememberDraft(actor,code,draft.plan()),"files",draft.files(),"visibility",draft.visibility());
            }
            case "sheetflow_inspect_source":return api.inspect(actor,code,inspectFile(actor,code,a,false),
                    a.has("sheetIndex")?a.get("sheetIndex").asInt():null,a.has("header")?a.get("header").asInt():null,
                    a.path("includeGrid").asBoolean(),a.path("startRow").asInt(1),a.path("rowCount").asInt(15));
            case "sheetflow_analyze_regions":return api.regions(actor,code,inspectFile(actor,code,a,true));
            case "sheetflow_inspect_layout":return api.layout(actor,code,inspectFile(actor,code,a,true));
        }
        var parts=new LinkedMultiValueMap<String,MultipartFile>();
        var plan=a.get("plan");
        if(plan.has("baseRef"))plan=json.readTree(api.resolve(actor,code,plan.toString()));
        int count=plan.path("sources").size();
        check(count>0&&count<=16&&a.path("sourceFiles").size()<=count,"请核对数据源数量");
        int i=0,total=0;
        for(var group:a.path("sourceFiles")){
            check(group.isArray(),"sourceFiles 须按来源分组");
            for(var file:group){
                check(++total<=64,"源文件最多 64 份");
                parts.add("source"+i,inline("source"+i,file));
            }
            i++;
        }
        if(a.has("layoutFile"))parts.add("layout",inline("layout",a.get("layoutFile")));
        if(a.has("referenceFile"))parts.add("reference",inline("reference",a.get("referenceFile")));
        if(!name.equals("sheetflow_sync_draft")&&!name.equals("sheetflow_dry_run")){
            if(id!=null){
                var draft=drafts.get(actor,code,id);
                api.retain(actor,draft,count,parts);
                var ref=draft.files().reference();
                if(name.equals("sheetflow_compare_reference")&&!parts.containsKey("reference")&&ref!=null)
                    parts.add("reference",drafts.lookup(actor,code,id).file("reference","reference",ref.key()));
            }
            return api.review(actor,code,plan.toString(),name.substring("sheetflow_".length()),a.path("previewIndex").asInt(),parts);
        }
        if(name.equals("sheetflow_dry_run")){
            if(id!=null){
                var draft=drafts.get(actor,code,id);
                api.retain(actor,draft,count,parts);
                var ref=draft.files().reference();
                if(a.path("compare").asBoolean()&&!parts.containsKey("reference")&&ref!=null)
                    parts.add("reference",drafts.lookup(actor,code,id).file("reference","reference",ref.key()));
            }
            check(!a.path("compare").asBoolean()||parts.containsKey("reference"),"需要参考成品 xlsx");
            return api.dryRun(actor,code,plan.toString(),a.path("previewIndex").asInt(),a.path("preview").asText("full"),
                    a.path("sheet").asText(null),a.path("rowLimit").asInt(100),a.path("validate").asBoolean(),parts);
        }
        check(name.equals("sheetflow_sync_draft"),"未知工具");
        if(a.has("copyFromDraftId")){
            check(id==null,"更新和另存不能同时指定");
            var from=drafts.get(actor,code,a.get("copyFromDraftId").asText());
            check(from.files().sources().size()==count,"另存时请保持数据源分组顺序和数量");
            // The normal save path writes independent file keys under the new draft.
            api.retain(actor,from,count,parts);
            for(int n=0;n<count;n++)check(parts.containsKey("source"+n),"另存前请补齐每个数据源的文件");
            var reference=from.files().reference();
            if(reference!=null&&!parts.containsKey("reference"))
                parts.add("reference",drafts.lookup(actor,code,from.id()).file("reference","reference",reference.key()));
        }
        var old=id==null?null:drafts.get(actor,code,id);
        check(old==null||old.files().sources().size()<=count,"减少数据源请新建草稿，避免丢失原文件");
        var saved=api.sync(actor,code,a.get("title").asText(),a.path("description").asText(old==null?"":old.description()),
                plan.toString(),id,a.path("visibility").asText(old==null?"PRIVATE":old.visibility()),true,true,parts);
        var result=json.valueToTree(saved);
        var origin=org.springframework.web.servlet.support.ServletUriComponentsBuilder.fromRequestUri(request).replacePath(null).build().toUriString();
        ((com.fasterxml.jackson.databind.node.ObjectNode)result).put("url",origin+result.get("url").asText());
        return result;
    }
}
