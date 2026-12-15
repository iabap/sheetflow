package com.sheetflow.excel;

import com.sheetflow.excel.FlowDataInspector.Report;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

/** Local, read-only inspection export. Labels and group keys are always text, never formulas. */
public final class FlowDiagnosisWorkbook {
    private final CellStyle header;
    private final CellStyle amount;
    private final CellStyle text;

    private FlowDiagnosisWorkbook(Workbook book){
        var font=book.createFont();
        font.setBold(true);
        font.setColor(IndexedColors.WHITE.getIndex());
        header=book.createCellStyle();
        header.setFont(font);
        header.setFillForegroundColor(IndexedColors.DARK_TEAL.getIndex());
        header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        amount=book.createCellStyle();
        amount.setDataFormat(book.createDataFormat().getFormat("#,##0.00######"));
        text=book.createCellStyle();
        text.setWrapText(true);
        text.setVerticalAlignment(VerticalAlignment.CENTER);
    }

    public static void write(OutputStream out,String template,int revision,Report report)throws IOException{
        try(var book=new SXSSFWorkbook(100)){
            book.setCompressTempFiles(true);
            var writer=new FlowDiagnosisWorkbook(book);
            writer.overview(book.createSheet("体检概览"),template,revision,report);
            writer.details(book.createSheet("异常与差异明细"),report);
            book.write(out);
        }
    }

    private static void widths(Sheet sheet,int... widths){
        for(int i=0;i<widths.length;i++)sheet.setColumnWidth(i,widths[i]*256);
        sheet.setDisplayGridlines(true);
    }

    private void row(Sheet sheet,int index,boolean heading,Object... values){
        var row=sheet.createRow(index);
        if(heading)row.setHeightInPoints(23);
        for(int i=0;i<values.length;i++){
            var value=values[i];
            if(value==null)continue;
            var cell=row.createCell(i);
            if(value instanceof BigDecimal number){
                // Match template export precision. Excel loses digits beyond 15 significant figures.
                FlowEngine.writeValue(cell,number);
                if(number.stripTrailingZeros().scale()<=8)cell.setCellStyle(amount);
            }else if(value instanceof Integer number)cell.setCellValue(number);
            else{
                cell.setCellValue(value.toString());
                cell.setCellStyle(heading?header:text);
            }
        }
    }

    private void overview(Sheet sheet,String template,int revision,Report report){
        widths(sheet,30,18,14,14,46);
        row(sheet,0,true,"模板名称","版本","检查状态","文件数","分组数");
        var overview=report.overview();
        row(sheet,1,false,template,"v"+revision,report.status(),overview.fileCount(),overview.groupCount());
        row(sheet,2,false,"检查摘要",report.summary());
        int i=3;
        for(String highlight:overview.highlights())row(sheet,i++,false,"核对要点",highlight);
        row(sheet,i++,false,"金额精度","超过 15 位有效数字的金额按原值保存为文本，不参与 Excel 自动求和。");
        for(int r=2;r<i;r++){
            sheet.addMergedRegion(new CellRangeAddress(r,r,1,4));
            int length=sheet.getRow(r).getCell(1).getStringCellValue().length();
            sheet.getRow(r).setHeightInPoints(Math.min(400,20*(1+length/42)));
        }
        row(sheet,++i,true,"阶段","类型","行数","变化","说明");
        for(var stage:overview.funnel()){
            String kind=switch(stage.kind()){case "SOURCE"->"来源";case "BRANCH"->"分支";default->"加工";};
            row(sheet,++i,false,stage.name(),kind,stage.rows(),stage.delta(),stage.note());
        }
    }

    private void details(Sheet sheet,Report report){
        widths(sheet,26,52,22,36,18,66,24,22,22,22);
        sheet.createFreezePane(1,1);
        row(sheet,0,true,"问题类型","涉及字段与位置","分组键","对应文件/分组","根因类别","核对明细","差额或指标","左侧合计","右侧合计","差额");
        int i=0;
        for(var issue:report.issues()){
            if(issue.items().isEmpty())
                row(sheet,++i,false,issue.title(),issue.location(),null,null,issue.severity().equals("error")?"异常":"提醒",issue.detail());
            for(var item:issue.items()){
                var values=item.amounts();
                var category=switch(item.category()){
                    case "FILTERED_OUT"->"步骤筛除";
                    case "KEY_FORMAT"->"格式差异";
                    case "ABSENT_IN_SOURCE"->"原表缺失";
                    case "RECONCILE_DIFF"->"金额差额";
                    default->item.category();
                };
                row(sheet,++i,false,issue.title(),issue.location(),item.key(),item.label(),category,item.detail(),item.metric(),
                        values==null?null:values.left(),values==null?null:values.right(),values==null?null:values.difference());
            }
        }
        sheet.setAutoFilter(new CellRangeAddress(0,i,0,9));
    }
}
