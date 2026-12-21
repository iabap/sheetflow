package com.sheetflow.excel;

import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.io.input.BoundedInputStream;
import org.apache.poi.openxml4j.util.ZipArchiveThresholdInputStream;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Bounds and validates uploaded OOXML before giving it to POI. */
final class ExcelWorkbook {
    static final List<String> LETTER_SHEETS = List.of("询证函", "设备报表", "往来明细");
    private static final int MAX_UPLOAD = 8 * 1024 * 1024;
    private static final int MAX_PART = 16 * 1024 * 1024;
    private static final int MAX_EXPANDED = 40 * 1024 * 1024;
    private static final int MAX_PARTS = 48;
    private static final int MAX_SHEETS = 8;
    private static final int MAX_ROWS = 10_001;
    private static final int MAX_COLS = 64;
    private static final int MAX_WORKBOOK_CELLS = 120_000;
    private static final String XLSX_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml";
    private static final String REL_NS = "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final Pattern DATA_PART = Pattern.compile("(?:docProps/(?:app|core|custom)|xl/(?:styles|sharedStrings|theme/theme[0-9]{1,2}|worksheets/sheet[0-9]{1,3}))\\.xml");
    private static final Set<String> REL_PARTS = Set.of("_rels/.rels", "xl/_rels/workbook.xml.rels");
    private static final Set<String> REL_TYPES = Set.of(
            REL_NS + "/metadata/core-properties",
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument",
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties",
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/custom-properties",
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet",
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles",
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings",
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme");

    private ExcelWorkbook() {}

    private static final int DATA_MAX_PARTS = 512;
    static final int DATA_MAX_SHEETS = 64;
    static final int DATA_MAX_COLS = 200;
    private static final Set<String> DANGEROUS_RELS = Set.of(
            "oleObject", "package", "control", "vbaProject", "externalLink",
            "externalLinkPath", "attachedTemplate", "xlMacrosheet", "dialogsheet");
    private static final String HYPERLINK_REL =
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink";

    // Keep the narrower template/legacy limits. POI ZipSecureFile inflation checks remain enabled.
    static {org.apache.poi.util.IOUtils.setByteArrayMaxOverride(150_000_000);}
    static XSSFWorkbook openData(byte[] bytes) throws IOException {
        preflightData(bytes);
        return checkedData(bytes);
    }

    static final class FormulaSizeException extends IllegalArgumentException {
        FormulaSizeException() { super("含公式的工作簿过大，请先在 Excel 中粘贴为值或拆分文件"); }
    }

    static java.io.Closeable openTabular(byte[] bytes, List<TabularReader.Tab> tabs) throws IOException {
        Limits limits = preflightData(bytes);
        if (!limits.formulas && (limits.cells > 20_000 || limits.expanded > 4_000_000))
            return StreamingXlsx.open(bytes, tabs);
        // Formula evaluation requires the full POI object model. Reserve headroom for the app.
        if (limits.formulas && Math.max(limits.cells * 1024L, limits.expanded * 8L) > Runtime.getRuntime().maxMemory() / 2)
            throw new FormulaSizeException();
        return checkedData(bytes);
    }

    private static XSSFWorkbook checkedData(byte[] bytes) throws IOException {
        var book=new XSSFWorkbook(new ByteArrayInputStream(bytes));
        try{
            checkShape(book,TabularReader.MAX_ROWS+100,DATA_MAX_SHEETS,DATA_MAX_COLS);
            return book;
        }catch(IOException|RuntimeException e){book.close();throw e;}
    }

    static XSSFWorkbook open(InputStream input, String label) throws IOException {
        return open(input, label, false);
    }

    static XSSFWorkbook open(InputStream input, String label, boolean anchored) throws IOException {
        return open(input,label,anchored,false);
    }
    static XSSFWorkbook openJxls(InputStream input) throws IOException {return open(input,"JXLS 母版",true,true);}
    static XSSFWorkbook openLayout(InputStream input) throws IOException {
        return open(input, "版式", true, true, true);
    }
    private static XSSFWorkbook open(InputStream input,String label,boolean anchored,boolean jxls) throws IOException {
        return open(input,label,anchored,jxls,false);
    }
    private static XSSFWorkbook open(InputStream input,String label,boolean anchored,boolean jxls,boolean layout) throws IOException {
        if (input == null) throw new IOException(label + "未提供");
        byte[] bytes = input.readNBytes(MAX_UPLOAD + 1);
        if (bytes.length > MAX_UPLOAD) throw new IOException(label + "超过 8 MiB 上限");
        try {
            preflight(bytes, anchored,jxls,layout,false);
            XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes));
            try {
                checkShape(workbook,MAX_ROWS);
                return workbook;
            } catch (IOException | RuntimeException e) {
                try {
                    workbook.close();
                } catch (IOException closeFailure) {
                    e.addSuppressed(closeFailure);
                }
                throw e;
            }
        } catch (IOException | IllegalArgumentException | IllegalStateException e) {
            throw new IOException(label + "无效：" + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new IOException(label + "无法解析为普通 .xlsx 文件", e);
        }
    }

