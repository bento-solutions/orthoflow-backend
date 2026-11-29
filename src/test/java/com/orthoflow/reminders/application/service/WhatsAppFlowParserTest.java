package com.orthoflow.reminders.application.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WhatsAppFlowParserTest {

    @Test
    void parsesLateYesNoRepliesAcrossLanguages() {
        assertThat(WhatsAppAppointmentFlowService.interpretLateYesNo("YES")).isEqualTo(WhatsAppAppointmentFlowService.YesNo.YES);
        assertThat(WhatsAppAppointmentFlowService.interpretLateYesNo("oui, je serai en retard")).isEqualTo(WhatsAppAppointmentFlowService.YesNo.YES);
        assertThat(WhatsAppAppointmentFlowService.interpretLateYesNo("نعم")).isEqualTo(WhatsAppAppointmentFlowService.YesNo.YES);

        assertThat(WhatsAppAppointmentFlowService.interpretLateYesNo("NO")).isEqualTo(WhatsAppAppointmentFlowService.YesNo.NO);
        assertThat(WhatsAppAppointmentFlowService.interpretLateYesNo("Non")).isEqualTo(WhatsAppAppointmentFlowService.YesNo.NO);
        assertThat(WhatsAppAppointmentFlowService.interpretLateYesNo("لا")).isEqualTo(WhatsAppAppointmentFlowService.YesNo.NO);
        assertThat(WhatsAppAppointmentFlowService.interpretLateYesNo("je serai à l'heure")).isEqualTo(WhatsAppAppointmentFlowService.YesNo.NO);

        assertThat(WhatsAppAppointmentFlowService.interpretLateYesNo("oui mais je préfère décaler à demain")).isNull();
    }

    @Test
    void parsesArrivalYesNoRepliesAcrossLanguages() {
        assertThat(WhatsAppAppointmentFlowService.interpretArrivalYesNo("Yes")).isEqualTo(WhatsAppAppointmentFlowService.YesNo.YES);
        assertThat(WhatsAppAppointmentFlowService.interpretArrivalYesNo("Oui je suis là")).isEqualTo(WhatsAppAppointmentFlowService.YesNo.YES);
        assertThat(WhatsAppAppointmentFlowService.interpretArrivalYesNo("وصلت")).isEqualTo(WhatsAppAppointmentFlowService.YesNo.YES);

        assertThat(WhatsAppAppointmentFlowService.interpretArrivalYesNo("No")).isEqualTo(WhatsAppAppointmentFlowService.YesNo.NO);
        assertThat(WhatsAppAppointmentFlowService.interpretArrivalYesNo("pas encore")).isEqualTo(WhatsAppAppointmentFlowService.YesNo.NO);
        assertThat(WhatsAppAppointmentFlowService.interpretArrivalYesNo("لا")).isEqualTo(WhatsAppAppointmentFlowService.YesNo.NO);
    }

    @Test
    void parsesSlotChoiceDigits1Through3() {
        assertThat(WhatsAppAppointmentFlowService.interpretSlotChoice("1")).isEqualTo(1);
        assertThat(WhatsAppAppointmentFlowService.interpretSlotChoice("2)")).isEqualTo(2);
        assertThat(WhatsAppAppointmentFlowService.interpretSlotChoice("3 - ok")).isEqualTo(3);
        assertThat(WhatsAppAppointmentFlowService.interpretSlotChoice("4")).isNull();
    }
}
