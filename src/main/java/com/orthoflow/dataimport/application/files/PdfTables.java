package com.orthoflow.dataimport.application.files;

import com.orthoflow.dataimport.application.ImportException;
import com.orthoflow.dataimport.application.files.Sheet.Line;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * The list printed in a PDF. A PDF has no cells, only words at places: words on one height make a line,
 * and the white strips that run down (almost) every line are what separates the columns.
 */
final class PdfTables {

    private static final int MAX_PAGES = 400;

    private PdfTables() {
    }

    private record Piece(float from, float to, String text) {
        float middle() {
            return (from + to) / 2;
        }
    }

    private record Row(float y, float height, List<Piece> pieces) {
    }

    static List<Sheet> read(byte[] b) throws IOException {
        try (PDDocument document = Loader.loadPDF(b)) {
            if (document.getNumberOfPages() > MAX_PAGES) throw new ImportException("tooBig");
            List<List<Row>> pages = new ArrayList<>();
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                Glyphs glyphs = new Glyphs();
                glyphs.setSortByPosition(true);
                glyphs.setStartPage(page);
                glyphs.setEndPage(page);
                glyphs.getText(document);
                pages.add(rows(glyphs.all));
            }
            if (pages.stream().allMatch(List::isEmpty)) throw new ImportException("scannedPdf");
            return List.of(new Sheet("", table(pages)));
        } catch (InvalidPasswordException e) {
            throw new ImportException("protected");
        }
    }

    private static final class Glyphs extends PDFTextStripper {
        private final List<TextPosition> all = new ArrayList<>();

        Glyphs() throws IOException {
        }

        @Override
        protected void processTextPosition(TextPosition text) {
            if (text.getUnicode() != null && !text.getUnicode().isBlank()) all.add(text);
        }
    }

    private static List<Row> rows(List<TextPosition> glyphs) {
        List<TextPosition> sorted = new ArrayList<>(glyphs);
        sorted.sort(Comparator.comparingDouble(TextPosition::getYDirAdj));
        List<Row> rows = new ArrayList<>();
        List<TextPosition> line = new ArrayList<>();
        for (TextPosition g : sorted) {
            if (!line.isEmpty() && g.getYDirAdj() - line.get(0).getYDirAdj() > Math.max(2, line.get(0).getFontSizeInPt() * 0.4)) {
                rows.add(row(line));
                line = new ArrayList<>();
            }
            line.add(g);
        }
        if (!line.isEmpty()) rows.add(row(line));
        return rows;
    }

    /** The line's text cut where the space between two letters is wider than a space between two words. */
    private static Row row(List<TextPosition> line) {
        line.sort(Comparator.comparingDouble(TextPosition::getXDirAdj));
        List<Piece> pieces = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        float from = 0, to = 0, size = 0;
        for (TextPosition g : line) {
            float font = Math.max(4, g.getFontSizeInPt());
            float gap = g.getXDirAdj() - to;
            if (!text.isEmpty() && gap > font * 0.75) {
                pieces.add(new Piece(from, to, text.toString()));
                text.setLength(0);
            } else if (!text.isEmpty() && gap > font * 0.16) {
                text.append(' ');
            }
            if (text.isEmpty()) from = g.getXDirAdj();
            text.append(g.getUnicode());
            to = g.getXDirAdj() + g.getWidthDirAdj();
            size = Math.max(size, font);
        }
        pieces.add(new Piece(from, to, text.toString()));
        return new Row(line.get(0).getYDirAdj(), size, pieces);
    }

    private static List<Line> table(List<List<Row>> pages) {
        List<Row> all = pages.stream().flatMap(List::stream).toList();
        int most = all.stream().mapToInt(r -> r.pieces().size()).max().orElse(1);
        // Titles and page numbers have a piece or two; the lines of the list have most of theirs.
        List<Row> list = all.stream().filter(r -> r.pieces().size() >= Math.max(2, Math.ceil(most * 0.5))).toList();
        if (list.isEmpty()) list = all;
        int[] covered = new int[4000];
        for (Row row : list) {
            for (Piece p : row.pieces()) {
                for (int x = Math.max(0, (int) p.from()); x <= Math.min(covered.length - 1, (int) p.to()); x++) covered[x]++;
            }
        }
        int stray = list.size() / 50;
        List<float[]> columns = new ArrayList<>();
        for (int x = 0; x < covered.length; x++) {
            if (covered[x] <= stray) continue;
            int from = x;
            while (x < covered.length && covered[x] > stray) x++;
            columns.add(new float[] {from, x});
        }
        float[] steps = new float[Math.max(0, list.size() - 1)];
        int n = 0;
        for (int i = 1; i < list.size(); i++) {
            float step = list.get(i).y() - list.get(i - 1).y();
            if (step > 0) steps[n++] = step;
        }
        Arrays.sort(steps, 0, n);
        float usual = n == 0 ? 0 : steps[n / 2];

        List<Line> lines = new ArrayList<>();
        int number = 0;
        for (List<Row> page : pages) {
            Row before = null;
            for (Row row : page) {
                String[] cells = new String[Math.min(columns.size(), FileTables.MAX_COLUMNS)];
                Arrays.fill(cells, "");
                for (Piece p : row.pieces()) {
                    int at = nearest(columns, p.middle(), cells.length);
                    cells[at] = FileTables.clean(cells[at] + " " + p.text());
                }
                // The second line of a cell that did not fit its column stands closer than the next line of the list.
                boolean goesOn = before != null && !lines.isEmpty() && cells[0].isBlank() && row.pieces().size() < before.pieces().size()
                        && row.y() - before.y() < usual * 0.8;
                if (goesOn) {
                    Line last = lines.remove(lines.size() - 1);
                    List<String> joined = new ArrayList<>();
                    for (int i = 0; i < cells.length; i++) joined.add((last.cell(i) + " " + cells[i]).strip());
                    lines.add(new Line(last.number(), joined));
                } else {
                    lines.add(new Line(++number, List.of(cells)));
                    before = row;
                }
                if (lines.size() > FileTables.READ_ROWS) return lines;
            }
        }
        return lines;
    }

    private static int nearest(List<float[]> columns, float x, int limit) {
        int best = 0;
        float distance = Float.MAX_VALUE;
        for (int i = 0; i < limit; i++) {
            float d = x < columns.get(i)[0] ? columns.get(i)[0] - x : x > columns.get(i)[1] ? x - columns.get(i)[1] : 0;
            if (d < distance) {
                best = i;
                distance = d;
            }
        }
        return best;
    }
}
