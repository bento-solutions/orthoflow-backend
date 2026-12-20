package com.orthoflow.consultation.application.service;

import com.orthoflow.clinical.domain.model.FindingTerms;
import com.orthoflow.consultation.domain.model.ConsultationTranscriptLine.Speaker;
import com.orthoflow.voice.infrastructure.stt.RecordingTranscript.Word;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The words of a recording, cut into the sentences the commands expect, and which voice is the
 * doctor's.
 *
 * <p>The cut follows what the microphone does live: a change of speaker or a silence of
 * {@value #SILENCE_S} s ends a sentence. Two things a recording has and a clip does not are cut too: a
 * finished sentence followed by a short pause (« Non, pas aujourd'hui. Récession sur la 31 » must not
 * reach the chart as one sentence that starts with a no), and the wake word, which begins a command.
 */
final class SpeakerTurns {

    /** The live segmenter's own hangover (audio-segmenter.ts). */
    static final double SILENCE_S = 0.85;
    /** After a full stop, a shorter pause is enough. */
    static final double SENTENCE_PAUSE_S = 0.25;

    private static final Pattern SENTENCE_END = Pattern.compile("[.!?…]\"?$");
    private static final Pattern WAKE = Pattern.compile("^cal[iy]psos?\\b");
    private static final Pattern TOOTH = Pattern.compile("\\b(1[1-8]|2[1-8]|3[1-8]|4[1-8]|5[1-5]|6[1-5]|7[1-5]|8[1-5])\\b");

    /** Without a wake word, this many dictated findings are needed to call a voice the doctor's. */
    private static final int MIN_DICTATED = 3;

    /** The words of the chart's states, to tell a dictated finding from a tooth merely mentioned. */
    private static final Set<String> CLINICAL = clinicalWords();

    record Turn(double start, double end, String speakerId, String text) {}

    private SpeakerTurns() {}

    static List<Turn> cut(List<Word> words) {
        List<Turn> out = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        Word first = null;
        Word last = null;
        for (Word word : words) {
            if (word.text().isBlank()) continue;
            if (last != null && endsBefore(last, word)) {
                out.add(new Turn(first.start(), last.end(), first.speakerId(), text.toString()));
                text.setLength(0);
                first = null;
            }
            if (first == null) first = word;
            if (text.length() > 0) text.append(' ');
            text.append(word.text().trim());
            last = word;
        }
        if (first != null) out.add(new Turn(first.start(), last.end(), first.speakerId(), text.toString()));
        return out;
    }

    private static boolean endsBefore(Word last, Word next) {
        if (last.speakerId() != null && next.speakerId() != null && !last.speakerId().equals(next.speakerId())) return true;
        double gap = next.start() - last.end();
        if (gap >= SILENCE_S) return true;
        if (WAKE.matcher(fold(next.text())).find()) return true;
        return gap >= SENTENCE_PAUSE_S && SENTENCE_END.matcher(last.text().trim()).find();
    }

    /**
     * The doctor's voice: the one that says the wake word most, or — when nobody says it — the one
     * that dictates most of the findings. Null when there is one voice only, or when it is not clear:
     * the caller then treats every sentence as it does today, whoever said it.
     */
    static String doctor(List<Turn> turns) {
        Map<String, Integer> wakes = new HashMap<>();
        Map<String, Integer> dictated = new HashMap<>();
        Set<String> voices = new HashSet<>();
        for (Turn turn : turns) {
            if (turn.speakerId() == null) continue;
            voices.add(turn.speakerId());
            String said = fold(turn.text());
            if (WAKE.matcher(said).find()) wakes.merge(turn.speakerId(), 1, Integer::sum);
            if (TOOTH.matcher(said).find() && namesAState(said)) dictated.merge(turn.speakerId(), 1, Integer::sum);
        }
        if (voices.size() < 2) return null;
        String byWake = clearWinner(wakes, 1);
        return byWake != null || !wakes.isEmpty() ? byWake : clearWinner(dictated, MIN_DICTATED);
    }

    static Speaker roleOf(Turn turn, String doctor) {
        if (doctor == null || turn.speakerId() == null) return null;
        return doctor.equals(turn.speakerId()) ? Speaker.DOCTOR : Speaker.OTHER;
    }

    /** At least {@code minimum}, and at least twice anyone else's. */
    private static String clearWinner(Map<String, Integer> counts, int minimum) {
        List<Map.Entry<String, Integer>> ranked = counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())).toList();
        if (ranked.isEmpty() || ranked.get(0).getValue() < minimum) return null;
        return ranked.size() == 1 || ranked.get(0).getValue() >= 2 * ranked.get(1).getValue() ? ranked.get(0).getKey() : null;
    }

    private static boolean namesAState(String folded) {
        for (String word : folded.split(" ")) if (CLINICAL.contains(word)) return true;
        return false;
    }

    private static Set<String> clinicalWords() {
        Set<String> out = new HashSet<>();
        for (String terms : FindingTerms.fr().values()) {
            // The first word of a term names the state (« carie », « couronne »); the rest qualifies it.
            for (String term : terms.split(",")) {
                String first = fold(term).split(" ")[0];
                if (first.length() >= 5 && !first.startsWith("dent")) out.add(first);
            }
        }
        return out;
    }

    static String fold(String text) {
        return Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^\\p{L}\\p{Nd}]+", " ").trim();
    }
}
