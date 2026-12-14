package com.company.confirmation.excel;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.STCellFormulaType;

/** Synthetic workpapers and SAP customer line items for the guided example. */
public final class FlowMasterExample {
    private FlowMasterExample() {}

    public static byte[] contracts() throws IOException {
        return workbook("各销区应收账款对账明细表",new Object[][]{
            {"询证函编号","销区","SAP代码","客户名称","合同号","合同金额","收款合计","车间发货日期","应收账款余额","已开票金额"},
            {"1","北方销区","120930","示例建材有限公司","BFGY25010211",1000000,900000,LocalDate.parse("2025-03-31"),null,1000000},
            {"1","北方销区","120930","示例建材有限公司","BFGY26020311",600000,300000,LocalDate.parse("2026-08-31"),null,500000},
            {"1","北方销区","120930","示例建材有限公司","BFGY26020311",200000,180000,LocalDate.parse("2026-07-31"),null,500000},
            {"2","福建销区","122497","示例投资有限公司","FJ25112821",650000,450000,LocalDate.parse("2026-02-28"),null,650000},
            {"2","福建销区","122497","示例投资有限公司","FJXY260312",300000,100000,null,null,0},
            {"3","东南亚销区","141713","示例进出口有限公司","XT260611",500000,150000,null,null,0}
        });
    }

    public static byte[] ledger() throws IOException {
        return workbook(null,new Object[][]{
            {"客户","客户名称","凭证日期","凭证编号","凭证类型","总帐金额","特别总帐标志","总账科目","反记账","清账凭证","付款参考","文本","用户名"},
            {"120930","示例建材有限公司",LocalDate.parse("2025-03-31"),"900010001","RV",1000000,"","1122010020","","","BFGY25010211","全电普票-整机销售","FIN01"},
            {"120930","示例建材有限公司",LocalDate.parse("2025-05-15"),"140010002","DZ",-900000,"","1122010020","","","BFGY25010211","收到电汇货款","FIN02"},
            {"120930","示例建材有限公司",LocalDate.parse("2026-07-31"),"900010003","RV",500000,"","1122010020","","","BFGY26020311","全电普票-整机销售","FIN01"},
            {"120930","示例建材有限公司",LocalDate.parse("2026-08-20"),"140010004","ZR",-180000,"A","2204010020","","","BFGY26020311","预收设备款","FIN02"},
            {"120930","示例建材有限公司",LocalDate.parse("2026-09-10"),"140010005","DZ",50000,"W","1121010050","","","BFGY26020311","应收票据背书-不计入应收","FIN02"},
            {"122497","示例投资有限公司",LocalDate.parse("2026-02-28"),"900020001","RV",650000,"","1122010020","","","FJ25112821","全电普票-整机销售","FIN01"},
            {"122497","示例投资有限公司",LocalDate.parse("2026-04-10"),"140020002","DZ",-450000,"","1122010020","","","FJ25112821","收到银行回款","FIN02"},
            {"122497","示例投资有限公司",LocalDate.parse("2026-04-12"),"100020003","SA",50000,"","1122010020","","100020003","FJ25112821","预收转应收重分类","FIN01"},
            {"122497","示例投资有限公司",LocalDate.parse("2026-04-12"),"100020003","SA",-50000,"A","2204010020","","100020003","FJ25112821","预收转应收重分类","FIN01"},
            {"122497","示例投资有限公司",LocalDate.parse("2026-06-18"),"900020004","RV",300000,"","1122010020","","","FJXY260312","未发货合同挂账","FIN01"},
            {"122497","示例投资有限公司",LocalDate.parse("2026-07-05"),"140020005","ZR",-100000,"A","2204010020","","","FJXY260312","收到定金","FIN02"},
            {"141713","示例进出口有限公司",LocalDate.parse("2026-06-20"),"900030001","RV",500000,"","1122010020","","","XT260611","未发货合同应收","FIN01"},
            {"141713","示例进出口有限公司",LocalDate.parse("2026-08-01"),"140030002","ZR",-150000,"A","2204010020","","","XT260611","预收出口定金","FIN02"}
        });
    }

    private static byte[] workbook(String title,Object[][] rows) throws IOException {
        try(var book=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=book.createSheet("Sheet1");
            var format=book.createDataFormat();
            var money=book.createCellStyle();
            money.setDataFormat(format.getFormat("#,##0.00"));
            var date=book.createCellStyle();
            date.setDataFormat(format.getFormat("yyyy-mm-dd"));
            var bold=book.createFont();
            bold.setBold(true);
            var heading=book.createCellStyle();
            heading.setFont(bold);
            heading.setAlignment(HorizontalAlignment.CENTER);
            int header=title==null?0:1;
            if(title!=null){
                var cell=sheet.createRow(0).createCell(0);
                cell.setCellValue(title);
                cell.setCellStyle(heading);
                sheet.addMergedRegion(CellRangeAddress.valueOf("A1:J1"));
            }
            sheet.setDefaultColumnWidth(16);
            sheet.setColumnWidth(title==null?1:3,24*256);
            if(title==null)sheet.setColumnWidth(11,30*256);
            for(int i=0;i<rows.length;i++){
                var row=sheet.createRow(header+i);
                for(int j=0;j<rows[i].length;j++){
                    var cell=row.createCell(j);
                    Object v=rows[i][j];
                    if(v instanceof Integer amount){
                        cell.setCellValue(amount);
                        cell.setCellStyle(money);
                    }else if(v instanceof LocalDate d){
                        cell.setCellValue(d);
                        cell.setCellStyle(date);
                    }else if(v!=null)cell.setCellValue(v.toString());
                    if(i==0)cell.setCellStyle(heading);
                }
            }
            if(title!=null){
                int end=header+rows.length;
                for(int n=3;n<=end;n++){
                    var cell=sheet.getRow(n-1).getCell(8);
                    cell.setCellFormula("F"+n+"-G"+n);
                    cell.setCellStyle(money);
                }
                var total=sheet.createRow(end).createCell(8);
                total.setCellFormula("SUM(I3:I"+end+")");
                total.setCellStyle(money);
                book.getCreationHelper().createFormulaEvaluator().evaluateAll();
                // Excel stores I3 separately, then shares a relative formula from I4 down.
                for(int n=4;n<=end;n++){
                    var formula=sheet.getRow(n-1).getCell(8).getCTCell().getF();
                    formula.setT(STCellFormulaType.SHARED);
                    formula.setSi(0);
                    if(n==4)formula.setRef("I4:I"+end);
                    else formula.setStringValue("");
                }
            }
            book.write(out);
            return out.toByteArray();
        }
    }
}
