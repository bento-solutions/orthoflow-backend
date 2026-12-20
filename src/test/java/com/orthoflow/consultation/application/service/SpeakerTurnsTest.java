package com.orthoflow.consultation.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orthoflow.consultation.domain.model.ConsultationTranscriptLine.Speaker;
import com.orthoflow.voice.infrastructure.stt.RecordingTranscript.Word;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SpeakerTurnsTest {

    /** A real answer of Scribe v3 to a synthetic consultation: a doctor, a patient and an assistant. */
    static List<Word> recorded(String name) throws Exception {
        try (InputStream in = SpeakerTurnsTest.class.getResourceAsStream("/stt/" + name)) {
            List<Word> words = new ArrayList<>();
            for (JsonNode w : new ObjectMapper().readTree(in).path("words")) {
                if (!"word".equals(w.path("type").asText())) continue;
                words.add(new Word(w.path("text").asText(), w.path("start").asDouble(), w.path("end").asDouble(), w.path("speaker_id").asText()));
            }
            return words;
        }
    }

    private static List<Word> say(String speaker, double start, String text) {
        List<Word> out = new ArrayList<>();
        for (String word : text.split(" ")) {
            out.add(new Word(word, start, start + 0.2, speaker));
            start += 0.25;
        }
        return out;
    }

    private static List<SpeakerTurns.Turn> turns(List<Word>... said) {
        List<Word> all = new ArrayList<>();
        for (List<Word> part : said) all.addAll(part);
        return SpeakerTurns.cut(all);
    }

    @ParameterizedTest
    @ValueSource(strings = {"consultation-3-voices-clean.json", "consultation-3-voices-noisy.json"})
    void theDoctorIsToldFromThePatientInARealAnswer(String file) throws Exception {
        List<SpeakerTurns.Turn> turns = SpeakerTurns.cut(recorded(file));
        String doctor = SpeakerTurns.doctor(turns);

        assertThat(doctor).isNotNull();
        List<String> doctors = turns.stream().filter(t -> SpeakerTurns.roleOf(t, doctor) == Speaker.DOCTOR).map(SpeakerTurns.Turn::text).toList();
        List<String> others = turns.stream().filter(t -> SpeakerTurns.roleOf(t, doctor) == Speaker.OTHER).map(SpeakerTurns.Turn::text).toList();
        assertThat(doctors).anyMatch(t -> t.startsWith("Calypso") && t.contains("36") && t.contains("carie"));
        assertThat(doctors).noneMatch(t -> t.contains("46"));
        assertThat(others).anyMatch(t -> t.contains("46") && t.contains("couronne"));
        assertThat(others).anyMatch(t -> t.contains("aspiration"));
    }

    @Test
    void aRefusalDoesNotTravelWithTheFindingThatFollowsIt() {
        assertThat(turns(say("a", 0, "Non, pas aujourd'hui."), say("a", 1.2, "Récession sur la 31")))
                .extracting(SpeakerTurns.Turn::text).containsExactly("Non, pas aujourd'hui.", "Récession sur la 31");
    }

    @Test
    void aSentenceIsCutAtAnotherVoiceALongSilenceAndTheWakeWord() {
        assertThat(turns(say("a", 0, "Dent 16"), say("b", 0.5, "Aïe"), say("a", 0.8, "carie"), say("a", 3, "distale Calypso dent 17")))
                .extracting(SpeakerTurns.Turn::text).containsExactly("Dent 16", "Aïe", "carie", "distale", "Calypso dent 17");
    }

    @Test
    void aBreathInsideASentenceDoesNotCutIt() {
        assertThat(turns(say("a", 0, "Dent 16,"), say("a", 1.1, "carie occlusale"))).hasSize(1);
    }

    @Test
    void withoutAWakeWordTheVoiceThatDictatesIsTheDoctors() {
        List<SpeakerTurns.Turn> turns = turns(say("a", 0, "Dent 16 carie"), say("b", 2, "la 46 avait une couronne"),
                say("a", 5, "Dent 17 amalgame"), say("a", 8, "Dent 24 carie distale"));
        assertThat(SpeakerTurns.doctor(turns)).isEqualTo("a");
    }

    @Test
    void inDoubtNobodyIsTheDoctor() {
        assertThat(SpeakerTurns.doctor(turns(say("a", 0, "Calypso dent 16 carie")))).as("one voice").isNull();
        assertThat(SpeakerTurns.doctor(turns(say("a", 0, "Calypso dent 16"), say("b", 2, "Calypso dent 17")))).as("both call").isNull();
        assertThat(SpeakerTurns.doctor(turns(say("a", 0, "Dent 16 carie"), say("b", 2, "Bonjour")))).as("one finding").isNull();
    }
}
