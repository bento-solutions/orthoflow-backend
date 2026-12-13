package com.orthoflow.consultation.infrastructure.extraction;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The numbers said in words in a French sentence: « quarante-six » is 46, « soixante et onze »
 * 71, « quatre-vingt-dix-huit » 98, « trois mille cinq cents » 3500.
 *
 * <p>The checks in this package only believe a tooth number or an amount that is in what was
 * said. A recogniser writes numbers in words often enough (a fallback model, a fast speaker)
 * that checking digits alone dropped every finding of a consultation dictated that way. This
 * reads the words deterministically, so the rule stays "the number was said", never "the
 * model says it was".
 *
 * <p>Input is {@link TranscriptText#normalize normalised} text: lower case, no accents,
 * hyphens as spaces. A run of number words becomes one number when French would read it as
 * one; « deux trois » is two numbers, and « et » joins only « vingt et un », « soixante et onze ».
 */
final class FrenchNumbers {

    private FrenchNumbers() {
    }

    private static final Map<String, Integer> SMALL = Map.ofEntries(
            Map.entry("zero", 0), Map.entry("un", 1), Map.entry("une", 1), Map.entry("deux", 2),
            Map.entry("trois", 3), Map.entry("quatre", 4), Map.entry("cinq", 5), Map.entry("six", 6),
            Map.entry("sept", 7), Map.entry("huit", 8), Map.entry("neuf", 9), Map.entry("dix", 10),
            Map.entry("onze", 11), Map.entry("douze", 12), Map.entry("treize", 13), Map.entry("quatorze", 14),
            Map.entry("quinze", 15), Map.entry("seize", 16), Map.entry("vingt", 20), Map.entry("vingts", 20),
            Map.entry("trente", 30), Map.entry("quarante", 40), Map.entry("cinquante", 50),
            Map.entry("soixante", 60));

    /** Every number said in words, in order. Digits are left to the callers' own checks. */
    static List<Long> spoken(String normalized) {
        List<Long> out = new ArrayList<>();
        if (normalized == null || normalized.isBlank()) return out;
        String[] words = normalized.split(" ");
        Reader reader = new Reader(out);
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            if (w.equals("et") && reader.open() && i + 1 < words.length
                    && (words[i + 1].equals("un") || words[i + 1].equals("une") || words[i + 1].equals("onze"))) {
                continue; // "vingt et un", "soixante et onze"
            }
            if (!reader.accept(w)) reader.flush();
        }
        reader.flush();
        return out;
    }

    /** Whether {@code value} is said in words somewhere in {@code normalized}. */
    static boolean says(String normalized, long value) {
        return spoken(normalized).contains(value);
    }

    private static final class Reader {
        private final List<Long> out;
        private long total;
        private long group;
        private boolean any;
        private String last = "";

        Reader(List<Long> out) {
            this.out = out;
        }

        boolean open() {
            return any;
        }

        /** Takes the word into the number being read; false when it is not a number word. */
        boolean accept(String w) {
            if (w.equals("mille")) {
                total += (group == 0 ? 1 : group) * 1000;
                group = 0;
                any = true;
                last = w;
                return true;
            }
            if (w.equals("cent") || w.equals("cents")) {
                if (group >= 10 && group % 100 != 0) { // "vingt cent" is not a number
                    flush();
                }
                group = (group == 0 ? 1 : group) * 100;
                any = true;
                last = w;
                return true;
            }
            Integer v = SMALL.get(w);
            if (v == null) return false;
            if ((w.equals("vingt") || w.equals("vingts")) && last.equals("quatre") && group % 100 == 4) {
                group += 76; // "quatre vingt" is 80
                last = w;
                return true;
            }
            if (any && !fits(group % 100, v)) {
                flush();
            }
            group += v;
            any = true;
            last = w;
            return true;
        }

        /** Whether {@code v} continues a number whose last two digits are {@code tail}. */
        private static boolean fits(long tail, int v) {
            if (tail == 0) return true;                                    // after cent / mille
            if (tail == 10) return v >= 7 && v <= 9;                       // dix-sept
            if ((tail == 60 || tail == 80) && v >= 1 && v <= 19) return true; // soixante-dix-huit
            return tail >= 20 && tail % 10 == 0 && v >= 1 && v <= 9;       // trente-six
        }

        void flush() {
            if (any) out.add(total + group);
            total = 0;
            group = 0;
            any = false;
            last = "";
        }
    }
}
