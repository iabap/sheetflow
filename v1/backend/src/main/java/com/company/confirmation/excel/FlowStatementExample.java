package com.company.confirmation.excel;

import java.io.IOException;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** Empty, reusable two-band layout for the split-by-customer example. */
public final class FlowStatementExample {
    private FlowStatementExample(){}
    public static byte[] create() throws IOException {
        try(var book=new XSSFWorkbook()){
            var sheet=book.createSheet("客户对账单");
            sheet.setDisplayGridlines(false);
            sheet.setColumnWidth(0,36*256);
            sheet.setColumnWidth(1,38*256);
            var title=book.createFont();
            title.setBold(true);
            title.setFontHeightInPoints((short)17);
            title.setColor(IndexedColors.WHITE.getIndex());
            var label=book.createFont();
            label.setBold(true);
            label.setColor(IndexedColors.DARK_TEAL.getIndex());
            var money=book.createDataFormat().getFormat("#,##0.00");
            String[][] rows={{"销售与回款对账单",""},{"客户编号",""},{"客户名称",""},{},
                {"订单明细 · 商品","订单金额"},{"",""},{"订单合计","=SUM(B6:B6)"},{},
                {"回款明细 · 客户编号","收款金额"},{"",""},{"回款合计","=SUM(B10:B10)"},{},
                {"未收款（元）","=B7-B11"}};
            for(int i=0;i<rows.length;i++){
                var row=sheet.createRow(i);
                row.setHeightInPoints(i==0?42:rows[i].length==0?12:26);
                boolean header=i==4||i==8;
                boolean total=i==6||i==10||i==12;
                for(int j=0;j<rows[i].length;j++){
                    var cell=row.createCell(j);
                    String value=rows[i][j];
                    if(value.startsWith("="))cell.setCellFormula(value.substring(1));
                    else if(!value.isEmpty())cell.setCellValue(value);
                    var style=book.createCellStyle();
                    style.setVerticalAlignment(VerticalAlignment.CENTER);
                    style.setAlignment(i==0?HorizontalAlignment.CENTER:j==1?HorizontalAlignment.RIGHT:HorizontalAlignment.LEFT);
                    if(i==0||header||total){
                        style.setFont(i==0?title:label);
                        style.setFillForegroundColor((i==0?IndexedColors.DARK_TEAL:header?IndexedColors.GREY_25_PERCENT:IndexedColors.LIGHT_TURQUOISE).getIndex());
                        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
                    }
                    if(i>=4){
                        style.setBorderBottom(BorderStyle.THIN);
                        style.setBottomBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());
                        if(j==1&&!header)style.setDataFormat(money);
                    }
                    cell.setCellStyle(style);
                }
            }
            sheet.addMergedRegion(new CellRangeAddress(0,0,0,1));
            return TemplateEditor.write(book);
        }
    }
}
