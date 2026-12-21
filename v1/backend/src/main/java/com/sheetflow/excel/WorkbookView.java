package com.sheetflow.excel;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellAddress;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** Text-only view. Never execute workbook formulas, links, drawings or HTML in the client. */
public record WorkbookView(List<Page> sheets, @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Trace> traces) {
    static final int MAX_ROWS=100;
    public WorkbookView(List<Page> sheets){this(sheets,List.of());}
    /** One entry per binding or output column. Rows are zero-based offsets in the full input stage. */
    public record Trace(String sheet,String cell,String start,String input,String mode,String field,
                        int count,List<Integer> rows) {}
    public record Page(String name, List<Integer> widths, List<Line> lines, boolean truncated) {}
    public record Line(int height, List<Value> cells) {}
    public record Value(String address, String text, String note, int across, int down,
                        String align, int size, boolean bold, String borders, boolean wrapText,
                        @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean blank) {}

    public static WorkbookView create(byte[] template, boolean jxls, int rows, boolean markup) throws IOException {
        if (rows != 0 && rows != 1 && rows != 3) throw new IOException("样张行数无效");
        // Only open bytes from the checked renderer directly. Source files must pass OOXML preflight.
        try (var book = markup
                ? (jxls ? ExcelWorkbook.openJxls(new ByteArrayInputStream(template))
                        : ExcelWorkbook.open(new ByteArrayInputStream(template), "母版", true))
                : new XSSFWorkbook(new ByteArrayInputStream(jxls
                        ? JxlsTemplate.preview(template, rows) : AnchorTemplate.preview(template)))) {
            return read(book, markup);
        }
    }

    public static WorkbookView trial(byte[] template, ExcelEngine.Letter letter, String code, String name,
                                     java.time.LocalDate cutoff) throws IOException {
        byte[] filled = JxlsTemplate.letter(template, letter, code, name, "试算", cutoff);
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(filled))) {
            return read(book, false);
        }
    }

    static WorkbookView read(XSSFWorkbook book, boolean markup) throws IOException {
        return read(book,markup,false);
    }

    static WorkbookView read(XSSFWorkbook book, boolean markup, boolean extendForInput) throws IOException {
        var formatter = new DataFormatter(Locale.CHINA);
        formatter.setUseCachedValuesForFormulaCells(true);
        List<Page> pages = new ArrayList<>();
        for (Sheet sheet : book) pages.add(page(sheet, formatter, markup, extendForInput));
        return new WorkbookView(pages);
    }

    private static boolean empty(Row row) {
        if (row != null) for (Cell cell : row)
            if (cell.getCellType() != CellType.BLANK || cell.getCellStyle().getIndex() != 0 || cell.getCellComment() != null) return false;
        return true;
    }

    private static Page page(Sheet sheet, DataFormatter formatter, boolean markup, boolean extendForInput) throws IOException {
        int last = sheet.getLastRowNum();
        // JXLS may leave an empty row after it removes the prototype for a zero-item list.
        while (last > 0 && empty(sheet.getRow(last))) last--;
        // A header-only layout still needs a selectable detail row. Never write padding to the file.
        int height = Math.min(MAX_ROWS, last + 1 + (extendForInput ? 1 : 0));
        int width = 1;
        for (Row row : sheet) width = Math.max(width, row.getLastCellNum());
        var spans = new CellRangeAddress[height][64];
        for (var span : sheet.getMergedRegions()) {
            if (span.getFirstRow() >= height) continue;
            width = Math.max(width, span.getLastColumn() + 1);
            if (width > 64) throw new IOException("预览列数超限");
            for (int i = span.getFirstRow(); i <= Math.min(height - 1, span.getLastRow()); i++) {
                for (int j = span.getFirstColumn(); j <= span.getLastColumn(); j++) {
                    if (spans[i][j] != null) throw new IOException("重叠的合并区域");
                    spans[i][j] = span;
                }
            }
        }
        List<Integer> widths = new ArrayList<>();
        for (int j = 0; j < width; j++) widths.add(Math.round(sheet.getColumnWidthInPixels(j)));
        List<Line> lines = new ArrayList<>();
        for (int i = 0; i < height; i++) {
            Row row = sheet.getRow(i);
            List<Value> values = new ArrayList<>();
            for (int j = 0; j < width; j++) {
                var span = spans[i][j];
                if (span != null && (span.getFirstRow() != i || span.getFirstColumn() != j)) continue;
                Cell cell = row == null ? null : row.getCell(j);
                var style = cell == null ? sheet.getWorkbook().getCellStyleAt(0) : cell.getCellStyle();
                var font = sheet.getWorkbook().getFontAt(style.getFontIndex());
                var alignment = switch (style.getAlignment()) {
                    case CENTER, CENTER_SELECTION -> "center";
                    case RIGHT -> "right";
                    case GENERAL -> cell != null && (cell.getCellType() == CellType.NUMERIC
                            || cell.getCellType() == CellType.FORMULA) ? "right" : "left";
                    default -> "left";
                };
                String borders = (style.getBorderTop() != BorderStyle.NONE ? "t" : "")
                        + (style.getBorderRight() != BorderStyle.NONE ? "r" : "")
                        + (style.getBorderBottom() != BorderStyle.NONE ? "b" : "")
                        + (style.getBorderLeft() != BorderStyle.NONE ? "l" : "");
                String text = markup && cell != null && cell.getCellType() == CellType.FORMULA
                        ? "=" + cell.getCellFormula() : formatter.formatCellValue(cell);
                if (cell != null && (cell.getCellType() == CellType.NUMERIC
                        || !markup && cell.getCellType()==CellType.FORMULA && cell.getCachedFormulaResultType()==CellType.NUMERIC)
                        && "yyyy\"年\"mm\"月\"dd\"日\"".equals(style.getDataFormatString())) {
                    text = cell.getLocalDateTimeCellValue().format(java.time.format.DateTimeFormatter.ofPattern("yyyy年MM月dd日"));
                }
                var note = markup && cell != null ? cell.getCellComment() : null;
                values.add(new Value(new CellAddress(i,j).formatAsString(), text,
                        note == null ? "" : note.getString().getString(),
                        span == null ? 1 : span.getLastColumn() - j + 1,
                        span == null ? 1 : Math.min(height, span.getLastRow() + 1) - i,
                        alignment, font.getFontHeightInPoints(), font.getBold(), borders, style.getWrapText(),
                        cell == null || cell.getCellType() == CellType.BLANK));
            }
            lines.add(new Line(Math.round(row == null ? sheet.getDefaultRowHeightInPoints() : row.getHeightInPoints()), values));
        }
        return new Page(sheet.getSheetName(), widths, lines, last >= height);
    }
}
