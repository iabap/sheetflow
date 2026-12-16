package com.sheetflow;

import com.fasterxml.jackson.databind.*;
import com.sheetflow.excel.FlowDataInspector.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelMaskTest {
    private final ObjectMapper json=new ObjectMapper();

    private String outbound(ModelMask mask,String content)throws Exception{
        var payload=new HashMap<String,Object>();
        payload.put("messages",List.of(Map.of("role","user","content",content)));
        mask.protect(json,payload);
        return json.valueToTree(payload).at("/messages/0/content").asText();
    }

    @Test void literalAliasesAreStableOnlyWithinOneTurn()throws Exception{
        var terms=List.of("华东","华东区","A.*","\\$","未使用的词");
        var first=new ModelMask(terms);
        var second=new ModelMask(terms);
        String input="华东区 华东 华东区 A.* a.* \\$";
        var text=outbound(first,input);
        var parts=text.split(" ");
        assertEquals(6,parts.length);
        assertEquals(parts[0],parts[2]);
        assertNotEquals(parts[0],parts[1]);
        assertFalse(text.contains("华东")||text.contains("区")||text.contains("A.*")||text.contains("\\$"));
        assertEquals("a.*",parts[4]);
        assertEquals(text,outbound(first,input));
        assertNotEquals(text,outbound(second,input));
        assertEquals(text,second.restore(text));
        assertEquals(input,json.readTree(first.restore(json.writeValueAsString(text))).asText());
    }
    @Test void numericIdentifiersInAConfigAreHiddenEvenWithoutQuotes()throws Exception{
        var mask=new ModelMask(List.of("1122010020"));
        var text=outbound(mask,"{\"code\":1122010020,\"filter\":\"1122010020\",\"rows\":10}");
        assertFalse(text.contains("1122010020"));
        var masked=json.readTree(text);
        assertEquals(masked.get("filter"),masked.get("code"));
        assertEquals(10,masked.get("rows").intValue());
        assertEquals("1122010020",json.readTree(mask.restore(text)).get("code").textValue());
    }
    @Test void unreadableSettingsStopTheAssistantAndLeaveDiagnosisLocal()throws Exception{
        var settings=new MaskingSettings(null,null,json){
            @Override List<String> terms(String account){
                assertEquals("local:example",account);
                throw new IllegalStateException("私密输入");
            }
        };
        var client=new ModelClient(json){
            @Override Optional<Model> enabled(Long id){return Optional.of(active(1,"example"));}
            @Override String chat(Model m,List<Map<String,String>> messages,boolean test){
                throw new AssertionError("Unexpected model call");
            }
        };
        var assistant=new FlowAssistant(json,client,"example",null,settings);
        var events=new StringBuilder();
        assistant.stream(json.createObjectNode(),null,"local:example",events::append);
        assertTrue(events.toString().contains("无法完成脱敏"));
        assertFalse(events.toString().contains("私密输入"));
        var local=new Report("PASS","本地体检",List.of(),false,"","");
        var summary=new Summary("PASS",List.of(),List.of(),1,List.of());
        assertSame(local,assistant.diagnose(new Inspection(local,summary),1L,"local:example"));
    }
}
