package com.orthoflow.consultation.infrastructure.extraction;

import static org.assertj.core.api.Assertions.assertThat;

import com.orthoflow.clinical.domain.model.FindingCatalog;
import com.orthoflow.clinical.domain.model.FindingTerms;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The reading is given the chart's vocabulary and answers a finding with its codes
 * (AUDIT-CONSULTATION-VOCABULARY-2026-12-13, phase 1).
 */
class ChartVocabularyTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 10, 1);

    private static final String TRANSCRIPT = """
            la trente-six pull pite irréversible il y a une carie distale profonde
            la quatorze fêlure de l'émail à surveiller
            la dix-sept pas de carie pas de mobilité
            la vingt-cinq rien à signaler
            la quarante-six si on laisse traîner ça finira en abcès""";

    private static ConsultationDraftParser.Result parse(String mentions) {
        String answer = """
                {"patient": {}, "chiefComplaint": null, "activeTreatments": [], "allergies": [],
                 "medicalHistory": [], "treatmentPlan": [], "nextAppointment": null, "payments": [],
                 "chartMentions": %s}""".formatted(mentions);
        return ConsultationDraftParser.parse(answer, TRANSCRIPT, List.of(), TODAY, "deepseek:test");
    }

    @Test
    void theVocabularyNamesEveryStateTheChartHasAndNoOther() {
        // "note" is a free-text note on a tooth, not a state anyone names.
        assertThat(FindingTerms.codes()).containsExactlyInAnyOrderElementsOf(
                FindingCatalog.codes().stream().filter(code -> !code.equals("note")).toList());
        assertThat(FindingTerms.fr().get("craze_lines")).contains("fêlures amélaires");
        assertThat(FindingTerms.fr().values()).allSatisfy(words -> assertThat(words).isNotBlank());
    }

    @Test
    void theFullReadingCarriesTheVocabularyAndAsksForCodes() {
        String system = ConsultationPromptBuilder.system("French", List.of());

        assertThat(system).contains("VOCABULAIRE DES CONSTATS (code | termes)")
                .contains("craze_lines | fêlures amélaires")
                .contains("codes : les codes du VOCABULAIRE DES CONSTATS")
                .contains("\"codes\": [\"caries\"]")
                .contains("pas un acte prévu (il va dans treatmentPlan)")
                // Homophones both ways, and a condition on an act kept in its notes.
                .contains("26. Un mot courant à côté d'un numéro de dent")
                .contains("27. Un examen ou un avis que le dentiste demande AVANT un acte")
                .doesNotContain("{{");
    }

    @Test
    void theTailReadingIsNotAskedForCodesItHasNoVocabularyFor() {
        String system = ConsultationPromptBuilder.systemTail("French");

        assertThat(system).doesNotContain("VOCABULAIRE DES CONSTATS").doesNotContain("\"codes\"")
                .contains("pas un acte prévu").doesNotContain("{{");
    }

    @Test
    void keepsTheCodesTheChartHasEachOnceAndDropsInventedOnes() {
        var result = parse("""
                [{"teeth": "36", "finding": "pulpite irréversible avec carie distale profonde",
                  "codes": ["irreversible_pulpitis_symptomatic", "deep_caries", "deep_caries", "pulpite_grave", "note", 7],
                  "quote": "la trente-six pull pite irréversible il y a une carie distale profonde"}]""");

        assertThat(result.chartMentions()).singleElement().satisfies(mention -> {
            assertThat(mention.codes()).containsExactly("irreversible_pulpitis_symptomatic", "deep_caries");
            assertThat(mention.finding()).isEqualTo("pulpite irréversible avec carie distale profonde");
        });
    }

    @Test
    void aMentionWithoutCodesStillReachesTheBrowserForItsLexicon() {
        var result = parse("""
                [{"teeth": "14", "finding": "fêlure de l'émail à surveiller", "quote": "la quatorze fêlure de l'émail"}]""");

        assertThat(result.chartMentions()).singleElement().satisfies(mention -> assertThat(mention.codes()).isEmpty());
    }

    @Test
    void aNegationWithNoCodeIsNotAFinding() {
        var result = parse("""
                [{"teeth": "17", "finding": "pas de carie, pas de mobilité", "codes": [],
                  "quote": "la dix-sept pas de carie pas de mobilité"},
                 {"teeth": "17", "finding": "pas de carie, pas de mobilité", "codes": ["normal"],
                  "quote": "la dix-sept pas de carie pas de mobilité"},
                 {"teeth": "25", "finding": "rien à signaler", "codes": ["normal"], "quote": "la vingt-cinq rien à signaler"}]""");

        assertThat(result.chartMentions()).extracting(ConsultationDraftParser.ChartMention::teeth).containsExactly("25");
        assertThat(result.dropped()).isEqualTo(2);
    }
}
