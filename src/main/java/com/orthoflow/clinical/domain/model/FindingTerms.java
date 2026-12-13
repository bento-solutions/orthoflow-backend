package com.orthoflow.clinical.domain.model;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The chart's vocabulary as a model is told it: every state's code and the French
 * words a dentist says for it. The consultation reading and the one-sentence
 * interpretation fallback both carry it.
 *
 * <p>Without it a model answers a finding as free words, and the browser's
 * pattern lexicon then picks the state: « fêlure de l'émail » became a fracture,
 * « plombage fissuré » a cracked tooth. Given the chart's own words and asked
 * for codes, the model named the exact state for 10 of 11 findings where the
 * lexicon managed 5 (AUDIT-CONSULTATION-VOCABULARY-2026-12-13).
 *
 * <p>The file is generated from the frontend's {@code FINDING_TERMS}
 * ({@code npm run export:finding-terms}); its codes are held equal to
 * {@link FindingCatalog} by a test.
 */
public final class FindingTerms {

    static final String RESOURCE = "/clinical/finding-terms.fr.txt";

    private static final Map<String, String> TERMS = load();

    private FindingTerms() {
    }

    /** Code → its French terms, in the file's order. */
    public static Map<String, String> fr() {
        return TERMS;
    }

    public static Set<String> codes() {
        return TERMS.keySet();
    }

    /** The block the prompt carries: {@code code | termes}, one state a line. */
    public static String block() {
        StringBuilder sb = new StringBuilder();
        TERMS.forEach((code, words) -> sb.append(code).append(" | ").append(words).append('\n'));
        return sb.toString();
    }

    private static Map<String, String> load() {
        try (InputStream in = FindingTerms.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("Missing resource " + RESOURCE);
            Map<String, String> terms = new LinkedHashMap<>();
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String trimmed = line.strip();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                int bar = trimmed.indexOf(" | ");
                if (bar <= 0) throw new IllegalStateException("Malformed line in " + RESOURCE + ": " + trimmed);
                terms.put(trimmed.substring(0, bar).strip(), trimmed.substring(bar + 3).strip());
            }
            return Collections.unmodifiableMap(terms);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
