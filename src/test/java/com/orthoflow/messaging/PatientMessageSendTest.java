package com.orthoflow.messaging;

import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.messaging.application.service.PatientWhatsAppService;
import com.orthoflow.messaging.infrastructure.MessagingProperties;
import com.orthoflow.billing.presentation.controller.InvoiceController;
import com.orthoflow.reminders.application.service.ReminderService;
import com.orthoflow.testsupport.PostgresTestSupport;
import com.orthoflow.testsupport.SpringDbTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A message someone asked for either leaves, or says why it did not. */
class PatientMessageSendTest extends SpringDbTest {

    @Autowired private PatientWhatsAppService whatsApp;
    @Autowired private ReminderService reminders;
    @Autowired private InvoiceController invoices;
    @Autowired private MessagingProperties properties;

    private final MessagingProperties.WhatsApp saved = new MessagingProperties.WhatsApp();
    private JdbcTemplate jdbc;
    private UUID practice;
    private UUID user;
    private UUID patient;

    @BeforeEach
    void setUp() {
        MessagingProperties.WhatsApp w = properties.getWhatsapp();
        saved.setEnabled(w.isEnabled());
        saved.setApiKey(w.getApiKey());
        saved.setBaseUrl(w.getBaseUrl());
        w.setEnabled(true);
        w.setApiKey("test");
        w.setBaseUrl("http://127.0.0.1:1");
        jdbc = PostgresTestSupport.jdbc();
        practice = PostgresTestSupport.newPractice(jdbc);
        user = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, first_name, last_name, role, practice_id) VALUES (?, ?, 'x', 'A', 'B', 'DOCTOR', ?)",
                user, user + "@x.ma", practice);
        patient = UUID.randomUUID();
        jdbc.update("INSERT INTO patients (id, practice_id, first_name, last_name, phone) VALUES (?, ?, 'Salma', 'Bennani', '0611223344')", patient, practice);
        jdbc.update("INSERT INTO patient_channel_consent (patient_id, channel, opted_in) VALUES (?, 'WHATSAPP', true)", patient);
        signInAs(user, practice);
    }

    @AfterEach
    void restore() {
        MessagingProperties.WhatsApp w = properties.getWhatsapp();
        w.setEnabled(saved.isEnabled());
        w.setApiKey(saved.getApiKey());
        w.setBaseUrl(saved.getBaseUrl());
    }

    private int queued() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM message_outbox WHERE practice_id = ?", Integer.class, practice);
    }

    private UUID invoice(String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO invoices (id, practice_id, patient_id, invoice_number, status, issue_date, currency, subtotal, tax_amount, total, region_code, created_by) "
                + "VALUES (?, ?, ?, ?, ?, CURRENT_DATE, 'MAD', 1500, 0, 1500, 'MA', ?)", id, practice, patient, "F-" + id.toString().substring(0, 8), status, user);
        return id;
    }

    private UUID appointment(OffsetDateTime at) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO appointments (id, practice_id, patient_id, date_time, type) VALUES (?, ?, ?, ?, 'Contrôle')", id, practice, patient, at);
        return id;
    }

    @Test
    void aMessageGoesToTheNumberOnThePatientsFile() {
        var sent = whatsApp.sendText(practice, patient, "  Bonjour Salma  ", user);
        assertThat(sent.patientName()).isEqualTo("Salma Bennani");
        assertThat(jdbc.queryForMap("SELECT channel, body, recipient, created_by FROM message_outbox WHERE id = ?", sent.messageId()))
                .containsEntry("channel", "WHATSAPP").containsEntry("body", "Bonjour Salma")
                .containsEntry("recipient", sent.phone()).containsEntry("created_by", user);
        assertThat(sent.phone()).contains("611223344");
    }

    @Test
    void itSaysWhyAPatientCannotBeReached() {
        properties.getWhatsapp().setEnabled(false);
        assertThatThrownBy(() -> whatsApp.sendText(practice, patient, "x", user)).isInstanceOf(ConflictException.class).hasMessageContaining("not connected");
        properties.getWhatsapp().setEnabled(true);
        jdbc.update("UPDATE patient_channel_consent SET opted_in = FALSE WHERE patient_id = ?", patient);
        assertThatThrownBy(() -> whatsApp.sendText(practice, patient, "x", user)).isInstanceOf(ConflictException.class).hasMessageContaining("not agreed");
        jdbc.update("UPDATE patients SET phone = NULL WHERE id = ?", patient);
        assertThatThrownBy(() -> whatsApp.sendText(practice, patient, "x", user)).isInstanceOf(ConflictException.class).hasMessageContaining("no phone");
        assertThat(queued()).isZero();
    }

    @Test
    void anotherClinicsPatientVisitAndInvoiceDoNotExist() {
        UUID visit = appointment(OffsetDateTime.now().plusDays(1));
        UUID bill = invoice("SENT");
        UUID other = PostgresTestSupport.newPractice(jdbc);
        signInTo(other);
        assertThatThrownBy(() -> whatsApp.sendText(other, patient, "x", user)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> reminders.remindAppointment(other, user, visit)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> reminders.remindInvoice(other, user, bill)).isInstanceOf(NotFoundException.class);
        assertThat(queued()).isZero();
    }

    @Test
    void anIssuedInvoiceIsSentAndADraftIsNot() {
        assertThatThrownBy(() -> invoices.sendWhatsApp(invoice("DRAFT"), null)).isInstanceOf(ConflictException.class).hasMessageContaining("draft");
        assertThatThrownBy(() -> invoices.sendWhatsApp(invoice("CANCELLED"), null)).isInstanceOf(ConflictException.class);
        assertThat(queued()).isZero();
        invoices.sendWhatsApp(invoice("SENT"), null);
        assertThat(jdbc.queryForMap("SELECT purpose, attachment_file_id IS NOT NULL AS pdf FROM message_outbox WHERE practice_id = ?", practice))
                .containsEntry("purpose", "PATIENT_DOCUMENT").containsEntry("pdf", true);
    }

    @Test
    void aReminderLeavesOnceADay() {
        UUID visit = appointment(OffsetDateTime.now().plusDays(1));
        assertThat(reminders.remindAppointment(practice, user, visit).channel()).isEqualTo("WHATSAPP");
        assertThatThrownBy(() -> reminders.remindAppointment(practice, user, visit)).isInstanceOf(ConflictException.class).hasMessageContaining("already sent today");
        UUID bill = invoice("SENT");
        reminders.remindInvoice(practice, user, bill);
        assertThatThrownBy(() -> reminders.remindInvoice(practice, user, bill)).isInstanceOf(ConflictException.class);
        assertThat(queued()).isEqualTo(2);
    }

    @Test
    void aPastVisitOrAPaidInvoiceIsNotReminded() {
        UUID past = appointment(OffsetDateTime.now().minusHours(1));
        assertThatThrownBy(() -> reminders.remindAppointment(practice, user, past)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> reminders.remindInvoice(practice, user, invoice("PAID"))).isInstanceOf(ConflictException.class);
        assertThat(queued()).isZero();
    }
}
