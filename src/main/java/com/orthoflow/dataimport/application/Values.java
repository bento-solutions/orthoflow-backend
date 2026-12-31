package com.orthoflow.dataimport.application;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.util.Map.entry;

/** Reads what people type in cells: dates, hours, figures, telephone numbers and names, in every shape they come. */
public final class Values {

    private static final Pattern ISO = Pattern.compile("^(\\d{4})[-/.](\\d{1,2})[-/.](\\d{1,2})\\b.*");
    private static final Pattern NUMERIC = Pattern.compile("^(\\d{1,2})\\s*[-/. ]\\s*(\\d{1,2})\\s*[-/. ]\\s*(\\d{4}|\\d{2})\\b.*");
    private static final Pattern DAY_MONTH = Pattern.compile("^(\\d{1,2})(?:er|st|nd|rd|th)?[\\s./-]*(\\p{L}+)[\\s./,-]*(\\d{4}|\\d{2})\\b.*");
    private static final Pattern MONTH_DAY = Pattern.compile("^(\\p{L}+)[\\s.]*(\\d{1,2})(?:st|nd|rd|th)?[\\s,]+(\\d{4})\\b.*");
    private static final Pattern CLOCK = Pattern.compile("(?i)(?<![\\d/.-])(\\d{1,2})\\s*(?:[:h]\\s*(\\d{2})?(?::\\d{2})?(?:\\.\\d+)?|(?=\\s*[ap]\\.?m))\\s*([ap])?\\.?m?\\.?");
    private static final Pattern EMAIL = Pattern.compile("[^\\s@<>;,]+@[^\\s@<>;,]+\\.[A-Za-z]{2,}");

    private static final Map<String, Integer> MONTHS = Map.ofEntries(
            entry("jan", 1), entry("ينا", 1), entry("fev", 2), entry("feb", 2), entry("فبر", 2), entry("mar", 3), entry("مار", 3),
            entry("avr", 4), entry("apr", 4), entry("ابر", 4), entry("mai", 5), entry("may", 5), entry("ماي", 5), entry("jun", 6),
            entry("juin", 6), entry("يون", 6), entry("juil", 7), entry("jul", 7), entry("يول", 7), entry("aou", 8), entry("aug", 8),
            entry("غشت", 8), entry("اغس", 8), entry("sep", 9), entry("شتن", 9), entry("سبت", 9), entry("oct", 10), entry("اكت", 10),
            entry("nov", 11), entry("نون", 11), entry("نوف", 11), entry("dec", 12), entry("دجن", 12), entry("ديس", 12));

    private static final Set<String> MAN = Set.of("m", "h", "homme", "masculin", "male", "mr", "monsieur", "garcon", "man", "boy", "masc", "ذكر", "السيد", "رجل");
    private static final Set<String> WOMAN = Set.of("f", "femme", "feminin", "female", "mme", "mlle", "madame", "mademoiselle", "fille", "woman", "girl",
            "mrs", "ms", "miss", "fem", "انثي", "السيده", "الانسه", "امراه");
    private static final Pattern CIVILITY = Pattern.compile("^(?i)(m\\.|mr\\.?|mme\\.?|mlle\\.?|mrs\\.?|ms\\.?|miss|monsieur|madame|mademoiselle|dr\\.?|pr\\.?"
            + "|docteur|enfant|enf\\.?|b[ée]b[ée]|السيدة|السيد|الآنسة|الدكتورة|الدكتور)\\s+");
    private static final Set<String> PARTICLES = Set.of("el", "al", "ait", "aït", "ben", "bent", "bin", "ibn", "bou", "ould", "oulad", "abou", "abu", "de", "du", "da",
            "di", "le", "la", "van", "von", "der", "des", "آيت", "بن", "ابن", "بنت", "أبو", "ابو", "ولد");
    private static final Set<String> COMPOUND = Set.of("fatima", "fatna", "mohamed", "mohammed", "moulay", "sidi", "lalla", "lala", "abd", "abdel", "abdou", "nour",
            "marie", "jean", "oum", "محمد", "فاطمة", "مولاي", "سيدي", "لالة", "عبد", "أم", "نور");

