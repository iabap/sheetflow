package com.sheetflow.excel;

import java.io.*;
import java.util.*;
import javax.xml.stream.*;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.util.ZipFileZipEntrySource;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.model.SharedStrings;
import org.apache.poi.xssf.model.StylesTable;

/** Read preflighted, formula-free data without materializing worksheets or SAP status drawings. */
final class StreamingXlsx implements Closeable {
    private final OPCPackage pkg;
    private final XMLInputFactory xml = XMLHelper.newXMLInputFactory();
    private final DataFormatter format = new DataFormatter(Locale.CHINA);
    private XSSFReader reader;
    private SharedStrings strings;
    private StylesTable styles;
    private boolean date1904;
    private InputStream current;
    private final Map<String,String> sheetIds=new HashMap<>();

    private StreamingXlsx(OPCPackage pkg) { this.pkg = pkg; }

    static StreamingXlsx open(byte[] bytes, List<TabularReader.Tab> tabs) throws IOException {
        var zip = ZipFile.builder().setByteArray(bytes).get();
        try {
            var book = new StreamingXlsx(OPCPackage.open(new ZipFileZipEntrySource(zip)));
            book.reader = new XSSFReader(book.pkg);
            book.reader.setUseReadOnlySharedStringsTable(true);
            book.strings = book.reader.getSharedStringsTable();
            book.styles = book.reader.getStylesTable();
            book.sheets(tabs);
            return book;
        } catch (Exception e) {
            zip.close();
            throw new IOException("无法读取工作簿，请检查文件格式", e);
        }
    }

    private void sheets(List<TabularReader.Tab> tabs) throws IOException, XMLStreamException, InvalidFormatException {
        try (var input = reader.getWorkbookData()) {
            var r = xml.createXMLStreamReader(input);
            while (r.hasNext()) {
                if (r.next() != XMLStreamConstants.START_ELEMENT) continue;
                if ("workbookPr".equals(r.getLocalName())) {
                    String flag = r.getAttributeValue(null, "date1904");
                    date1904 = "1".equals(flag) || Boolean.parseBoolean(flag);
                }
                if (!"sheet".equals(r.getLocalName())) continue;
                if (tabs.size() >= ExcelWorkbook.DATA_MAX_SHEETS) throw new IOException("工作表数量超过上限");
                String id = r.getAttributeValue("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id");
                String name = r.getAttributeValue(null, "name");
                String state = r.getAttributeValue(null, "state");
                if (id == null || name == null) throw new IOException("工作表信息无效");
                sheetIds.put(name,id);
                tabs.add(new TabularReader.Tab(name, state != null && !"visible".equals(state), () -> rows(id)));
            }
            r.close();
        }
        if (tabs.isEmpty()) throw new IOException("工作簿没有工作表");
    }

    // Header detection, header mapping and ingestion run sequentially and may stop early.
    private Rows rows(String id) {
        try {
            if (current != null) current.close();
            current = reader.getSheet(id);
            return new Rows(xml.createXMLStreamReader(current));
        } catch (Exception e) {
            throw new IllegalArgumentException("无法打开工作表", e);
        }
    }

    void merged(String sheet,java.util.function.Consumer<org.apache.poi.ss.util.CellRangeAddress> collect)throws IOException{
        try(var input=reader.getSheet(sheetIds.get(sheet))){
            var r=xml.createXMLStreamReader(input);
            while(r.hasNext())if(r.next()==XMLStreamConstants.START_ELEMENT&&"mergeCell".equals(r.getLocalName()))
                collect.accept(org.apache.poi.ss.util.CellRangeAddress.valueOf(r.getAttributeValue(null,"ref")));
            r.close();
        }catch(XMLStreamException|InvalidFormatException e){throw new IOException("无法读取合并单元格",e);}
    }

    public void close() throws IOException {
        try { if (current != null) current.close(); }
        finally { pkg.close(); }
    }

