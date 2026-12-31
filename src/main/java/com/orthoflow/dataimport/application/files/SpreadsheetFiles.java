package com.orthoflow.dataimport.application.files;

import com.orthoflow.dataimport.application.ImportException;
import com.orthoflow.dataimport.application.files.Sheet.Line;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.poifs.filesystem.DirectoryNode;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** Excel (.xlsx, .xlsm, .xls, the XML of Excel 2003), OpenDocument (.ods), and the tables of a Word document. */
final class SpreadsheetFiles {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private SpreadsheetFiles() {
    }

    // ── .xlsx, read as a stream: a workbook held whole takes twenty times its size in memory ──

    static List<Sheet> xlsx(byte[] b) throws Exception {
        try (OPCPackage pkg = OPCPackage.open(new ByteArrayInputStream(b))) {
            XSSFReader reader = new XSSFReader(pkg);
            ReadOnlySharedStringsTable strings = new ReadOnlySharedStringsTable(pkg);
            StylesTable styles = reader.getStylesTable();
            boolean from1904;
            try (InputStream workbook = reader.getWorkbookData()) {
                String head = new String(workbook.readNBytes(8_000), StandardCharsets.UTF_8);
                from1904 = head.matches("(?s).*date1904=\"(1|true)\".*");
            }
            List<Sheet> sheets = new ArrayList<>();
            XSSFReader.SheetIterator it = (XSSFReader.SheetIterator) reader.getSheetsData();
            while (it.hasNext() && sheets.size() < 30) {
                try (InputStream in = it.next()) {
                    SheetHandler handler = new SheetHandler(strings, styles, from1904);
                    XMLReader xml = XMLHelper.newXMLReader();
                    xml.setContentHandler(handler);
                    try {
                        xml.parse(new InputSource(in));
                    } catch (Enough read) {
                        // As many lines as an import takes; the count is refused by the caller.
                    }
                    sheets.add(new Sheet(it.getSheetName(), handler.lines));
                }
            }
            return sheets;
        }
    }

    private static final class Enough extends SAXException {
    }

    private static final class SheetHandler extends DefaultHandler {
        private final ReadOnlySharedStringsTable strings;
        private final StylesTable styles;
        private final boolean from1904;
        private final List<Line> lines = new ArrayList<>();
        private final StringBuilder value = new StringBuilder();
        private List<String> row;
        private int number;
        private int column;
        private String type;
        private int style;
        private boolean reading;
        private boolean phonetic;

        SheetHandler(ReadOnlySharedStringsTable strings, StylesTable styles, boolean from1904) {
            this.strings = strings;
            this.styles = styles;
            this.from1904 = from1904;
        }

        @Override
        public void startElement(String uri, String local, String qName, Attributes a) {
            switch (local.isEmpty() ? qName : local) {
                case "row" -> {
                    row = new ArrayList<>();
                    number = a.getValue("r") == null ? number + 1 : Integer.parseInt(a.getValue("r"));
                    column = -1;
                }
                case "c" -> {
                    String at = a.getValue("r");
                    column = at == null ? column + 1 : new CellReference(at).getCol();
                    type = a.getValue("t") == null ? "n" : a.getValue("t");
                    style = a.getValue("s") == null ? -1 : Integer.parseInt(a.getValue("s"));
                    value.setLength(0);
                }
                case "v" -> reading = true;
                case "t" -> reading = !phonetic;
                case "rPh" -> phonetic = true;
                default -> {
                }
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if (reading) value.append(ch, start, length);
        }

        @Override
        public void endElement(String uri, String local, String qName) throws SAXException {
            switch (local.isEmpty() ? qName : local) {
                case "v", "t" -> reading = false;
                case "rPh" -> phonetic = false;
                case "c" -> {
                    if (row == null || column < 0 || column >= FileTables.MAX_COLUMNS) return;
                    while (row.size() < column) row.add("");
                    row.add(FileTables.clean(text()));
                }
                case "row" -> {
                    lines.add(new Line(number, row));
                    if (lines.size() > FileTables.READ_ROWS) throw new Enough();
                }
                default -> {
                }
            }
        }

        private String text() {
            String v = value.toString();
            if (v.isEmpty()) return "";
            switch (type) {
                case "s":
                    return strings.getItemAt(Integer.parseInt(v.strip())).getString();
                case "b":
                    return v.equals("1") ? "Oui" : "Non";
                case "e":
                    return "";
                case "n":
                    break;
                default:
                    return v;
            }
            double d;
            try {
                d = Double.parseDouble(v);
            } catch (NumberFormatException e) {
                return v;
            }
            XSSFCellStyle s = style < 0 ? null : styles.getStyleAt(style);
            return s == null ? number(d, null)
                    : DateUtil.isADateFormat(s.getDataFormat(), s.getDataFormatString()) && DateUtil.isValidExcelDate(d)
                    ? date(d, from1904) : number(d, s.getDataFormatString());
        }
    }

