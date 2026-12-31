package com.orthoflow.patient.application.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Moroccan names as recognisers write them, against the way a clinic files them. */
class NameSoundTest {

    private static double heard(String said, String first, String last) {
        return NameSound.likeness(NameSound.of(said), first, last);
    }

    @ParameterizedTest
    @CsvSource({
            "بناني, Salma, Bennani", "سلمى بناني, Salma, Bennani", "محمد الفاسي, Mohammed, El Fassi", "يوسف العلوي, Youssef, Alaoui",
            "خديجة بن علي, Khadija, Benali", "أشرف واجد, Achraf, Ouajid", "عبد اللطيف الشرقاوي, Abdellatif, Cherkaoui", "آية, Aya, Tazi",
            "الوافي, Hanane, El Ouafi", "ياسين, Yassine, Berrada", "مروان, Marwane, Idrissi", "فاطمة الزهراء, Fatima Zahra, Kettani",
            "Benani Selma, Salma, Bennani", "Elfassi, Omar, El Fassi", "Shraibi, Nadia, Chraibi", "Wahbi, Said, Ouahbi", "Hélène, Helene, Martin"})
    void aNameIsFoundHoweverItWasWritten(String said, String first, String last) {
        assertThat(heard(said, first, last)).as(said).isGreaterThanOrEqualTo(0.8);
    }

    @ParameterizedTest
    @CsvSource({"بناني, Karim, Tazi", "سلمى, Khadija, Berrada", "Martin, Salma, Bennani", "Alaoui, Youssef, Fassi", "كريم, Omar, Idrissi"})
    void anotherNameIsNot(String said, String first, String last) {
        assertThat(heard(said, first, last)).as(said).isLessThan(0.62);
    }

    @Test
    void theExactNameComesBeforeItsNeighbours() {
        assertThat(heard("سلمى", "Salma", "X")).isGreaterThan(heard("سلمى", "Salim", "X"));
        assertThat(heard("Bennani", "A", "Bennani")).isGreaterThan(heard("Bennani", "A", "Benali"));
        assertThat(heard("", "Salma", "Bennani")).isZero();
        assertThat(heard("12", "Salma", "Bennani")).isZero();
    }
}
