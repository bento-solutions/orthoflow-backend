package com.orthoflow.dataimport.application;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * A field a file can fill, and every title it is known to stand under.
 *
 * @param required without it the line cannot be recorded
 * @param weight   how much finding it says about what the file is: "Nom" is in every list, "Date de naissance" in one
 * @param aliases  titles, already {@link #norm normalised}; one starting with "=" must be the whole title
 */
public record Column(String key, String fr, String en, String ar, boolean required, int weight, List<String> aliases) {

    public static Column of(String key, String fr, String en, String ar, int weight, String... aliases) {
        List<String> all = new ArrayList<>(List.of("=" + norm(fr), "=" + norm(en), "=" + norm(ar)));
        Arrays.stream(aliases).map(a -> a.startsWith("=") ? "=" + norm(a.substring(1)) : norm(a)).forEach(all::add);
        return new Column(key, fr, en, ar, false, weight, all);
    }

    public Column needed() {
        return new Column(key, fr, en, ar, true, weight, aliases);
    }

    public String label(String lang) {
        return switch (lang) {
            case "en" -> en;
            case "ar" -> ar;
            default -> fr;
        };
    }

    /** How well a title names this field: 0 for not at all. The longest name found wins over a shorter one. */
    int match(String title) {
        int best = 0;
        String padded = " " + title + " ";
        for (String alias : aliases) {
            boolean whole = alias.startsWith("=");
            String name = whole ? alias.substring(1) : alias;
            if (name.isEmpty()) continue;
            if (title.equals(name)) best = Math.max(best, 1000 + name.length());
            else if (!whole && title.length() <= 60 && padded.contains(" " + name + " ")) best = Math.max(best, 500 + name.length());
        }
        return best;
    }

    /** A title or a word as it is compared: lower case, no accents, one form of each Arabic letter, no punctuation. */
    public static String norm(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s.toLowerCase(Locale.ROOT).replace("œ", "oe").replace("n°", "numero "), Normalizer.Form.NFD);
        return n.replaceAll("[\\p{M}\\u0640]", "").replaceAll("[أإآٱ]", "ا").replace('ة', 'ه').replace('ى', 'ي')
                .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }
}
