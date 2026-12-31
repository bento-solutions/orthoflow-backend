package com.orthoflow.dataimport.application;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ValuesTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "1985-03-25|1985-03-25", "25/03/1985|1985-03-25", "25.03.85|1985-03-25", "25-3-1985|1985-03-25", "5/3/09|2009-03-05",
            "25 mars 1985|1985-03-25", "1er janvier 2001|2001-01-01", "25-Mar-85|1985-03-25", "lundi 12 août 2019|2019-08-12", "March 25, 1985|1985-03-25",
            "25/03/1985 00:00:00|1985-03-25", "31131|1985-03-25", "19850325|1985-03-25", "03/25/1985|1985-03-25", "12 juillet 1990|1990-07-12", "12 juin 1990|1990-06-12",
            "25 مارس 1985|1985-03-25", "12 غشت 2010|2010-08-12"})
    void readsABirthday(String written, LocalDate expected) {
        assertThat(Values.date(written, false, true)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"31/02/1985", "34 ans", "1985", "inconnue", "0612345678", "45/12/1990"})
    void doesNotInventADate(String written) {
        assertThat(Values.date(written, false, true)).isNull();
    }

    @Test
    void readsAMonthFirstColumn() {
        assertThat(Values.monthFirst(List.of("03/04/1985", "03/25/1985"))).isTrue();
        assertThat(Values.monthFirst(List.of("03/04/1985", "25/03/1985"))).isFalse();
        assertThat(Values.date("03/04/1985", true, true)).isEqualTo(LocalDate.of(1985, 3, 4));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "612345678|0612345678", "0612345678|0612345678", "06 12 34 56 78|0612345678", "06.12.34.56.78|0612345678", "06-12-34-56-78|0612345678",
            "+212 6 12 34 56 78|+212612345678", "00212612345678|+212612345678", "212612345678|+212612345678", "+212 (0) 612345678|+212612345678", "Tel: 0522 33 44 55|0522334455"})
    void readsATelephone(String written, String expected) {
        assertThat(Values.phones(written)).containsExactly(expected);
    }

    @Test
    void readsTwoTelephonesInOneCell() {
        assertThat(Values.phones("0612345678 / 0522334455")).containsExactly("0612345678", "0522334455");
        assertThat(Values.phones("0612345678 ou 0661000000")).containsExactly("0612345678", "0661000000");
        assertThat(Values.phones("12")).isEmpty();
        assertThat(Values.roundedByExcel("6,12346E+08")).isTrue();
        assertThat(Values.phones("6,12346E+08")).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"300|300", "300 DH|300", "1 200,50 MAD|1200.50", "1.200,50|1200.50", "1,200.50|1200.50", "1.250 DH|1250", "1.2500|1.2500", "300,-|300", "2 500 dhs|2500", "0.5|0.5"})
    void readsAPrice(String written, BigDecimal expected) {
        assertThat(Values.number(written)).isEqualByComparingTo(expected);
    }

    @Test
    void aRangeIsNotAPrice() {
        assertThat(Values.number("300 - 400")).isNull();
        assertThat(Values.number("sur devis")).isNull();
        assertThat(Values.number("300/400")).isNull();
    }

    @Test
    void readsHours() {
        assertThat(Values.times("14:30")).containsExactly(LocalTime.of(14, 30));
        assertThat(Values.times("9h")).containsExactly(LocalTime.of(9, 0));
        assertThat(Values.times("9h30")).containsExactly(LocalTime.of(9, 30));
        assertThat(Values.times("2:30 PM")).containsExactly(LocalTime.of(14, 30));
        assertThat(Values.times("3pm")).containsExactly(LocalTime.of(15, 0));
        assertThat(Values.times("09:00 - 09:45")).containsExactly(LocalTime.of(9, 0), LocalTime.of(9, 45));
        assertThat(Values.times("12 avril")).isEmpty();
        assertThat(Values.minutes("1h30")).isEqualTo(90);
        assertThat(Values.minutes("45 min")).isEqualTo(45);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "false|ALAOUI Fatima Zahra|ALAOUI|Fatima Zahra", "false|Fatima Zahra ALAOUI|ALAOUI|Fatima Zahra", "false|Mme EL IDRISSI Salma|EL IDRISSI|Salma",
            "false|El Idrissi Salma|El Idrissi|Salma", "false|Alaoui Karim|Alaoui|Karim", "true|Karim Alaoui|Alaoui|Karim", "true|Fatima Zahra El Idrissi|El Idrissi|Fatima Zahra",
            "true|Mohamed Amine Tazi|Tazi|Mohamed Amine", "false|Tazi, Mohamed|Tazi|Mohamed", "false|AIT BEN ALI HASSAN|AIT BEN ALI|HASSAN", "true|Salma Ben Omar|Ben Omar|Salma"})
    void cutsAWholeName(boolean firstNameFirst, String whole, String last, String first) {
        Values.Name name = Values.split(whole, firstNameFirst);
        assertThat(name.last()).isEqualTo(last);
        assertThat(name.first()).isEqualTo(first);
    }

    @Test
    void theTitleGivesTheSex() {
        assertThat(Values.split("Mme Alaoui Fatima", false).sex()).isEqualTo("F");
        assertThat(Values.split("M. Alaoui Karim", false).sex()).isEqualTo("M");
        assertThat(Values.split("Alaoui Karim", false).sex()).isNull();
        assertThat(Values.sex("Féminin")).isEqualTo("F");
        assertThat(Values.sex("ذكر")).isEqualTo("M");
    }
}
