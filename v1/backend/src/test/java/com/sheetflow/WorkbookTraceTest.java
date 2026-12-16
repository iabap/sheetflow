package com.sheetflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sheetflow.excel.FlowBatch.Split;
import com.sheetflow.excel.FlowEngine.*;
import com.sheetflow.excel.FlowLayout;
import com.sheetflow.excel.FlowLayout.Binding;
import com.sheetflow.excel.WorkbookView;
import com.sheetflow.excel.WorkbookView.Trace;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.multipart.MultipartFile;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class WorkbookTraceTest {
    private static final Source orders=new Source("订单","",1),payments=new Source("回款","",1);
    private static final Output output=new Output("结果","订单",List.of(new Column("金额","订单金额",null)));
    private static final String csv="组,项目,金额\n甲,同一项目,10\n乙,另一项目,20\n甲,同一项目,10\n";
    private static byte[] template()throws Exception{
        try(var book=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=book.createSheet("表");
            sheet.createRow(0).createCell(0).setCellValue("客户");
            sheet.createRow(9).createCell(0).setCellValue("期末");
            book.write(out);
            return out.toByteArray();
        }
    }

    private static WorkbookView trial(Plan plan,int index,String... sources)throws Exception{
        var json=new ObjectMapper();
        var files=new LinkedMultiValueMap<String,MultipartFile>();
        for(int i=0;i<sources.length;i++)files.add("source"+i,new MockMultipartFile("source"+i,
                "source.csv","text/csv",sources[i].getBytes(StandardCharsets.UTF_8)));
        if(!plan.bindings().isEmpty())files.add("layout",new MockMultipartFile("layout","template.xlsx",null,template()));
        var access=mock(SecurityConfig.SubjectAccess.class);
        var actor=new UsernamePasswordAuthenticationToken("publisher",null);
        var api=new FlowController(access,null,json,null,null,null,null,null);
        var body=json.valueToTree(api.trial(actor,"DEMO",json.writeValueAsString(plan),index,files));
        verify(access).requirePublisher(actor,"DEMO");
        assertThat(body.path("error").isNull()).as(body.path("error").asText()).isTrue();
        assertThat(body.at("/workbook/traces").toString()).doesNotContain("同一项目","另一项目","source.csv");
        return json.treeToValue(body.path("workbook"),WorkbookView.class);
    }

    @Test void regularColumnsUseOriginalFieldAndStageOffsetBeforeProjection()throws Exception{
        var plan=new Plan(List.of(orders),List.of(),List.of(output),"",List.of(),
                new Split("订单","组",null,null));
        assertThat(trial(plan,0,csv).traces()).containsExactly(
                new Trace("结果","A2","A2","订单","rows","金额",2,List.of(0,2)));
        assertThat(trial(plan,1,csv).traces()).containsExactly(
                new Trace("结果","A2","A2","订单","rows","金额",1,List.of(1)));
        var single=new Plan(List.of(orders),List.of(),List.of(new Output("原表","订单",List.of())),"",List.of());
        assertThat(trial(single,0,csv).traces().get(2)).isEqualTo(
                new Trace("原表","C2","C2","订单","rows","金额",3,List.of(0,1,2)));
    }

    @Test void unsortedBandsShiftOncePerAnchorAndDoNotBorrowRowsFromOtherFiles()throws Exception{
        var marks=List.of(new Binding("表","B8","回款","到账","sum"),
                new Binding("表","C8","订单","金额","count"),
                new Binding("表","B1","订单","组","first"),
                new Binding("表","B6","回款","到账","rows"),
                new Binding("表","A3","订单","项目","rows"),
                new Binding("表","B3","订单","金额","rows"));
        var plan=new Plan(List.of(orders,payments),List.of(),List.of(output),"",marks,
                new Split("订单","组",null,Map.of("回款","部门")));
        String received="部门,到账\n甲,4\n甲,5\n甲,6\n";
        var first=trial(plan,0,csv,received);
        assertThat(first.traces()).containsExactly(
                new Trace("表","B8","B11","回款","sum","到账",3,List.of(0,1,2)),
                new Trace("表","C8","C11","订单","count","金额",2,List.of(0,2)),
                new Trace("表","B1","B1","订单","first","组",1,List.of(0)),
                new Trace("表","B6","B7","回款","rows","到账",3,List.of(0,1,2)),
                new Trace("表","A3","A3","订单","rows","项目",2,List.of(0,2)),
                new Trace("表","B3","B3","订单","rows","金额",2,List.of(0,2)));
        assertThat(first.sheets().get(0).lines().get(10).cells().get(1).text()).isEqualTo("15");
        assertThat(trial(plan,1,csv,received).traces()).contains(
                new Trace("表","B8","B8","回款","sum","到账",0,List.of()),
                new Trace("表","B6","B6","回款","rows","到账",0,List.of()),
                new Trace("表","B1","B1","订单","first","组",1,List.of(1)));
    }

    @Test void longBandsBoundIndicesButKeepCountsAndActualAddresses()throws Exception{
        var plan=new Plan(List.of(orders),List.of(),List.of(output),"",List.of(
                new Binding("表","A2","订单","金额","rows"),new Binding("表","C3","订单","金额","sum")));
        var book=trial(plan,0,"组,金额\n"+"甲,1\n".repeat(120));
        assertThat(book.traces().get(0).count()).isEqualTo(120);
        assertThat(book.traces().get(0).rows()).hasSize(100).endsWith(99);
        assertThat(book.traces().get(1).start()).isEqualTo("C122");
        assertThat(book.traces().get(1).rows()).hasSize(30).endsWith(29);
        var structure=FlowLayout.inspect(template()).book();
        assertThat(new ObjectMapper().valueToTree(structure).has("traces")).isFalse();
    }
}
