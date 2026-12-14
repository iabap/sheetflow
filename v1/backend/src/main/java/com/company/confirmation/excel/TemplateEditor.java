package com.company.confirmation.excel;

import java.io.*;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** Apply explicit edits to a copy. Only the normal, validated version-publish path persists it. */
public final class TemplateEditor {
    private TemplateEditor() {}
    public record Edit(String sheet, String address, String text, String role, String end) {}

    // Rebuild a fresh workbook so that unsupported parts, notes and formulas cannot travel with the layout.
    public static byte[] layout(byte[] source) throws IOException {
        return layout(source, null);
    }

    static byte[] layout(byte[] source, List<String> removed) throws IOException {
        try (var input=ExcelWorkbook.openLayout(new ByteArrayInputStream(source)); var out=new XSSFWorkbook()) {
            Map<Cell,String> formulas = new LinkedHashMap<>();
            Map<Short,CellStyle> styles = new HashMap<>();
            for (var old : input) {
                Sheet sheet=out.createSheet(old.getSheetName());
                sheet.setDefaultRowHeight(old.getDefaultRowHeight());
                sheet.setDisplayGridlines(old.isDisplayGridlines());
                for (int i=0; i<64; i++) sheet.setColumnWidth(i, old.getColumnWidth(i));
                for (var row : old) {
                    var copy=sheet.createRow(row.getRowNum());
                    copy.setHeight(row.getHeight());
                    for (var cell : row) {
                        var target=copy.createCell(cell.getColumnIndex());
                        var style=cell.getCellStyle();
                        if (styles.size()>2048) throw new IOException("版式过于复杂");
                        target.setCellStyle(styles.computeIfAbsent(style.getIndex(), k -> {
                            var clone=out.createCellStyle();
                            clone.cloneStyleFrom(style);
                            return clone;
                        }));
                        switch (cell.getCellType()) {
                            case STRING -> target.setCellValue(cell.getStringCellValue());
                            case NUMERIC -> target.setCellValue(cell.getNumericCellValue());
                            case BOOLEAN -> target.setCellValue(cell.getBooleanCellValue());
                            case FORMULA -> {
                                if (removed != null) {
                                    if (FlowLayout.allowed(cell.getCellFormula())) formulas.put(target, cell.getCellFormula());
                                    else removed.add(old.getSheetName()+"!"+cell.getAddress());
                                }
                            }
                            default -> target.setBlank();
                        }
                    }
                }
                for (var range : old.getMergedRegions()) sheet.addMergedRegion(range);
                if(removed!=null){
                    FlowDecoration.copy((org.apache.poi.xssf.usermodel.XSSFSheet)old,(org.apache.poi.xssf.usermodel.XSSFSheet)sheet);
                    continue;
                }
                sheet.setFitToPage(true);
                sheet.getPrintSetup().setFitWidth((short)1);
                sheet.getPrintSetup().setFitHeight((short)0);
                if(removed==null)ensureArea(sheet);
            }
            formulas.forEach(Cell::setCellFormula);
            return write(out);
        }
    }

