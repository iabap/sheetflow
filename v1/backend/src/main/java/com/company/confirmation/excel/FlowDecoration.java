package com.company.confirmation.excel;

import java.io.*;
import java.util.*;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.*;

/** Recreate ordinary pictures and notes. Never carry the uploaded drawing XML or printer driver. */
final class FlowDecoration {
    private static final Pattern PRINT=Pattern.compile("(?:'(?:[^']|'')+'|[^!,]+)!(\\$?[A-Z]{1,3}\\$?\\d+(?::\\$?[A-Z]{1,3}\\$?\\d+)?)");
    private static List<CellRangeAddress> printRanges(XSSFSheet sheet) throws IOException {
        var book=sheet.getWorkbook();
        String area=book.getPrintArea(book.getSheetIndex(sheet));
        var ranges=new ArrayList<CellRangeAddress>();
        if(area==null)return ranges;
        var m=PRINT.matcher(area);
        for(int pos=0;pos<area.length();pos=m.end()+1){
            if(!m.find(pos)||m.start()!=pos||m.end()<area.length()&&area.charAt(m.end())!=',')
                throw new IOException("请使用矩形打印区域");
            ranges.add(CellRangeAddress.valueOf(m.group(1)));
        }
        return ranges;
    }
    private static void print(XSSFSheet sheet,List<CellRangeAddress> ranges){
        if(ranges.isEmpty())return;
        var book=sheet.getWorkbook();
        book.setPrintArea(book.getSheetIndex(sheet),String.join(",",ranges.stream().map(r->r.formatAsString(null,true)).toList()));
    }
    private static XSSFClientAnchor anchor(ClientAnchor from){
        var dst=new XSSFClientAnchor(from.getDx1(),from.getDy1(),from.getDx2(),from.getDy2(),
                from.getCol1(),from.getRow1(),from.getCol2(),from.getRow2());
        dst.setAnchorType(from.getAnchorType());
        return dst;
    }
    static void copy(XSSFSheet source,XSSFSheet sheet) throws IOException {
        var original=source.getCTWorksheet();
        var copy=sheet.getCTWorksheet();
        if(original.isSetPageSetup()){
            copy.setPageSetup(original.getPageSetup());
            if(copy.getPageSetup().isSetId())copy.getPageSetup().unsetId();
        }
        if(original.isSetPageMargins())copy.setPageMargins(original.getPageMargins());
        if(original.isSetPrintOptions())copy.setPrintOptions(original.getPrintOptions());
        if(original.isSetHeaderFooter())copy.setHeaderFooter(original.getHeaderFooter());
        if(original.isSetRowBreaks())copy.setRowBreaks(original.getRowBreaks());
        if(original.isSetColBreaks())copy.setColBreaks(original.getColBreaks());
        sheet.setFitToPage(source.getFitToPage());
        sheet.setAutobreaks(source.getAutobreaks());
        if(source.getRepeatingRows()!=null)sheet.setRepeatingRows(source.getRepeatingRows());
        if(source.getRepeatingColumns()!=null)sheet.setRepeatingColumns(source.getRepeatingColumns());
        print(sheet,printRanges(source));
        var drawing=source.getDrawingPatriarch();
        var images=new HashMap<String,Integer>();
        if(drawing!=null)for(var shape:drawing){
            if(!(shape instanceof XSSFPicture picture)||picture.getClientAnchor()==null)
                throw new IOException("仅支持内嵌 PNG 或 JPEG 图片，请移除其他绘图对象");
            var data=picture.getPictureData();
            int index=images.computeIfAbsent(data.getPackagePart().getPartName().getName(),
                    k->sheet.getWorkbook().addPicture(data.getData(),data.getPictureType()));
            var target=sheet.createDrawingPatriarch().createPicture(anchor(picture.getClientAnchor()),index);
            target.getCTPicture().setSpPr(picture.getCTPicture().getSpPr());
            if(picture.getCTPicture().getBlipFill().isSetSrcRect())
                target.getCTPicture().getBlipFill().setSrcRect(picture.getCTPicture().getBlipFill().getSrcRect());
        }
        for(var item:source.getCellComments().entrySet()){
            var old=item.getValue();
            var at=item.getKey();
            var pos=old.getClientAnchor()==null?new XSSFClientAnchor(0,0,0,0,at.getColumn()+1,at.getRow(),at.getColumn()+4,at.getRow()+3):anchor(old.getClientAnchor());
            pos.setCol1(at.getColumn());pos.setRow1(at.getRow());
            var note=sheet.createDrawingPatriarch().createCellComment(pos);
            note.setAddress(at);
            note.setString(old.getString().getString());
            note.setAuthor(old.getAuthor());
            note.setVisible(old.isVisible());
        }
    }
    static void insert(XSSFSheet sheet,int row,int end,int delta) throws IOException {
        var ranges=printRanges(sheet);
        var breaks=sheet.getRowBreaks();
        if(end>row)sheet.shiftRows(row+1,end,delta,true,false);
        for(var range:ranges){
            if(range.getLastRow()>=row)range.setLastRow(range.getLastRow()+delta);
            if(range.getFirstRow()>row)range.setFirstRow(range.getFirstRow()+delta);
        }
        print(sheet,ranges);
        for(int b:breaks)if(b>=row)sheet.removeRowBreak(b);
        for(int b:breaks)if(b>=row)sheet.setRowBreak(b+delta);
        var drawing=sheet.getDrawingPatriarch();
        if(drawing!=null)for(var shape:drawing)if(shape instanceof XSSFPicture picture){
            var a=picture.getClientAnchor();
            if(a.getAnchorType()==ClientAnchor.AnchorType.DONT_MOVE_AND_RESIZE)continue;
            if(a.getRow1()>row||a.getRow2()>row&&a.getAnchorType()==ClientAnchor.AnchorType.MOVE_AND_RESIZE)
                a.setRow2(a.getRow2()+delta);
            if(a.getRow1()>row)a.setRow1(a.getRow1()+delta);
        }
    }
}
