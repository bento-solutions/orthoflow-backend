package com.orthoflow.dataimport.application.files;

import com.orthoflow.dataimport.application.files.Sheet.Line;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * A phone's contacts (.vcf) and a calendar (.ics), laid out as a table under titles the recogniser
 * knows, so they go through the same check as a spreadsheet.
 */
final class ContactFiles {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");
    private static final DateTimeFormatter CELL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private ContactFiles() {
    }

    /** @param params what stands between the name and the colon, upper case */
    private record Property(String name, String params, String value) {
    }

    private static List<Property> properties(String text) {
        List<Property> found = new ArrayList<>();
        // A long value goes on at the next line, which then starts with a space.
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').replaceAll("\n[ \t]", "").split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int colon = colon(line);
            if (colon < 0) continue;
            String[] left = line.substring(0, colon).split(";", 2);
            String params = left.length > 1 ? left[1].toUpperCase(Locale.ROOT) : "";
            String value = line.substring(colon + 1);
            if (params.contains("QUOTED-PRINTABLE")) {
                while (value.endsWith("=") && i + 1 < lines.length) value = value.substring(0, value.length() - 1) + lines[++i];
                value = quotedPrintable(value);
            }
            // "item1.TEL" is how an iPhone groups a number with its label.
            String name = left[0].toUpperCase(Locale.ROOT);
            found.add(new Property(name.substring(name.lastIndexOf('.') + 1), params, value));
        }
        return found;
    }

    private static int colon(String line) {
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) == '"') quoted = !quoted;
            if (line.charAt(i) == ':' && !quoted) return i;
        }
        return -1;
    }

    private static String quotedPrintable(String value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '=' && i + 2 < value.length() && value.substring(i + 1, i + 3).matches("[0-9A-Fa-f]{2}")) {
                out.write(Integer.parseInt(value.substring(i + 1, i + 3), 16));
                i += 2;
            } else {
                out.writeBytes(String.valueOf(ch).getBytes(StandardCharsets.UTF_8));
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static String unescape(String s) {
        return FileTables.clean(s.replace("\\n", " ").replace("\\N", " ").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\"));
    }

    /** The parts of a value cut at its semicolons, those written "\;" aside. */
    private static List<String> parts(String value) {
        return Arrays.stream(value.split("(?<!\\\\);", -1)).map(ContactFiles::unescape).toList();
    }

    static List<Sheet> vcard(String text) {
        List<Line> lines = new ArrayList<>();
        lines.add(new Line(0, List.of("Nom", "Prénom", "Prénom et nom", "Téléphone", "Téléphone 2", "E-mail", "Adresse", "Date de naissance", "Notes")));
        String[] row = null;
        for (Property p : properties(text)) {
            if (p.name().equals("BEGIN")) {
                row = new String[] {"", "", "", "", "", "", "", "", ""};
                continue;
            }
            if (row == null) continue;
            switch (p.name()) {
                case "N" -> {
                    List<String> n = parts(p.value());
                    row[0] = n.get(0);
                    row[1] = String.join(" ", n.stream().skip(1).limit(2).filter(x -> !x.isBlank()).toList());
                }
                case "FN" -> row[2] = unescape(p.value());
                case "ORG" -> {
                    if (row[2].isBlank()) row[2] = parts(p.value()).get(0);
                }
                case "TEL" -> {
                    String number = unescape(p.value()).replaceFirst("(?i)^tel:", "");
                    if (p.params().contains("FAX") || number.isBlank()) continue;
                    if (row[3].isBlank()) row[3] = number;
                    else if (row[4].isBlank() && !digits(number).equals(digits(row[3]))) row[4] = number;
                }
                case "EMAIL" -> {
                    if (row[5].isBlank()) row[5] = unescape(p.value());
                }
                case "ADR" -> {
                    if (row[6].isBlank()) row[6] = String.join(" ", parts(p.value()).stream().filter(x -> !x.isBlank()).toList());
                }
                case "BDAY" -> row[7] = unescape(p.value()).replaceFirst("T.*$", "").replaceFirst("^(\\d{4})(\\d{2})(\\d{2})$", "$1-$2-$3")
                        .replaceFirst("^--.*$", "");
                case "NOTE" -> row[8] = unescape(p.value());
                case "END" -> {
                    // A contact of one word ("Karim") comes as a first name alone: it stands in the full name too.
                    if (!row[0].isBlank() && !row[1].isBlank()) row[2] = "";
                    else if (!row[2].isBlank()) {
                        row[0] = "";
                        row[1] = "";
                    }
                    lines.add(new Line(lines.size(), List.of(row)));
                    row = null;
                    if (lines.size() > FileTables.READ_ROWS) return List.of(new Sheet("", lines));
                }
                default -> {
                }
            }
        }
        return lines.size() == 1 ? List.of() : List.of(new Sheet("contacts", lines));
    }

    private static String digits(String s) {
        String d = s.replaceAll("\\D", "");
        return d.length() > 9 ? d.substring(d.length() - 9) : d;
    }

    static List<Sheet> calendar(String text, ZoneId zone) {
        List<Line> lines = new ArrayList<>();
        lines.add(new Line(0, List.of("Prénom et nom", "Date et heure", "Durée", "Statut", "Notes")));
        String[] row = null;
        LocalDateTime start = null, end = null;
        for (Property p : properties(text)) {
            if (p.name().equals("BEGIN") && p.value().strip().equalsIgnoreCase("VEVENT")) {
                row = new String[] {"", "", "", "", ""};
                start = null;
                end = null;
                continue;
            }
            if (row == null) continue;
            switch (p.name()) {
                case "SUMMARY" -> row[0] = unescape(p.value());
                case "DESCRIPTION" -> row[4] = unescape(p.value().replaceAll("<[^>]*>", " "));
                case "DTSTART" -> start = time(p, zone);
                case "DTEND" -> end = time(p, zone);
                case "DURATION" -> {
                    try {
                        row[2] = String.valueOf(Duration.parse(p.value().strip()).toMinutes());
                    } catch (DateTimeException ignored) {
                        // Written in weeks, or badly: the usual length is used.
                    }
                }
                case "STATUS" -> row[3] = p.value().strip().equalsIgnoreCase("CANCELLED") ? "Annulé" : "";
                case "END" -> {
                    if (!p.value().strip().equalsIgnoreCase("VEVENT")) continue;
                    // A whole day (a holiday, a birthday) is not a visit.
                    if (start != null) {
                        row[1] = start.format(CELL);
                        if (end != null && end.isAfter(start)) row[2] = String.valueOf(Duration.between(start, end).toMinutes());
                        lines.add(new Line(lines.size(), List.of(row)));
                    }
                    row = null;
                    if (lines.size() > FileTables.READ_ROWS) return List.of(new Sheet("", lines));
                }
                default -> {
                }
            }
        }
        return lines.size() == 1 ? List.of() : List.of(new Sheet("agenda", lines));
    }

    /** In the clinic's time; null for a whole day. */
    private static LocalDateTime time(Property p, ZoneId clinic) {
        String v = p.value().strip();
        if (v.length() < 15) return null;
        try {
            LocalDateTime at = LocalDateTime.parse(v.substring(0, 15), STAMP);
            if (v.endsWith("Z")) return at.atOffset(ZoneOffset.UTC).atZoneSameInstant(clinic).toLocalDateTime();
            int tz = p.params().indexOf("TZID=");
            if (tz < 0) return at;
            String id = p.params().substring(tz + 5).split(";")[0].replace("\"", "");
            for (String known : ZoneId.getAvailableZoneIds()) {
                if (known.equalsIgnoreCase(id)) return at.atZone(ZoneId.of(known)).withZoneSameInstant(clinic).toLocalDateTime();
            }
            return at;
        } catch (DateTimeException e) {
            return null;
        }
    }
}