    /**
     * A figure as text. A format of zeros ("0000000000") is how a phone number keeps its first one. Three
     * decimals are written with a fourth, so 1.250 in a cell is never taken for one thousand two hundred and fifty.
     */
    private static String number(double d, String format) {
        String s = BigDecimal.valueOf(d).stripTrailingZeros().toPlainString();
        if (s.matches("-?\\d+\\.\\d{3}")) return s + "0";
        if (format != null && format.matches("0{2,}") && s.matches("\\d+") && s.length() < format.length()) {
            return "0".repeat(format.length() - s.length()) + s;
        }
        return s;
    }

    /** ISO, so it is read back without wondering which number is the month. A time alone is a fraction of a day. */
    private static String date(double d, boolean from1904) {
        LocalDateTime at = DateUtil.getLocalDateTime(d, from1904, true);
        if (d < 1) return at.toLocalTime().format(TIME);
        return d == Math.floor(d) ? at.toLocalDate().toString() : at.toLocalDate() + " " + at.toLocalTime().format(TIME);
    }

    // ── .xls ──

    static List<Sheet> old(byte[] b) throws Exception {
        try (POIFSFileSystem files = new POIFSFileSystem(new ByteArrayInputStream(b))) {
            DirectoryNode root = files.getRoot();
            if (root.hasEntry("EncryptedPackage")) throw new ImportException("protected");
            if (root.hasEntry("WordDocument")) throw new ImportException("oldWord");
            if (!root.hasEntry("Workbook") && !root.hasEntry("Book") && !root.hasEntry("WORKBOOK") && !root.hasEntry("BOOK")) {
                throw new ImportException("unreadable");
            }
            try (HSSFWorkbook workbook = new HSSFWorkbook(files)) {
                boolean from1904 = workbook.getInternalWorkbook().isUsing1904DateWindowing();
                List<Sheet> sheets = new ArrayList<>();
                for (int i = 0; i < Math.min(workbook.getNumberOfSheets(), 30); i++) {
                    List<Line> lines = new ArrayList<>();
                    for (Row row : workbook.getSheetAt(i)) {
                        List<String> cells = new ArrayList<>();
                        for (int c = 0; c < Math.min(row.getLastCellNum(), FileTables.MAX_COLUMNS); c++) {
                            cells.add(FileTables.clean(text(row.getCell(c), from1904)));
                        }
                        lines.add(new Line(row.getRowNum() + 1, cells));
                        if (lines.size() > FileTables.READ_ROWS) break;
                    }
                    sheets.add(new Sheet(workbook.getSheetName(i), lines));
                }
                return sheets;
            }
        } catch (EncryptedDocumentException e) {
            throw new ImportException("protected");
        }
    }

    private static String text(Cell cell, boolean from1904) {
        if (cell == null) return "";
        CellType type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
        return switch (type) {
            case STRING -> cell.getStringCellValue();
            case BOOLEAN -> cell.getBooleanCellValue() ? "Oui" : "Non";
            case NUMERIC -> DateUtil.isCellDateFormatted(cell) ? date(cell.getNumericCellValue(), from1904)
                    : number(cell.getNumericCellValue(), cell.getCellStyle().getDataFormatString());
            default -> "";
        };
    }

    // ── OpenDocument, and the XML Excel 2003 (and much old software) writes ──

    private static XMLStreamReader stream(InputStream in, String text) throws Exception {
        XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return in != null ? factory.createXMLStreamReader(in) : factory.createXMLStreamReader(new StringReader(text));
    }

