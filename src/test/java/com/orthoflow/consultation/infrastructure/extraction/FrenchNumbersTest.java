package com.orthoflow.consultation.infrastructure.extraction;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class FrenchNumbersTest {

    private static List<Long> read(String text) {
        return FrenchNumbers.spoken(TranscriptText.normalize(text));
    }

    @Test
    void readsToothNumbers() {
        assertThat(read("la quarante-six absente")).containsExactly(46L);
        assertThat(read("seize, vingt et un, dix-sept, trente-six")).containsExactly(16L, 21L, 17L, 36L);
        assertThat(read("la dix-huit non pardon la dix-sept")).containsExactly(18L, 17L);
        assertThat(read("soixante et onze, quatre-vingt-cinq")).containsExactly(71L, 85L);
    }

    @Test
    void readsAmounts() {
        assertThat(read("trois mille cinq cents dirhams")).containsExactly(3500L);
        assertThat(read("mille deux cents dirhams")).containsExactly(1200L);
        assertThat(read("huit cents dirhams")).containsExactly(800L);
        assertThat(read("quatre-vingt-dix-huit")).containsExactly(98L);
        assertThat(read("soixante-dix-sept")).containsExactly(77L);
        assertThat(read("deux cent cinquante")).containsExactly(250L);
    }

    @Test
    void separatesNumbersFrenchWouldNotJoin() {
        // "la quinze six cents": the tooth, then the price.
        assertThat(read("un composite sur la quinze six cents dirhams")).containsExactly(1L, 15L, 600L);
        assertThat(read("deux trois")).containsExactly(2L, 3L);
        assertThat(read("quarante-six carie et dent quarante-sept")).containsExactly(46L, 47L);
    }

    @Test
    void ignoresTextWithoutNumbers() {
        assertThat(read("pas de mobilité, couronne à remplacer")).isEmpty();
        assertThat(read("")).isEmpty();
    }

    @Test
    void anAmountSaidInWordsIsSaid() {
        String said = TranscriptText.normalize("puis une couronne céramique, trois mille cinq cents dirhams");
        assertThat(TranscriptText.saysAmount(said, new BigDecimal("3500"))).isTrue();
        assertThat(TranscriptText.saysAmount(said, new BigDecimal("3500.00"))).isTrue();
        assertThat(TranscriptText.saysAmount(said, new BigDecimal("2500"))).isFalse();
        assertThat(TranscriptText.saysAmount(said, new BigDecimal("3500.50"))).isFalse();
    }

    @Test
    void aToothSaidInWordsKeepsItsFinding() {
        String transcript = "la quarante-six absente\nla vingt-sept carie distale";
        String json = """
                {"patient":{},"chiefComplaint":null,"activeTreatments":[],"allergies":[],"medicalHistory":[],
                 "treatmentPlan":[],"nextAppointment":null,"payments":[],
                 "chartMentions":[{"teeth":"46","finding":"absente","quote":"la quarante-six absente"},
                                  {"teeth":"27","finding":"carie distale","quote":"la vingt-sept carie distale"},
                                  {"teeth":"28","finding":"carie","quote":"la vingt-sept carie distale"}]}
                """;

        ConsultationDraftParser.Result result =
                ConsultationDraftParser.parse(json, transcript, List.of(), LocalDate.of(2026, 10, 1), "test");

        assertThat(result.chartMentions()).extracting(ConsultationDraftParser.ChartMention::teeth)
                .containsExactly("46", "27");
        assertThat(result.dropped()).isEqualTo(1); // 28 is not in its quote
    }
}
