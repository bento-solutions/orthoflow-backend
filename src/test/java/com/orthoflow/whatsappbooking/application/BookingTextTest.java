package com.orthoflow.whatsappbooking.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orthoflow.whatsappbooking.application.BookingReader.Read;
import com.orthoflow.whatsappbooking.application.BookingText.Answer;
import com.orthoflow.whatsappbooking.application.BookingText.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;
import java.time.LocalTime;

import static org.assertj.core.api.Assertions.assertThat;

class BookingTextTest {

    @ParameterizedTest
    @ValueSource(strings = {"oui", "Oui !", "OUI.", "ouiii", "ok", "d’accord", "wakha", "واخا", "نعم"})
    void aYesInTheWaysPeopleTypeIt(String text) {
        assertThat(BookingText.answer(text)).isEqualTo(new Answer(Kind.YES, null));
    }

    @Test
    void anAnswerCanNameTheRequestOrTheChoice() {
        assertThat(BookingText.answer("oui 2")).isEqualTo(new Answer(Kind.YES, 2));
        assertThat(BookingText.answer("Non 3")).isEqualTo(new Answer(Kind.NO, 3));
        assertThat(BookingText.answer("٢")).isEqualTo(new Answer(Kind.CHOICE, 2));
    }

    @ParameterizedTest
    @ValueSource(strings = {"oui mais à 18h", "non plutôt mardi", "ok karima lundi 17h", "ouistiti", "123", ""})
    void aSentenceIsNoAnswer(String text) {
        assertThat(BookingText.answer(text)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"karima bnani tnin jay m3a 5 dl 3chiya bghat t7ed senna", "Mme Alaoui demain matin, contrôle", "كريمة بناني الاثنين مع الخمسة",
            "RDV Ahmed 04/01 à 17h", "karima khmis"})
    void whatMayAskForAnAppointmentIsRead(String text) {
        assertThat(BookingText.mayAskForAnAppointment(text)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"acheter du café", "https://example.com/lundi/17", "0661", "omar 0661234567", "wifi 48213377", "loyer 4500", "Vocaldent : c'est noté : Karima, lundi 4 janvier à 17:00."})
    void aNoteALinkOrOurOwnWordsNeverLeaveTheClinic(String text) {
        assertThat(BookingText.mayAskForAnAppointment(text)).isFalse();
    }

    // ── What the model answered, checked ──

    private static Read read(String json) throws Exception {
        return BookingReader.toRead(new ObjectMapper().readTree(json), 3);
    }

    @Test
    void theHourFollowsThePartOfTheDayThatWasSaid() throws Exception {
        assertThat(read("{\"hour\":5,\"part_of_day\":\"AFTERNOON\"}").times()).containsExactly(LocalTime.of(17, 0));
        assertThat(read("{\"hour\":17,\"part_of_day\":\"AFTERNOON\"}").times()).containsExactly(LocalTime.of(17, 0));
        assertThat(read("{\"hour\":9,\"minute\":30,\"part_of_day\":\"MORNING\"}").times()).containsExactly(LocalTime.of(9, 30));
        assertThat(read("{\"hour\":5,\"part_of_day\":\"UNSAID\"}").times()).containsExactly(LocalTime.of(5, 0), LocalTime.of(17, 0));
        assertThat(read("{\"hour\":12}").times()).containsExactly(LocalTime.NOON);
        assertThat(read("{\"hour\":-1}").times()).isEmpty();
        assertThat(read("{\"hour\":29}").times()).isEmpty();
    }

    @Test
    void aDateThatIsNotTheWeekdaySaidIsNotBelieved() throws Exception {
        assertThat(read("{\"date\":\"2027-01-04\",\"weekday_said\":\"MONDAY\"}").day()).isEqualTo(LocalDate.of(2027, 1, 4));
        assertThat(read("{\"date\":\"2027-01-05\",\"weekday_said\":\"MONDAY\"}").day()).isNull();
        assertThat(read("{\"date\":\"lundi\"}").day()).isNull();
        assertThat(read("{\"date\":\"2027-01-05\",\"weekday_said\":\"\"}").day()).isEqualTo(LocalDate.of(2027, 1, 5));
    }

    @Test
    void aKindOfVisitThatWasNotOfferedIsIgnored() throws Exception {
        assertThat(read("{\"visit_type\":3}").visitType()).isEqualTo(2);
        assertThat(read("{\"visit_type\":4}").visitType()).isEqualTo(-1);
        assertThat(read("{\"visit_type\":0}").visitType()).isEqualTo(-1);
    }
}