    private Values() {
    }

    // ── Dates ──

    /**
     * @param monthFirst the file writes 03/25/1985
     * @param past       a date of birth: '85 is 1985 and never 2085
     * @return null when it is not a date
     */
    public static LocalDate date(String raw, boolean monthFirst, boolean past) {
        Matcher american = MONTH_DAY.matcher(raw.strip());
        if (american.matches() && month(american.group(1)) != null) return day(american.group(3), month(american.group(1)), american.group(2), past);
        String s = raw.strip().replaceFirst("(?i)^(lun|mar|mer|jeu|ven|sam|dim|mon|tue|wed|thu|fri|sat|sun)\\p{L}*[.,]?\\s+(?=\\d)", "")
                .replaceFirst("(?i)^le\\s+", "");
        Matcher m = ISO.matcher(s);
        if (m.matches()) return day(m.group(1), Integer.parseInt(m.group(2)), m.group(3), past);
        m = NUMERIC.matcher(s);
        if (m.matches()) {
            int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2));
            boolean monthLeads = b > 12 || (monthFirst && a <= 12);
            return monthLeads ? day(m.group(3), a, m.group(2), past) : day(m.group(3), b, m.group(1), past);
        }
        m = DAY_MONTH.matcher(s);
        if (m.matches()) {
            Integer month = month(m.group(2));
            return month == null ? null : day(m.group(3), month, m.group(1), past);
        }
        if (s.matches("(19|20)\\d{6}")) return day(s.substring(0, 4), Integer.parseInt(s.substring(4, 6)), s.substring(6), past);
        if (s.matches("0?\\d{7,8}")) {
            String d = s.length() == 7 ? "0" + s : s;
            return day(d.substring(4), Integer.parseInt(d.substring(2, 4)), d.substring(0, 2), past);
        }
        // The number of days Excel counts, left when a date column lost its format.
        if (s.matches("[1-5]\\d{4}(\\.\\d+)?")) return LocalDate.of(1899, 12, 30).plusDays((long) Double.parseDouble(s));
        return null;
    }

    private static Integer month(String word) {
        String n = Column.norm(word);
        for (int length = 4; length >= 3; length--) {
            if (n.length() >= length && MONTHS.containsKey(n.substring(0, length))) return MONTHS.get(n.substring(0, length));
        }
        return null;
    }

    private static LocalDate day(String year, int month, String day, boolean past) {
        try {
            int y = Integer.parseInt(year);
            if (year.length() == 2) y += past && y > LocalDate.now().getYear() % 100 ? 1900 : 2000;
            if (y < 1880 || y > 2200) return null;
            return LocalDate.of(y, month, Integer.parseInt(day));
        } catch (DateTimeException e) {
            return null;
        }
    }

    /** Whether a column writes the month first: some value can only be read so, and none the other way. */
    static boolean monthFirst(List<String> values) {
        boolean american = false;
        for (String v : values) {
            Matcher m = NUMERIC.matcher(v.strip());
            if (!m.matches()) continue;
            int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2));
            if (a > 12) return false;
            if (b > 12) american = true;
        }
        return american;
    }

    /** The hours written in a cell: none, one, or the two of "09:00 - 09:30". */
    public static List<LocalTime> times(String raw) {
        List<LocalTime> found = new ArrayList<>();
        String s = raw.strip();
        if (s.matches("([01]\\d|2[0-3])[0-5]\\d")) return List.of(LocalTime.of(Integer.parseInt(s.substring(0, 2)), Integer.parseInt(s.substring(2))));
        Matcher m = CLOCK.matcher(s);
        while (m.find()) {
            int hour = Integer.parseInt(m.group(1));
            int minute = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
            if (m.group(3) != null && hour <= 12) hour = hour % 12 + (m.group(3).equalsIgnoreCase("p") ? 12 : 0);
            if (hour < 24 && minute < 60) found.add(LocalTime.of(hour, minute));
        }
        return found;
    }

    // ── Figures ──

    /** 1234.5, 1 234,50, 1,234.50, 1.234,50, "300 DH", "1.250 DH" (a thousand and more); null when it is not one figure. */
    public static BigDecimal number(String raw) {
        String s = raw.replaceAll("(?i)(mad|dhs?|dirhams?|درهم|€|eur(os?)?|\\$|ttc|ht)\\b\\.?|[€$]|درهم", "").replaceAll("[\\s'’]", "");
        int comma = s.lastIndexOf(','), dot = s.lastIndexOf('.');
        if (comma >= 0 && dot >= 0) {
            s = comma > dot ? s.replace(".", "").replace(',', '.') : s.replace(",", "");
        } else if (s.matches("-?[1-9]\\d{0,2}([.,]\\d{3})+")) {
            s = s.replaceAll("[.,]", "");
        } else {
            s = s.replace(',', '.');
        }
        s = s.replaceFirst("\\.-?$", "");
        return s.matches("-?\\d{1,9}(\\.\\d+)?") ? new BigDecimal(s) : null;
    }

    /** 30, "30 min", "0:45", "1h30", "1h": in minutes. */
    static Integer minutes(String raw) {
        String s = raw.toLowerCase(Locale.ROOT).replaceAll("\\s", "");
        Matcher m = Pattern.compile("^(\\d{1,2})[h:](\\d{2})?.*").matcher(s);
        int n;
        if (m.matches()) n = Integer.parseInt(m.group(1)) * 60 + (m.group(2) == null ? 0 : Integer.parseInt(m.group(2)));
        else if (s.matches("^\\d{1,3}(\\.0+)?(m|mn|min|mins|minutes?)?$")) n = Integer.parseInt(s.replaceAll("\\D.*$", ""));
        else return null;
        return n > 0 && n <= 720 ? n : null;
    }

    // ── Telephone, e-mail, sex ──

    /** A number Excel rounded for show ("6,12346E+08"): its last digits are gone for good. */
    static boolean roundedByExcel(String raw) {
        return raw.strip().matches("(?i)\\d([.,]\\d+)?E\\+?\\d+");
    }

    /** The numbers of a cell, which often holds two. The zero Excel takes from the front is given back. */
    public static List<String> phones(String raw) {
        Set<String> found = new LinkedHashSet<>();
        if (roundedByExcel(raw)) return List.of();
        for (String part : raw.split("(?i)[/;,|\\n]|\\s+(ou|et|or|and|-)\\s+|\\s{2,}")) {
            String p = part.replaceAll("\\(0\\)", "").replaceAll("(?i)^.*?(?=[+\\d])", "").replaceAll("[\\s.()_-]", "").replaceAll("[^+\\d].*$", "");
            if (p.startsWith("00")) p = "+" + p.substring(2);
            if (p.matches("2120?[5-8]\\d{8}")) p = "+" + p;
            p = p.replaceFirst("^\\+2120", "+212");
            if (p.matches("[5-8]\\d{8}")) p = "0" + p;
            if (p.matches("\\+?\\d{8,15}")) found.add(p);
        }
        return List.copyOf(found);
    }

    /** What two writings of one number share: its last nine digits. */
    static String phoneKey(String phone) {
        String d = phone.replaceAll("\\D", "");
        return d.length() > 9 ? d.substring(d.length() - 9) : d;
    }

    static String email(String raw) {
        Matcher m = EMAIL.matcher(raw);
        return m.find() && m.group().length() <= 255 ? m.group().toLowerCase(Locale.ROOT) : null;
    }

    /** M, F, or null. */
    public static String sex(String raw) {
        String n = Column.norm(raw);
        return MAN.contains(n) ? "M" : WOMAN.contains(n) ? "F" : null;
    }

    static boolean isNo(String raw) {
        return Set.of("non", "no", "aucun", "aucune", "neant", "ras", "rien", "sans", "none", "nothing", "pas", "0", "n", "لا", "لا شيء", "لا يوجد", "بدون")
                .contains(Column.norm(raw)) || Column.norm(raw).matches("(pas|aucune?|sans) .{0,25}(connue?s?|allergie|antecedents?|traitement|mutuelle|assurance)");
    }

    static boolean isYes(String raw) {
        return Set.of("oui", "yes", "o", "y", "x", "1", "vrai", "true", "نعم").contains(Column.norm(raw));
    }

    /** "Pénicilline, latex ; aspirine" as three. */
    static List<String> several(String raw) {
        return Arrays.stream(raw.split("[;\\n+]|,(?!\\d)|\\s/\\s|\\s+et\\s+")).map(String::strip).filter(x -> !x.isEmpty() && !isNo(x)).distinct().toList();
    }

    // ── Names ──

    /** @param sex what the title before the name says, or null */
    public record Name(String last, String first, String sex) {
    }

    /** A name without the "Mme" before it. */
    public static Name civility(String raw) {
        String s = raw.strip();
        String sex = null;
        Matcher m = CIVILITY.matcher(s);
        while (m.find()) {
            if (sex == null) sex = sex(m.group(1));
            s = s.substring(m.end()).strip();
            m = CIVILITY.matcher(s);
        }
        return new Name(s, "", sex);
    }

    /**
     * A whole name cut in two. Capitals settle it ("ALAOUI Fatima" and "Fatima ALAOUI"), then a comma, then the
     * order the column's title gives; "El", "Ben" and "Ait" stay with what follows them.
     */
    public static Name split(String raw, boolean firstNameFirst) {
        Name title = civility(raw);
        String s = title.last();
        int comma = s.indexOf(',');
        if (comma > 0 && comma < s.length() - 1) return new Name(s.substring(0, comma).strip(), s.substring(comma + 1).strip(), title.sex());
        String[] w = s.split("\\s+");
        if (w.length == 1) return new Name(s, "", title.sex());

        List<String> capitals = Arrays.stream(w).filter(Values::capitals).toList();
        long letters = Arrays.stream(w).filter(x -> x.length() > 1 && !x.equals(x.toLowerCase(Locale.ROOT)) && !capitals(x)).count();
        if (!capitals.isEmpty() && letters > 0) {
            List<String> others = Arrays.stream(w).filter(x -> !capitals(x)).toList();
            return new Name(String.join(" ", capitals), String.join(" ", others), title.sex());
        }

        int cut;
        if (firstNameFirst) {
            cut = 1;
            for (int i = 1; i < w.length; i++) {
                if (PARTICLES.contains(w[i].toLowerCase(Locale.ROOT))) {
                    cut = i;
                    break;
                }
                if (i == 1 && w.length > 2 && COMPOUND.contains(w[0].toLowerCase(Locale.ROOT))) cut = 2;
            }
            return new Name(join(w, cut, w.length), join(w, 0, cut), title.sex());
        }
        cut = 1;
        while (cut < w.length - 1 && PARTICLES.contains(w[cut - 1].toLowerCase(Locale.ROOT))) cut++;
        return new Name(join(w, 0, cut), join(w, cut, w.length), title.sex());
    }

    private static boolean capitals(String w) {
        return w.length() > 1 && w.equals(w.toUpperCase(Locale.ROOT)) && !w.equals(w.toLowerCase(Locale.ROOT));
    }

    private static String join(String[] w, int from, int to) {
        return String.join(" ", Arrays.copyOfRange(w, from, to));
    }

    /** One key for "ALAOUI Fatima" and "Fatima Alaoui". */
    static String nameKey(String... parts) {
        return String.join(" ", words(String.join(" ", parts)));
    }

    static List<String> words(String s) {
        return Arrays.stream(Column.norm(s).split(" ")).filter(x -> !x.isEmpty()).sorted().toList();
    }

    static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max).strip();
    }
}