    /**
     * Permissive yet hardened preflight for uploaded data workbooks (including SAP ALV, ERP and WPS exports).
     * Allows standard benign OOXML parts (directories, tables, metadata, customXml, drawings, media, comments,
     * charts, printer settings, cell hyperlinks) while strictly blocking XXE, zip bombs, path traversal,
     * VBA macros, OLE embeddings, ActiveX controls and external workbook links.
     */
    private static Limits preflightData(byte[] bytes) throws IOException {
        XMLInputFactory xml = XMLInputFactory.newDefaultFactory();
        xml.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        xml.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        Set<String> seen = new HashSet<>();
        Set<String> seenLower = new HashSet<>();
        Limits limits = new Limits();
        limits.data = true;
        int maxPart = 150_000_000, maxExpanded = 300_000_000;
        try (ZipFile zip = ZipFile.builder().setByteArray(bytes).get()) {
            var entries = zip.getEntries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                if (name == null || name.isBlank() || name.startsWith("/") || name.startsWith("\\")
                        || name.contains("..") || name.contains("\\")) {
                    throw new IOException("工作簿包含非法路径");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                if (!seen.add(name) || seen.size() > DATA_MAX_PARTS) {
                    throw new IOException("工作簿部件数量超过上限或存在重复部件");
                }
                seenLower.add(lower);
                if (isDangerousDataPart(lower)) {
                    throw new IOException("不支持含宏、嵌入对象、ActiveX 或外部工作簿链接的 .xlsx 文件");
                }
                if (entry.getSize() > maxPart) throw new IOException("工作簿单个部件解压超过上限");
                int remaining = Math.min(maxPart, maxExpanded - limits.expanded);
                try (var input = new ZipArchiveThresholdInputStream(zip.getInputStream(entry));
                     var checked = new java.util.zip.CheckedInputStream(input, new java.util.zip.CRC32());
                     var part = BoundedInputStream.builder().setInputStream(checked).setMaxCount(remaining + 1L).get()) {
                    if (isXmlDataPart(lower)) inspectDataXml(xml, lower, part, limits);
                    else part.transferTo(java.io.OutputStream.nullOutputStream());
                    if (part.getCount() > remaining) throw new IOException("工作簿解压超过上限");
                    if (part.getCount() != entry.getSize() || checked.getChecksum().getValue() != entry.getCrc())
                        throw new IOException("工作簿部件损坏");
                    limits.expanded += (int) part.getCount();
                }
            }
        } catch (XMLStreamException e) {
            throw new IOException("工作簿 XML 非法", e);
        }
        if (!limits.xlsx || !seenLower.contains("[content_types].xml") || !seenLower.contains("xl/workbook.xml")) {
            throw new IOException("仅支持非宏标准 .xlsx 格式，不支持加密或损坏文件");
        }
        return limits;
    }

    private static boolean isDangerousDataPart(String lower) {
        return lower.contains("vbaproject") || lower.contains("vbadata")
                || lower.startsWith("xl/embeddings/") || lower.contains("/embeddings/")
                || lower.startsWith("xl/activex/") || lower.contains("/activex/")
                || lower.startsWith("xl/externallinks/") || lower.contains("/externallinks/")
                || lower.startsWith("xl/macrosheets/") || lower.startsWith("xl/dialogsheets/");
    }

    private static boolean isXmlDataPart(String lower) {
        return lower.endsWith(".xml") || lower.endsWith(".rels") || lower.endsWith(".vml");
    }

