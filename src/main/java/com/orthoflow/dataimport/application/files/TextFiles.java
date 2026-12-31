package com.orthoflow.dataimport.application.files;

import com.orthoflow.dataimport.application.ImportException;
import com.orthoflow.dataimport.application.files.Sheet.Line;
import org.springframework.web.util.HtmlUtils;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** CSV and its relatives (semicolons, tabs, a pasted table), and the web pages some software saves as ".xls". */
final class TextFiles {

    private static final Pattern TABLE = Pattern.compile("(?is)<table\\b.*?</table>");
    private static final Pattern ROW = Pattern.compile("(?is)<tr\\b[^>]*>(.*?)(?=</tr>|<tr\\b|</table>|$)");
    private static final Pattern CELL = Pattern.compile("(?is)<t([dh])\\b[^>]*>(.*?)(?=</t[dh]>|<t[dh]\\b|$)");

    private TextFiles() {
    }

    /**
     * The text of a file that does not say how it is encoded: UTF-8 when it is valid UTF-8, else the
     * encoding Excel saves in: Arabic Windows when letters above 0xC0 come in long runs (French has them
     * one at a time), Mac when accents fall where only a Mac puts them, else Western Windows.
     */
    static String decode(byte[] b) {
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) return new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE);
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) return new String(b, 2, b.length - 2, StandardCharsets.UTF_16BE);
        int from = b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b, from, b.length - from)).toString();
        } catch (CharacterCodingException notUtf8) {
            return new String(b, encoding(b));
        }
    }

    private static Charset encoding(byte[] b) {
        int runs = 0, run = 0, mac = 0, windows = 0;
        for (byte x : b) {
            int v = x & 0xFF;
            run = v >= 0xC0 ? run + 1 : 0;
            if (run == 3) runs++;
            // é è ê ë à ç on a Mac; the same letters in Windows.
            if (v == 0x8E || v == 0x8F || v == 0x90 || v == 0x91 || v == 0x88 || v == 0x8D) mac++;
            if (v == 0xE9 || v == 0xE8 || v == 0xEA || v == 0xEB || v == 0xE0 || v == 0xE7) windows++;
        }
        String name = runs > 2 ? "windows-1256" : mac > windows ? "x-MacRoman" : "windows-1252";
        return Charset.isSupported(name) ? Charset.forName(name) : Charset.forName("windows-1252");
    }

    static List<Sheet> csv(String text) {
        String body = text;
        Character said = null;
        Matcher sep = Pattern.compile("^\\s*\"?sep=(.)\"?[^\\n]*\\n", Pattern.CASE_INSENSITIVE).matcher(text);
        int first = 1;
        if (sep.find()) {
            said = sep.group(1).charAt(0);
            body = text.substring(sep.end());
            first = 2;
        }
        return List.of(new Sheet("", split(body, said != null ? said : separator(body), first)));
    }

    private static List<Line> split(String text, char sep, int firstNumber) {
        List<Line> lines = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        int number = firstNumber;
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch != '"') {
                    cell.append(ch);
                } else if (i + 1 < n && text.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else {
                    quoted = false;
                }
            } else if (ch == '"' && cell.toString().isBlank()) {
                cell.setLength(0);
                quoted = true;
            } else if (ch == sep) {
                add(row, cell);
            } else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < n && text.charAt(i + 1) == '\n') i++;
                add(row, cell);
                lines.add(new Line(number++, row));
                row = new ArrayList<>();
                if (lines.size() > FileTables.READ_ROWS) return lines;
            } else {
                cell.append(ch);
            }
        }
        if (!cell.isEmpty() || !row.isEmpty()) {
            add(row, cell);
            lines.add(new Line(number, row));
        }
        return lines;
    }

    private static void add(List<String> row, StringBuilder cell) {
        if (row.size() < FileTables.MAX_COLUMNS) row.add(FileTables.clean(cell.toString()));
        cell.setLength(0);
    }

    /**
     * What separates the cells: the character that comes the same number of times on the most lines.
     * Counting alone is fooled by "Détartrage, polissage;300,00".
     */
    private static char separator(String text) {
        char best = ';';
        int bestLines = 0;
        for (char sep : new char[] {';', '\t', '|', ','}) {
            Map<Integer, Integer> counts = new HashMap<>();
            int seen = 0, count = 0;
            boolean quoted = false;
            for (int i = 0; i < text.length() && seen < 40; i++) {
                char ch = text.charAt(i);
                if (ch == '"') quoted = !quoted;
                else if (!quoted && ch == sep) count++;
                else if (!quoted && ch == '\n') {
                    if (count > 0) counts.merge(count, 1, Integer::sum);
                    count = 0;
                    seen++;
                }
            }
            if (count > 0) counts.merge(count, 1, Integer::sum);
            int lines = counts.values().stream().mapToInt(Integer::intValue).max().orElse(0);
            if (lines > bestLines) {
                best = sep;
                bestLines = lines;
            }
        }
        return best;
    }

    static List<Sheet> html(String text) {
        List<Sheet> sheets = new ArrayList<>();
        Matcher tables = TABLE.matcher(text.toLowerCase().contains("</table") ? text : text + "</table>");
        while (tables.find()) {
            List<Line> lines = new ArrayList<>();
            Matcher rows = ROW.matcher(tables.group());
            while (rows.find() && lines.size() <= FileTables.READ_ROWS) {
                List<String> cells = new ArrayList<>();
                Matcher cell = CELL.matcher(rows.group(1));
                while (cell.find() && cells.size() < FileTables.MAX_COLUMNS) {
                    cells.add(FileTables.clean(HtmlUtils.htmlUnescape(cell.group(2).replaceAll("(?i)<br\\s*/?>", " ")
                            .replaceAll("(?s)<[^>]*>", "").replaceAll("\\s+", " "))));
                }
                lines.add(new Line(lines.size() + 1, cells));
            }
            sheets.add(new Sheet("", lines));
        }
        if (sheets.isEmpty()) throw new ImportException("noTable");
        return sheets;
    }
}
