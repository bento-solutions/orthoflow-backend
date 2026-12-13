package com.orthoflow.voice.infrastructure.nlu;

import static org.assertj.core.api.Assertions.assertThat;

import com.orthoflow.voice.application.dto.InterpretRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The interpretation fallback is told each finding code with its French terms (vocabulary audit, phase 6). */
class NluPromptVocabularyTest {

    @Test
    void eachCodeComesWithTheWordsADentistSaysForIt() {
        InterpretRequest request = new InterpretRequest();
        request.setTranscript("la quatorze fêlure de l'émail");
        request.setFindingCodes(List.of("craze_lines", "caries", "unknown_code"));

        String system = new NluPromptBuilder().systemPrompt(request);

        assertThat(system).contains("FINDING VOCABULARY (code | French terms)")
                .contains("craze_lines | fêlures amélaires, microfissures\n")
                .contains("caries | carie\n")
                // A code the vocabulary has no words for is still offered, bare.
                .contains("unknown_code\n");
    }
}