    private static void inspectDataXml(XMLInputFactory factory, String lower, InputStream part, Limits limits)
            throws XMLStreamException, IOException {
        XMLStreamReader reader = factory.createXMLStreamReader(part);
        boolean sheet = lower.startsWith("xl/worksheets/") && lower.endsWith(".xml");
        boolean contentTypes = "[content_types].xml".equals(lower);
        boolean rels = lower.endsWith(".rels");
        int nodes = 0, depth = 0, rows = 0, column = 0;
        try {
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.DTD || event == XMLStreamConstants.ENTITY_REFERENCE) {
                    throw new IOException("工作簿 XML 不允许 DTD 或实体引用");
                }
                if (event == XMLStreamConstants.END_ELEMENT) depth--;
                if (event != XMLStreamConstants.START_ELEMENT) continue;
                if (++nodes > 32_000_000 || ++depth > 64) throw new IOException("工作簿 XML 结构超过上限");
                String tag = reader.getLocalName();
                if (sheet && "f".equals(tag)) limits.formulas = true;
                if (sheet && "c".equals(tag)) {
                    if (++limits.cells > TabularReader.MAX_CELLS) throw new IOException("工作簿单元格超过上限");
                    String ref = reader.getAttributeValue(null, "r");
                    column = ref == null ? column + 1 : new org.apache.poi.ss.util.CellReference(ref).getCol() + 1;
                    if (column < 1 || column > DATA_MAX_COLS) throw new IOException("工作表最大列数为 " + DATA_MAX_COLS);
                }
                if (sheet && "row".equals(tag)) {
                    String row = reader.getAttributeValue(null, "r");
                    int max = TabularReader.MAX_ROWS + 100;
                    if (++rows > max || row != null && Integer.parseInt(row) > max) throw new IOException("工作表行数超过上限");
                    column = 0;
                }
                if (contentTypes && "Override".equals(tag)) {
                    String partName = reader.getAttributeValue(null, "PartName");
                    String contentType = reader.getAttributeValue(null, "ContentType");
                    if (contentType != null && contentType.toLowerCase(java.util.Locale.ROOT).contains("macroenabled")) {
                        throw new IOException("只接受非宏 .xlsx 工作簿");
                    }
                    if (partName != null && (partName.equalsIgnoreCase("/xl/workbook.xml") || partName.equalsIgnoreCase("xl/workbook.xml"))) {
                        if (!XLSX_TYPE.equalsIgnoreCase(contentType)) {
                            throw new IOException("只接受非宏 .xlsx 工作簿");
                        }
                        limits.xlsx = true;
                    }
                }
                if (rels && "Relationship".equals(tag)) {
                    String type = reader.getAttributeValue(null, "Type");
                    String mode = reader.getAttributeValue(null, "TargetMode");
                    if (type != null) {
                        String shortType = type.substring(type.lastIndexOf('/') + 1);
                        if (DANGEROUS_RELS.contains(shortType)) {
                            throw new IOException("不支持含宏、嵌入对象、ActiveX 或外部工作簿链接的 .xlsx 文件");
                        }
                    }
                    if (mode != null && !"Internal".equalsIgnoreCase(mode) && !HYPERLINK_REL.equals(type)) {
                        throw new IOException("工作簿包含不受支持的外部关系");
                    }
                }
            }
        } finally {
            reader.close();
        }
    }

    private static void preflight(byte[] bytes, boolean anchored,boolean jxls,boolean layout,boolean data) throws IOException {
        XMLInputFactory xml = XMLInputFactory.newDefaultFactory();
        xml.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        xml.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        Set<String> seen = new HashSet<>();
        Limits limits = new Limits();
        limits.data=data;
        int maxPart=data?150_000_000:MAX_PART, maxExpanded=data?300_000_000:MAX_EXPANDED;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                String name = entry.getName();
                boolean printer = layout && name.matches("xl/printerSettings/printerSettings[0-9]+[.]bin");
                boolean chain = layout && name.equals("xl/calcChain.xml");
                if (!seen.add(name) || seen.size() > MAX_PARTS || entry.isDirectory() || !(printer || chain || allowedPart(name) || layout && name.matches("xl/media/image[0-9]+[.]jpe?g") || anchored && drawingPart(name) || jxls && notePart(name))) {
                    throw new IOException("只接受无外链、宏、嵌入对象和绘图的普通 .xlsx 文件");
                }
                if (entry.getSize() > maxPart) throw new IOException("工作簿单个部件解压超过上限");
                int remaining = Math.min(maxPart, maxExpanded - limits.expanded);
                byte[] part = zip.readNBytes(remaining + 1);
                if (part.length > remaining) throw new IOException("工作簿解压超过上限");
                limits.expanded += part.length;
                if (printer) { zip.closeEntry(); continue; }
                if (anchored && name.startsWith("xl/media/")) {
                    if(layout && name.matches(".*[.]jpe?g")){
                        if(part.length<4||part[0]!=(byte)255||part[1]!=(byte)216||part[2]!=(byte)255)throw new IOException("JPEG 图片无效");
                    }else if (part.length < 8 || part[0] != (byte)137 || part[1] != 'P' || part[2] != 'N' || part[3] != 'G') throw new IOException("只允许内嵌 PNG 图片");
                } else inspectXml(xml, name, part, limits, anchored,jxls,layout);
                zip.closeEntry();
            }
        } catch (XMLStreamException e) {
            throw new IOException("工作簿 XML 非法", e);
        }
        if (!limits.xlsx || !seen.containsAll(Set.of("[Content_Types].xml", "_rels/.rels", "xl/workbook.xml", "xl/_rels/workbook.xml.rels"))) {
            throw new IOException("仅支持普通 .xlsx 格式，不支持 .xls、.xlsm 或加密文件");
        }
    }

    private static boolean allowedPart(String name) {
        return name.equals("[Content_Types].xml") || name.equals("xl/workbook.xml")
                || REL_PARTS.contains(name) || DATA_PART.matcher(name).matches();
    }

    private static boolean drawingPart(String name) {
        return name.matches("xl/(drawings/drawing[0-9]+\\.xml|media/image[0-9]+\\.png|(?:worksheets/_rels/sheet|drawings/_rels/drawing)[0-9]+\\.xml\\.rels)");
    }

    private static boolean notePart(String n){return n.matches("xl/(?:comments[0-9]+\\.xml|comments/comment[0-9]+\\.xml|drawings/vmlDrawing[0-9]+\\.vml)");}
    private static void inspectXml(XMLInputFactory factory, String name, byte[] part, Limits limits, boolean anchored, boolean jxls, boolean layout)
            throws XMLStreamException, IOException {
        XMLStreamReader reader = factory.createXMLStreamReader(new ByteArrayInputStream(part));
        boolean sheet = name.startsWith("xl/worksheets/");
        int nodes = 0;
        int depth = 0;
        int rows = 0;
        try {
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.DTD || event == XMLStreamConstants.ENTITY_REFERENCE) {
                    throw new IOException("工作簿 XML 不允许 DTD 或实体引用");
                }
                if (event == XMLStreamConstants.END_ELEMENT) depth--;
                if (event != XMLStreamConstants.START_ELEMENT) continue;
                if (++nodes > (limits.data?32_000_000:650_000) || ++depth > 48) throw new IOException("工作簿 XML 结构超过上限");
                String tag = reader.getLocalName();
                if (sheet && "c".equals(tag) && ++limits.cells > (limits.data?TabularReader.MAX_CELLS:MAX_WORKBOOK_CELLS)) throw new IOException("工作簿单元格超过上限");
                if (sheet && "row".equals(tag) && ++rows > (limits.data?TabularReader.MAX_ROWS+100:MAX_ROWS)) throw new IOException("工作表行数超过上限");
                if ("[Content_Types].xml".equals(name) && "Override".equals(tag)
                        && "/xl/workbook.xml".equals(reader.getAttributeValue(null, "PartName"))) {
                    if (limits.xlsx || !XLSX_TYPE.equals(reader.getAttributeValue(null, "ContentType"))) {
                        throw new IOException("只接受非宏 .xlsx 工作簿");
                    }
                    limits.xlsx = true;
                }
                if (name.endsWith(".rels") && "Relationship".equals(tag)) {
                    String type = reader.getAttributeValue(null, "Type");
                    String target = reader.getAttributeValue(null, "Target");
                    String mode = reader.getAttributeValue(null, "TargetMode");
                    String officeRel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/";
                    boolean drawingRel = anchored && ((officeRel + "drawing").equals(type) || (officeRel + "image").equals(type));
                    boolean noteRel=jxls && ( (officeRel+"comments").equals(type) || (officeRel+"vmlDrawing").equals(type));
                    // Only the layout importer can discard local print drivers and Excel’s formula cache.
                    if (layout && target != null && (mode == null || mode.equals("Internal"))) {
                        if ((officeRel+"calcChain").equals(type) && name.equals("xl/_rels/workbook.xml.rels")
                                && target.equals("calcChain.xml")) continue;
                        if ((officeRel+"printerSettings").equals(type) && name.matches("xl/worksheets/_rels/sheet[0-9]+[.]xml[.]rels")
                                && target.matches("[.][.]/printerSettings/printerSettings[0-9]+[.]bin")) continue;
                    }
                    if (type == null || !(REL_TYPES.contains(type) || drawingRel || noteRel) || (mode != null && !"Internal".equals(mode)) || target == null) {
                        throw new IOException("工作簿包含外部或不受支持的关系");
                    }
                    String path = target.startsWith("/") ? target.substring(1)
                            : "_rels/.rels".equals(name) ? target : "xl/" + target;
                    if(noteRel){if(!name.matches("xl/worksheets/_rels/sheet[0-9]+\\.xml\\.rels") || !(target.startsWith("/xl/") || target.startsWith("../")) || !notePart(target.startsWith("/")?target.substring(1):"xl/"+target.substring(3)))throw new IOException("批注关系无效");}
                    else if (drawingRel) {
                        boolean image = type.endsWith("/image");
                        String prefix = image ? "media/image" : "drawings/drawing";
                        if (!name.startsWith(image ? "xl/drawings/_rels/" : "xl/worksheets/_rels/") || !target.matches("(?:/xl/|\\.\\./)" + prefix + "[0-9]+\\." + (image ? (layout?"(?:png|jpe?g)":"png") : "xml"))) throw new IOException("图片关系不符合受支持的内嵌格式");
                    } else if (!path.equals("xl/workbook.xml") && !DATA_PART.matcher(path).matches()) {
                        throw new IOException("工作簿关系指向不受支持的部件");
                    }
                }
            }
        } finally {
            reader.close();
        }
    }

    private static void checkShape(XSSFWorkbook workbook,int maxRows) throws IOException {
        checkShape(workbook,maxRows,MAX_SHEETS,MAX_COLS);
    }
    private static void checkShape(XSSFWorkbook workbook,int maxRows,int maxSheets,int maxCols) throws IOException {
        int count = workbook.getNumberOfSheets();
        if (count < 1 || count > maxSheets) throw new IOException("仅支持 1–" + maxSheets + " 张工作表");
        for (int i = 0; i < count; i++) {
            XSSFSheet sheet = workbook.getSheetAt(i);
            if (sheet.getLastRowNum() >= maxRows) throw new IOException("工作表最大行号为 " + maxRows);
            for (Row row : sheet) {
                if (row.getLastCellNum() > maxCols) throw new IOException("工作表最大列数为 " + maxCols);
            }
        }
    }

    /** Exactly three named sheets, with only optional static subtitle text in each A1. */
    static List<String> template(InputStream input) throws IOException {
        try (XSSFWorkbook workbook = open(input, "模板")) {
            if (workbook.getNumberOfSheets() != LETTER_SHEETS.size() || workbook.getNumberOfNames() != 0) {
                throw new IOException("模板须有且仅有「询证函、设备报表、往来明细」三张表，不允许定义名称");
            }
            List<String> subtitles = new ArrayList<>();
            for (int i = 0; i < LETTER_SHEETS.size(); i++) {
                XSSFSheet sheet = workbook.getSheetAt(i);
                if (!sheet.getSheetName().equals(LETTER_SHEETS.get(i)) || workbook.isSheetHidden(i)
                        || workbook.isSheetVeryHidden(i) || sheet.getNumMergedRegions() != 0
                        || !sheet.getDataValidations().isEmpty()
                        || sheet.getSheetConditionalFormatting().getNumConditionalFormattings() != 0) {
                    throw new IOException("模板须按顺序使用可见工作表「询证函、设备报表、往来明细」，不支持合并、条件格式或数据验证");
                }
                String subtitle = "";
                for (Row row : sheet) for (Cell cell : row) {
                    if (cell.getCellType() == CellType.BLANK) continue;
                    if (row.getRowNum() != 0 || cell.getColumnIndex() != 0 || cell.getCellType() != CellType.STRING
                            || cell.getStringCellValue().length() > 80 || cell.getStringCellValue().matches("(?s).*\\p{Cc}.*")) {
                        throw new IOException("模板「" + sheet.getSheetName() + "」仅允许 A1 的 80 字符以内单行静态副标题");
                    }
                    subtitle = cell.getStringCellValue().strip();
                }
                subtitles.add(subtitle);
            }
            return List.copyOf(subtitles);
        }
    }

    private static final class Limits {
        private int expanded;
        private int cells;
        private boolean xlsx,data,formulas;
    }
}
