package com.orthoflow.assistant.application;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/** The text a file carries by itself, and its pages as pictures when it has none. */
final class FileText {

    static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    /** What is kept of one file. */
    static final int MAX_CHARS = 200_000;
    private static final int MAX_SHEET_BYTES = 5 * 1024 * 1024;
    /** Under this many characters a page, a PDF is taken for a scan. */
    private static final int SCANNED_BELOW = 40;

    enum Kind { PDF, SHEET, TEXT, PICTURE, OTHER }

    /** @param text null when the file has none of its own, or could not be read */
    record Read(Kind kind, String text, int pages, boolean cut) {
        boolean hasText() {
            return text != null && !text.isBlank();
        }

        boolean needsEyes() {
            return kind == Kind.PICTURE || (kind == Kind.PDF && pages > 0 && (text == null || text.strip().length() < SCANNED_BELOW * pages));
        }
    }

    private FileText() {
    }

    /** The type decided from the bytes; null when it is not one the assistant takes. */
    static String sniff(byte[] b, String name) {
        try {
            return com.orthoflow.storage.application.service.FileService.sniff(b);
        } catch (RuntimeException notAPictureOrPdf) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (b.length >= 4 && b[0] == 'P' && b[1] == 'K' && lower.endsWith(".xlsx")) return XLSX;
            boolean csv = lower.endsWith(".csv");
            if ((csv || lower.endsWith(".txt")) && decode(b).indexOf('\0') < 0) return csv ? "text/csv" : "text/plain";
            return null;
        }
    }

    static Kind kind(String contentType) {
        if (contentType == null) return Kind.OTHER;
        if (contentType.startsWith("application/pdf")) return Kind.PDF;
        if (contentType.startsWith(XLSX)) return Kind.SHEET;
        if (contentType.startsWith("text/")) return Kind.TEXT;
        return contentType.startsWith("image/") ? Kind.PICTURE : Kind.OTHER;
    }

    static Read read(byte[] content, String contentType) {
        Kind kind = kind(contentType);
        try {
            return switch (kind) {
                case PDF -> pdf(content);
                case SHEET -> cut(kind, sheet(content), 0);
                case TEXT -> cut(kind, decode(content), 0);
                default -> new Read(kind, null, 0, false);
            };
        } catch (Exception damagedOrProtected) {
            return new Read(kind, null, 0, false);
        }
    }

    static Read cut(Kind kind, String text, int pages) {
        boolean cut = text.length() > MAX_CHARS;
        return new Read(kind, cut ? text.substring(0, MAX_CHARS) : text, pages, cut);
    }

    /** The first pages as JPEG data URIs, for a model that reads pictures. */
    static List<String> pictures(byte[] content, String contentType, int maxPages) throws IOException {
        if (kind(contentType) == Kind.PICTURE) {
            return List.of("data:" + contentType + ";base64," + Base64.getEncoder().encodeToString(content));
        }
        List<String> out = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(content)) {
            PDFRenderer renderer = new PDFRenderer(document);
            for (int i = 0; i < Math.min(maxPages, document.getNumberOfPages()); i++) {
                // A page's size comes from the file: a huge one is drawn smaller, never at 150 dpi.
                float longest = Math.max(document.getPage(i).getCropBox().getWidth(), document.getPage(i).getCropBox().getHeight());
                BufferedImage image = renderer.renderImage(i, Math.min(150 / 72f, 2000 / Math.max(1, longest)), ImageType.RGB);
                ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
                ImageIO.write(image, "jpg", jpeg);
                out.add("data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg.toByteArray()));
            }
        }
        return out;
    }

    private static Read pdf(byte[] content) throws IOException {
        try (PDDocument document = Loader.loadPDF(content)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return cut(Kind.PDF, stripper.getText(document).strip(), document.getNumberOfPages());
        }
    }

    private static String sheet(byte[] content) throws IOException {
        if (content.length > MAX_SHEET_BYTES) throw new IOException("too large");
        StringBuilder out = new StringBuilder();
        DataFormatter format = new DataFormatter(Locale.ROOT);
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(content))) {
            for (Sheet sheet : workbook) {
                out.append("--- ").append(sheet.getSheetName()).append(" ---\n");
                for (Row row : sheet) {
                    List<String> cells = new ArrayList<>();
                    for (Cell cell : row) cells.add(format.formatCellValue(cell).strip());
                    out.append(String.join(" | ", cells)).append('\n');
                    if (out.length() > MAX_CHARS) return out.toString();
                }
            }
        }
        return out.toString();
    }

    private static String decode(byte[] content) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException e) {
            return new String(content, java.nio.charset.Charset.forName("windows-1252"));
        }
    }
}