    // Keep non-text types distinct for header detection and defer conversion of unused preview cells.
    record Scalar(String type, String raw, int style, StreamingXlsx book, String address) {
        String placeholder(){
            if(type!=null&&!"n".equals(type))return "[文本]";
            var cellStyle=book.styles==null?null:book.styles.getStyleAt(style);
            return cellStyle!=null&&DateUtil.isADateFormat(cellStyle.getDataFormat(),cellStyle.getDataFormatString())?"[日期]":"[数值]";
        }
        Object value() {
            if ("e".equals(type)) throw new IllegalArgumentException(address + " 含错误，请先在 Excel 中修正");
            if ("b".equals(type)) return String.valueOf("1".equals(raw) || Boolean.parseBoolean(raw));
            if (type != null && !"n".equals(type)) throw new IllegalArgumentException(address + " 单元格类型不支持");
            var cellStyle = book.styles == null ? null : book.styles.getStyleAt(style);
            if (cellStyle != null) {
                String pattern = cellStyle.getDataFormatString();
                int index = cellStyle.getDataFormat();
                if (DateUtil.isADateFormat(index, pattern)) {
                    var date = DateUtil.getLocalDateTime(Double.parseDouble(raw), book.date1904);
                    if (date != null) return date.toLocalDate().toString();
                }
                if (pattern != null && pattern.matches("0{2,32}"))
                    return book.format.formatRawCellContents(Double.parseDouble(raw), index, pattern);
            }
            return FlowEngine.excelNumber(raw);
        }
    }

    private final class Rows implements Iterator<TabularReader.Record> {
        private final XMLStreamReader r;
        private int number;
        private boolean ready, done;
        Rows(XMLStreamReader r) { this.r = r; }

        public boolean hasNext() {
            if (ready || done) return ready;
            try {
                while (r.hasNext()) {
                    if (r.next() == XMLStreamConstants.START_ELEMENT && "row".equals(r.getLocalName())) {
                        ready = true;
                        return true;
                    }
                }
                done = true;
                r.close();
                return false;
            } catch (XMLStreamException e) {
                throw new IllegalArgumentException("工作表 XML 无效", e);
            }
        }

        public TabularReader.Record next() {
            if (!hasNext()) throw new NoSuchElementException();
            ready = false;
            String index = r.getAttributeValue(null, "r");
            int next = index == null ? number + 1 : Integer.parseInt(index);
            if (next <= number || next > TabularReader.MAX_ROWS + 100) throw new IllegalArgumentException("工作表行号无效或超过上限");
            number = next;
            var cells = new ArrayList<Object>();
            try {
                while (r.hasNext()) {
                    int event = r.next();
                    if (event == XMLStreamConstants.END_ELEMENT && "row".equals(r.getLocalName())) break;
                    if (event != XMLStreamConstants.START_ELEMENT || !"c".equals(r.getLocalName())) continue;
                    String ref = r.getAttributeValue(null, "r");
                    int col = ref == null ? cells.size() : new CellReference(ref).getCol();
                    if (col < cells.size() || col >= ExcelWorkbook.DATA_MAX_COLS)
                        throw new IllegalArgumentException("工作表列号无效或超过上限");
                    while (cells.size() < col) cells.add(null);
                    cells.add(cell(ref));
                }
                return new TabularReader.Record(number, cells.toArray());
            } catch (XMLStreamException | IndexOutOfBoundsException e) {
                throw new IllegalArgumentException("无法读取工作表第 " + number + " 行", e);
            }
        }

        private Object cell(String ref) throws XMLStreamException {
            String type = r.getAttributeValue(null, "t");
            String style = r.getAttributeValue(null, "s");
            StringBuilder text = new StringBuilder();
            boolean phonetic = false;
            while (r.hasNext()) {
                int event = r.next();
                if (event == XMLStreamConstants.END_ELEMENT && "c".equals(r.getLocalName())) break;
                if (event == XMLStreamConstants.END_ELEMENT && "rPh".equals(r.getLocalName())) phonetic = false;
                if (event != XMLStreamConstants.START_ELEMENT) continue;
                switch (r.getLocalName()) {
                    case "f" -> throw new IllegalArgumentException("请先在 Excel 中将公式粘贴为值");
                    case "rPh" -> phonetic = true;
                    case "v", "t" -> { if (!phonetic) text.append(r.getElementText()); }
                }
            }
            if (text.isEmpty()) return null;
            String raw = text.toString();
            if ("s".equals(type)) return strings.getItemAt(Integer.parseInt(raw)).getString().strip();
            if ("inlineStr".equals(type) || "str".equals(type)) return raw.strip();
            return new Scalar(type, raw, style == null ? 0 : Integer.parseInt(style), StreamingXlsx.this, ref);
        }
    }
}
