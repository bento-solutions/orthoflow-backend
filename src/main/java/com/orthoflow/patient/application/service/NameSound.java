package com.orthoflow.patient.application.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * How alike two names sound, whichever alphabet they are written in. A name heard in Darija comes out as
 * « بناني » or "Benani" while the file says "Bennani": the consonants survive the trip, short vowels and
 * doubled letters do not. So names are compared on their consonants first, then on all their letters.
 */
final class NameSound {

    private NameSound() {
    }

    /** Arabic letters as the Latin sound a Moroccan name gives them; hamzas, ʿayn and h are silent here. */
    private static final Map<Character, String> ARABIC = Map.ofEntries(
            Map.entry('ا', "a"), Map.entry('ى', "a"), Map.entry('ة', "a"), Map.entry('ب', "b"), Map.entry('پ', "b"),
            Map.entry('ت', "t"), Map.entry('ث', "t"), Map.entry('ط', "t"), Map.entry('ج', "j"), Map.entry('خ', "x"),
            Map.entry('د', "d"), Map.entry('ذ', "d"), Map.entry('ض', "d"), Map.entry('ر', "r"), Map.entry('ز', "z"),
            Map.entry('ظ', "d"), Map.entry('س', "s"), Map.entry('ص', "s"), Map.entry('ش', "$"), Map.entry('غ', "g"),
            Map.entry('ڭ', "g"), Map.entry('گ', "g"), Map.entry('ف', "f"), Map.entry('ڤ', "f"), Map.entry('ق', "k"),
            Map.entry('ك', "k"), Map.entry('ل', "l"), Map.entry('م', "m"), Map.entry('ن', "n"));

    /** @param letters every letter by its sound; @param bones the consonants alone */
    record Sound(String letters, String bones) {
        Sound then(Sound next) {
            return new Sound(letters + next.letters, bones + next.bones);
        }
    }

    static Sound of(String name) {
        Sound out = new Sound("", "");
        if (name == null) return out;
        // Accents and Arabic vowel signs go, and with them the hamza carried by an alef.
        String plain = Normalizer.normalize(name.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        for (String word : plain.split("[^\\p{L}]+")) {
            if (!word.isEmpty()) out = out.then(word(word));
        }
        return out;
    }

    private static Sound word(String word) {
        // "Elouafi", "El Ouafi", "Ouafi" and « الوافي » are one name: the article comes and goes. In "Alaoui"
        // and "Alami" the first letters are the name's own.
        word = word.replaceFirst("^(ال(?=..)|el(?=.{4})|al(?=[^aeiouy].{3})|[ae]l$)", "");
        boolean arabic = word.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.ARABIC);
        // Doubled as written, not as they sound: « محمد » has two m's, of which none is a double.
        String letters = arabic ? arabic(word.replaceAll("(.)\\1+", "$1")) : latin(word).replaceAll("(.)\\1+", "$1");
        return new Sound(letters, letters.replaceAll("[aeiou]", ""));
    }

    private static String arabic(String word) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            // At the start of a word they are heard as consonants: وفاء, ياسين.
            if (c == 'و') out.append(i == 0 ? "w" : "o");
            else if (c == 'ي') out.append(i == 0 ? "y" : "i");
            else out.append(ARABIC.getOrDefault(c, ""));
        }
        return out.toString();
    }

    private static String latin(String word) {
        return word.replaceAll("^ou(?=[aei])", "w").replaceAll("^i(?=[aeou])", "y")
                .replace("sch", "$").replace("ch", "$").replace("sh", "$").replace("kh", "x").replace("gh", "g").replace("dj", "j")
                .replace("ph", "f").replace("ou", "o").replace("oo", "o").replace("ee", "i").replaceAll("gu(?=[ei])", "g")
                .replaceAll("c(?=[eiy])", "s").replaceAll("qu?|c", "k").replace('v', 'f').replace('p', 'b').replace("h", "")
                .replaceAll("(?<=.)y", "i").replaceAll("(?<=.)w", "o").replace('u', 'o').replaceAll("[^a-z$]", "");
    }

    /** From 0 to 1: what was heard against a first and a last name, in either order, or one of them alone. */
    static double likeness(Sound heard, String firstName, String lastName) {
        Sound first = of(firstName);
        Sound last = of(lastName);
        List<Sound> forms = new ArrayList<>(List.of(first.then(last), last.then(first), last, first));
        return forms.stream().mapToDouble(f -> likeness(heard, f)).max().orElse(0);
    }

    private static double likeness(Sound a, Sound b) {
        if (a.letters.isEmpty() || b.letters.isEmpty()) return 0;
        double letters = same(a.letters, b.letters);
        // "Aya" has no consonant to compare.
        if (a.bones.isEmpty() || b.bones.isEmpty()) return a.bones.equals(b.bones) ? letters : 0;
        // One consonant says little: "Ali" and "Alaoui" share theirs.
        double weight = Math.min(a.bones.length(), b.bones.length()) > 1 ? 0.7 : 0.4;
        return weight * same(a.bones, b.bones) + (1 - weight) * letters;
    }

    private static double same(String a, String b) {
        int[] row = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) row[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int diagonal = row[0];
            row[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int above = row[j];
                row[j] = Math.min(Math.min(row[j], row[j - 1]) + 1, diagonal + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                diagonal = above;
            }
        }
        return 1 - (double) row[b.length()] / Math.max(a.length(), b.length());
    }
}