    static List<Sheet> ods(InputStream content) throws Exception {
        List<Sheet> sheets = new ArrayList<>();
        XMLStreamReader x = stream(content, null);
        List<Line> lines = new ArrayList<>();
        List<String> row = new ArrayList<>();
        String name = "";
        StringBuilder text = null;
        String typed = null;
        int number = 0, rows = 1, columns = 1;
        while (x.hasNext()) {
            int event = x.next();
            if (event == XMLStreamConstants.CHARACTERS && text != null) {
                text.append(x.getText());
            } else if (event == XMLStreamConstants.START_ELEMENT) {
                switch (x.getLocalName()) {
                    case "table" -> {
                        name = attribute(x, "name", "");
                        lines = new ArrayList<>();
                        number = 0;
                    }
                    case "table-row" -> {
                        row = new ArrayList<>();
                        rows = Integer.parseInt(attribute(x, "number-rows-repeated", "1"));
                    }
                    case "table-cell", "covered-table-cell" -> {
                        columns = Integer.parseInt(attribute(x, "number-columns-repeated", "1"));
                        text = new StringBuilder();
                        typed = typed(x);
                    }
                    case "p" -> {
                        if (text != null && !text.isEmpty()) text.append(' ');
                    }
                    case "annotation" -> skip(x);
                    default -> {
                    }
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                switch (x.getLocalName()) {
                    case "table-cell", "covered-table-cell" -> {
                        String value = FileTables.clean(typed != null ? typed : text == null ? "" : text.toString());
                        for (int i = 0; i < columns && row.size() < FileTables.MAX_COLUMNS; i++) row.add(value);
                        text = null;
                    }
                    case "table-row" -> {
                        number++;
                        boolean blank = row.stream().allMatch(String::isBlank);
                        if (!blank) {
                            for (int i = 0; i < Math.min(rows, 1000); i++) lines.add(new Line(number + i, row));
                        }
                        number += rows - 1;
                    }
                    case "table" -> sheets.add(new Sheet(name, lines));
                    default -> {
                    }
                }
                if (lines.size() > FileTables.READ_ROWS && x.getLocalName().equals("table-row")) {
                    sheets.add(new Sheet(name, lines));
                    return sheets;
                }
            }
        }
        return sheets;
    }

    /** The cell's own value where its text depends on how it is shown; null to take the text. */
    private static String typed(XMLStreamReader x) {
        switch (attribute(x, "value-type", "")) {
            case "date":
                String date = attribute(x, "date-value", "");
                return date.length() > 16 ? date.substring(0, 16).replace('T', ' ') : date.replace('T', ' ');
            case "time":
                Duration t = Duration.parse(attribute(x, "time-value", "PT0S"));
                return "%02d:%02d".formatted(t.toHours(), t.toMinutesPart());
            case "float", "currency":
                return number(Double.parseDouble(attribute(x, "value", "0")), null);
            default:
                return null;
        }
    }

    /** Past an element and all it holds (a comment pinned to a cell is not the cell's text). */
    private static void skip(XMLStreamReader x) throws Exception {
        for (int depth = 1; depth > 0 && x.hasNext(); ) {
            int event = x.next();
            if (event == XMLStreamConstants.START_ELEMENT) depth++;
            if (event == XMLStreamConstants.END_ELEMENT) depth--;
        }
    }

    private static String attribute(XMLStreamReader x, String name, String otherwise) {
        for (int i = 0; i < x.getAttributeCount(); i++) {
            if (x.getAttributeLocalName(i).equals(name)) return x.getAttributeValue(i);
        }
        return otherwise;
    }

    static List<Sheet> xml2003(String text) throws Exception {
        List<Sheet> sheets = new ArrayList<>();
        XMLStreamReader x = stream(null, text.substring(text.indexOf('<')));
        List<Line> lines = new ArrayList<>();
        List<String> row = new ArrayList<>();
        String name = "";
        String type = "";
        StringBuilder data = null;
        int number = 0;
        while (x.hasNext()) {
            int event = x.next();
            if (event == XMLStreamConstants.CHARACTERS && data != null) {
                data.append(x.getText());
            } else if (event == XMLStreamConstants.START_ELEMENT) {
                switch (x.getLocalName()) {
                    case "Worksheet" -> {
                        name = attribute(x, "Name", "");
                        lines = new ArrayList<>();
                        number = 0;
                    }
                    case "Row" -> {
                        row = new ArrayList<>();
                        number = Integer.parseInt(attribute(x, "Index", String.valueOf(number + 1)));
                    }
                    case "Cell" -> {
                        int index = Math.min(Integer.parseInt(attribute(x, "Index", String.valueOf(row.size() + 1))), FileTables.MAX_COLUMNS);
                        while (row.size() < index - 1) row.add("");
                    }
                    case "Data" -> {
                        type = attribute(x, "Type", "String");
                        data = new StringBuilder();
                    }
                    default -> {
                    }
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                switch (x.getLocalName()) {
                    case "Data" -> {
                        String v = data == null ? "" : data.toString().strip();
                        if (type.equals("DateTime")) {
                            v = v.replaceFirst("T00:00(:00(\\.0+)?)?$", "").replace('T', ' ');
                            if (v.length() > 16) v = v.substring(0, 16);
                        }
                        if (row.size() < FileTables.MAX_COLUMNS) row.add(FileTables.clean(v));
                        data = null;
                        type = "";
                    }
                    case "Row" -> lines.add(new Line(number, row));
                    case "Worksheet" -> sheets.add(new Sheet(name, lines));
                    default -> {
                    }
                }
                if (lines.size() > FileTables.READ_ROWS && x.getLocalName().equals("Row")) {
                    sheets.add(new Sheet(name, lines));
                    return sheets;
                }
            }
        }
        return sheets;
    }

    // ── Word ──

    /** The document's tables. Those of the same width are one list, cut by the pages. */
    static List<Sheet> docx(byte[] b) throws Exception {
        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(b))) {
            List<Sheet> sheets = new ArrayList<>();
            List<Integer> widths = new ArrayList<>();
            int number = 0;
            for (XWPFTable table : document.getTables()) {
                List<Line> lines = new ArrayList<>();
                for (XWPFTableRow row : table.getRows()) {
                    lines.add(new Line(++number, row.getTableCells().stream().limit(FileTables.MAX_COLUMNS)
                            .map(c -> FileTables.clean(c.getText().replaceAll("\\s+", " "))).toList()));
                }
                if (lines.isEmpty()) continue;
                int width = lines.get(0).cells().size();
                int same = widths.indexOf(width);
                if (same >= 0) {
                    sheets.get(same).lines().addAll(lines);
                } else {
                    sheets.add(new Sheet("", lines));
                    widths.add(width);
                }
            }
            if (sheets.isEmpty()) throw new ImportException("noTable");
            return sheets;
        }
    }
}