    public static byte[] apply(byte[] source, List<Edit> edits) throws IOException {
        if (edits == null || edits.isEmpty() || edits.size() > 500) throw new IOException("一次可修改 1 至 500 个单元格");
        try (var book = ExcelWorkbook.openJxls(new ByteArrayInputStream(source))) {
            for (var edit : edits) {
                if (edit == null || edit.sheet() == null) throw new IOException("请选择工作表");
                var sheet = book.getSheet(edit.sheet());
                if (sheet == null) throw new IOException("找不到所选工作表");
                var at = address(edit.address());
                if (at.getRow() >= 100 || at.getRow() > sheet.getLastRowNum()) throw new IOException("超出在线编辑范围");
                for (var merge : sheet.getMergedRegions())
                    if (merge.isInRange(at.getRow(), at.getColumn())
                            && (merge.getFirstRow()!=at.getRow() || merge.getFirstColumn()!=at.getColumn()))
                        throw new IOException("请选择合并区域左上角的单元格");
                var cell = cell(sheet, at);
                if (edit.text() != null) {
                    String value = edit.text();
                    if (value.length() > 32767) throw new IOException("单元格文字过长");
                    cell.setBlank();
                    if (value.startsWith("=")) {
                        if (!JxlsTemplate.supportedFormula(value.substring(1))) throw new IOException("公式仅支持本表 SUM 求和");
                        cell.setCellFormula(value.substring(1));
                    } else if (!value.isEmpty()) cell.setCellValue(value);
                }
                if (edit.role() != null) changeRole(cell, edit.role(), edit.end());
            }
            for (Sheet sheet : book) ensureArea(sheet);
            return write(book);
        }
    }

    static byte[] write(XSSFWorkbook book) throws IOException {
        var out = new ByteArrayOutputStream();
        book.write(out);
        if (out.size() > 5*1024*1024) throw new IOException("编辑后的模板超过 5 MB");
        return out.toByteArray();
    }

    private static CellAddress address(String text) throws IOException {
        if (text == null || !text.matches("[A-Z]{1,2}[1-9][0-9]{0,3}")) throw new IOException("请填写有效的单元格位置，例如 H8");
        var at = new CellAddress(text);
        if (at.getColumn()>=64) throw new IOException("列超出支持范围");
        return at;
    }

    private static Cell cell(Sheet sheet, CellAddress at) {
        var row = sheet.getRow(at.getRow());
        if (row == null) row = sheet.createRow(at.getRow());
        return row.getCell(at.getColumn(), Row.MissingCellPolicy.CREATE_NULL_AS_BLANK);
    }

    static void ensureArea(Sheet sheet) throws IOException {
        Cell first = cell(sheet, new CellAddress("A1"));
        if (first.getCellComment() != null) return;
        int last = 0;
        for (Row row : sheet) last = Math.max(last, row.getLastCellNum()-1);
        for (var region : sheet.getMergedRegions()) last = Math.max(last, region.getLastColumn());
        changeRole(first, "area", new CellAddress(sheet.getLastRowNum(),last).formatAsString());
    }

    private static void changeRole(Cell cell, String role, String end) throws IOException {
        if ("none".equals(role)) {
            if (cell.getCellComment()!=null) cell.removeCellComment();
            return;
        }
        var last = address(end);
        boolean area = "area".equals(role);
        if (area && (cell.getRowIndex()!=0 || cell.getColumnIndex()!=0)) throw new IOException("工作表范围从 A1 开始");
        if (last.getColumn()<cell.getColumnIndex() || last.getRow()>cell.getSheet().getLastRowNum()
                || (!area && last.getRow()!=cell.getRowIndex())) throw new IOException("请核对结束单元格，明细范围须在同一行");
        String prefix = switch (role) {
            case "area" -> "jx:area(";
            case "equipment","contracts" -> "jx:each(items=\""+role+"\" var=\"c\" ";
            case "postings","ledgers" -> "jx:each(items=\""+role+"\" var=\"l\" ";
            default -> throw new IOException("不支持的标注类型");
        };
        var helper = cell.getSheet().getWorkbook().getCreationHelper();
        var note = cell.getCellComment();
        if (note == null) {
            var anchor = helper.createClientAnchor();
            anchor.setCol1(cell.getColumnIndex());
            anchor.setCol2(cell.getColumnIndex()+4);
            anchor.setRow1(cell.getRowIndex());
            anchor.setRow2(cell.getRowIndex()+4);
            note = cell.getSheet().createDrawingPatriarch().createCellComment(anchor);
            note.setAuthor("询证函工作台");
            cell.setCellComment(note);
        }
        note.setString(helper.createRichTextString(prefix+"lastCell=\""+end+"\")"));
    }
}
