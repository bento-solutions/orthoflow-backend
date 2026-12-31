package com.orthoflow.dataimport.application.files;

import com.orthoflow.dataimport.application.ImportException;
import com.orthoflow.dataimport.application.files.Sheet.Line;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Reads whatever file a clinic has into tables of text: Excel (new and old), OpenDocument, CSV and
 * other text, a phone's or Google's contacts (.vcf), a calendar (.ics), and the tables of a Word
 * document, a web page or a PDF.
 *
 * <p>The type is decided from the bytes, not the name: old dental software often writes a web page
 * and calls it ".xls". A file that cannot be read is refused with what to do instead.
 */
public final class FileTables {

    /** Lines of data one file may hold. */
    public static final int MAX_ROWS = 10_000;
    static final int MAX_COLUMNS = 100;
    static final int MAX_CELL = 5_000;
    /** What a zipped file (xlsx, ods, docx) may unpack to, its pictures left out. */
    private static final long MAX_UNPACKED = 80L * 1024 * 1024;
    /** Lines read before giving up: the limit, and room for titles above the table. */
    static final int READ_ROWS = MAX_ROWS + 60;

    /** Reading a large workbook takes memory; two at a time is what a small server bears. */
    private static final Semaphore READING = new Semaphore(2);

    private FileTables() {
    }

    /** @param zone the clinic's, in which a calendar's times are written */
    public static List<Sheet> read(String fileName, byte[] bytes, ZoneId zone) {
        if (bytes == null || bytes.length == 0) throw new ImportException("emptyFile");
        READING.acquireUninterruptibly();
        try {
            List<Sheet> sheets = new ArrayList<>();
            for (Sheet sheet : parse(fileName == null ? "" : fileName.toLowerCase(Locale.ROOT), bytes, zone)) {
                List<Line> lines = sheet.lines().stream().filter(l -> !l.blank()).toList();
                if (!lines.isEmpty()) sheets.add(new Sheet(sheet.name(), lines));
            }
            if (sheets.isEmpty()) throw new ImportException("emptyFile");
            return sheets;
        } catch (ImportException e) {
            throw e;
        } catch (Exception | StackOverflowError e) {
            throw new ImportException("unreadable");
        } finally {
            READING.release();
        }
    }

    private static List<Sheet> parse(String name, byte[] b, ZoneId zone) throws Exception {
        if (starts(b, 0x50, 0x4B, 0x03, 0x04)) return zipped(b);
        if (starts(b, 0xD0, 0xCF, 0x11, 0xE0)) return SpreadsheetFiles.old(b);
        if (starts(b, '%', 'P', 'D', 'F')) return PdfTables.read(b);
        if (starts(b, 0xFF, 0xD8, 0xFF) || starts(b, 0x89, 'P', 'N', 'G') || starts(b, 'G', 'I', 'F', '8')
                || (b.length > 12 && new String(b, 4, 4, StandardCharsets.ISO_8859_1).equals("ftyp"))) {
            throw new ImportException("picture");
        }
        if (b.length > 24 && new String(b, 4, 15, StandardCharsets.ISO_8859_1).startsWith("Standard ")) throw new ImportException("database");
        String text = TextFiles.decode(b);
        if (text.indexOf('\0') >= 0) throw new ImportException(isDatabase(name) ? "database" : "unreadable");
        String head = text.substring(0, Math.min(text.length(), 4000)).stripLeading().toUpperCase(Locale.ROOT);
        if (head.startsWith("BEGIN:VCARD")) return ContactFiles.vcard(text);
        if (head.startsWith("BEGIN:VCALENDAR")) return ContactFiles.calendar(text, zone);
        if (head.startsWith("{\\RTF")) throw new ImportException("oldWord");
        if (head.contains("OFFICE:SPREADSHEET")) return SpreadsheetFiles.xml2003(text);
        if (head.contains("<TABLE") || head.contains("<HTML") || head.contains("<!DOCTYPE HTML")) return TextFiles.html(text);
        if (isDatabase(name)) throw new ImportException("database");
        return TextFiles.csv(text);
    }

    private static boolean isDatabase(String name) {
        return name.matches(".*\\.(sql|bak|mdb|accdb|db|dbf|fdb|gdb|sqlite3?|dump|backup)$");
    }

    private static List<Sheet> zipped(byte[] b) throws Exception {
        Set<String> names = new HashSet<>();
        String mimetype = "";
        long unpacked = 0;
        byte[] buffer = new byte[16 * 1024];
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(b))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                names.add(entry.getName());
                if (names.size() > 5000) throw new ImportException("tooBig");
                if (entry.getName().equals("mimetype")) mimetype = new String(zip.readNBytes(200), StandardCharsets.US_ASCII);
                boolean xml = entry.getName().endsWith(".xml");
                for (int n = zip.read(buffer); n >= 0; n = zip.read(buffer)) {
                    if (xml) unpacked += n;
                    if (unpacked > MAX_UNPACKED) throw new ImportException("tooBig");
                    if (!xml) break;
                }
            }
        } catch (IOException damaged) {
            throw new ImportException("unreadable");
        }
        if (names.contains("xl/workbook.xml")) return SpreadsheetFiles.xlsx(b);
        if (names.contains("word/document.xml")) return SpreadsheetFiles.docx(b);
        if (mimetype.contains("opendocument.spreadsheet")) return SpreadsheetFiles.ods(entry(b, "content.xml"));
        if (names.contains("xl/workbook.bin")) throw new ImportException("binaryExcel");
        if (names.stream().anyMatch(n -> n.endsWith(".iwa"))) throw new ImportException("numbers");
        throw new ImportException("archive");
    }

    private static InputStream entry(byte[] b, String name) throws IOException {
        ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(b));
        for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
            if (entry.getName().equals(name)) return zip;
        }
        throw new ImportException("unreadable");
    }

    private static boolean starts(byte[] b, int... magic) {
        if (b.length < magic.length) return false;
        for (int i = 0; i < magic.length; i++) {
            if ((b[i] & 0xFF) != magic[i]) return false;
        }
        return true;
    }

    /** A cell tidied: one kind of space, none around, and nothing where a program wrote "no value". */
    static String clean(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("[\\u00A0\\u202F\\u2007\\u200B-\\u200F\\u202A-\\u202E\\uFEFF]", " ").replaceAll("[ \\t]+", " ").strip();
        s = latinDigits(s);
        if (s.length() > 1 && s.charAt(0) == '\'' && "=+-@0123456789".indexOf(s.charAt(1)) >= 0) s = s.substring(1);
        if (s.matches("(?i)-+|–|—|_+|n/?a|#n/a|#ref!|#value!|#valeur!|null|nan|\\?+|\\.+")) return "";
        return s.length() > MAX_CELL ? s.substring(0, MAX_CELL) : s;
    }

    /** ٠١٢٣ and ۰۱۲۳ as 0123. */
    private static String latinDigits(String s) {
        StringBuilder out = null;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            int digit = ch >= '\u0660' && ch <= '\u0669' ? ch - '\u0660' : ch >= '\u06F0' && ch <= '\u06F9' ? ch - '\u06F0' : -1;
            if (digit < 0) continue;
            if (out == null) out = new StringBuilder(s);
            out.setCharAt(i, (char) ('0' + digit));
        }
        return out == null ? s : out.toString();
    }
}
