package com.sheetflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.multipart.MultipartFile;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class TrialAuditApiTest {
    @Test void trialAddsLocalEvidenceWithoutChangingThePreviewContract()throws Exception{
        var json=new ObjectMapper();
        var access=mock(SecurityConfig.SubjectAccess.class);
        var actor=new UsernamePasswordAuthenticationToken("publisher",null);
        var assistant=mock(FlowAssistant.class);
        var api=new FlowController(access,null,json,assistant,null,null,null,null);
        var files=new LinkedMultiValueMap<String,MultipartFile>();
        files.add("source0",new MockMultipartFile("source0","source.csv","text/csv",
                "组,金额\n甲,0.03\n甲,1.01\n乙,2.05\n".getBytes(StandardCharsets.UTF_8)));
        String plan="""
                {"sources":[{"name":"订单","header":1}],"steps":[{"name":"小组统计","input":"订单","op":"group",
                "keys":["组"],"metrics":[{"fn":"sum","field":"金额","as":"总额"}]}],
                "outputs":[{"sheet":"结果","input":"小组统计","columns":[]}],
                "split":{"input":"小组统计","field":"组"}}
                """;
        var body=json.valueToTree(api.trial(actor,"DEMO",plan,1,files));
        assertThat(body.at("/report/fileCount").asInt()).isEqualTo(2);
        assertThat(body.at("/report/detailRows").asInt()).isEqualTo(2);
        assertThat(body.at("/report/checks/0/before").asText()).isEqualTo("3.09");
        assertThat(body.at("/outputs/0/count").asInt()).isOne();
        assertThat(body.at("/files/1/key").asText()).isEqualTo("乙");
        assertThat(body.path("stages").size()).isEqualTo(2);
        assertThat(body.hasNonNull("workbook")).isTrue();
        assertThat(body.has("trial")).isFalse();
        var error=json.valueToTree(api.trial(actor,"DEMO",plan,99,files));
        assertThat(error.hasNonNull("error")).isTrue();
        assertThat(error.at("/report/status").asText()).isEqualTo("ERROR");
        verify(access,times(2)).requirePublisher(actor,"DEMO");
        verifyNoInteractions(assistant);
    }
}
