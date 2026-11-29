package com.orthoflow.reminders;

import com.orthoflow.billing.application.dto.CreateInvoiceRequest;
import com.orthoflow.billing.application.dto.InvoiceLineRequest;
import com.orthoflow.billing.application.service.BillingService;
import com.orthoflow.billing.application.service.PaymentPlanService;
import com.orthoflow.billing.domain.model.PaymentPlan;
import com.orthoflow.billing.presentation.controller.InvoiceController;
import com.orthoflow.billing.presentation.controller.PatientDevisController;
import com.orthoflow.booking.application.dto.BookingDtos.Availability;
import com.orthoflow.booking.application.dto.BookingDtos.DirectBookRequest;
import com.orthoflow.booking.application.dto.BookingDtos.DirectBookResponse;
import com.orthoflow.booking.application.dto.BookingDtos.Settings;
import com.orthoflow.booking.application.service.BookingService;
import com.orthoflow.booking.application.service.DirectBookingService;
import com.orthoflow.booking.infrastructure.BookingProperties;
import com.orthoflow.clinical.presentation.controller.TreatmentPassportController;
import com.orthoflow.common.tenancy.Tenancy;
import com.orthoflow.consultation.application.dto.ConsultationDocumentRequest;
import com.orthoflow.consultation.presentation.controller.ConsultationController;
import com.orthoflow.messaging.application.service.ConsentService;
import com.orthoflow.messaging.application.service.WhatsAppWebhookService;
import com.orthoflow.messaging.domain.model.MessageChannel;
import com.orthoflow.messaging.infrastructure.MessagingProperties;
import com.orthoflow.publicapi.presentation.PublicDocumentController;
import com.orthoflow.reminders.application.service.MessagingSettingsService;
import com.orthoflow.reminders.application.service.ReminderScheduler;
import com.orthoflow.scheduling.application.service.FrontDeskService;
import com.orthoflow.scheduling.domain.model.FurnitureKind;
import com.orthoflow.scheduling.domain.model.WaitingRoom;
import com.orthoflow.scheduling.domain.model.WaitingRoomFurniture;
import com.orthoflow.scheduling.infrastructure.adapter.persistence.WaitingRoomFurnitureJpaRepository;
import com.orthoflow.scheduling.infrastructure.adapter.persistence.WaitingRoomJpaRepository;
import com.orthoflow.testsupport.PostgresTestSupport;
import com.orthoflow.testsupport.SpringDbTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end verification of the complete clinic WhatsApp workflow against real PostgreSQL.
 */
class WhatsAppWorkflowIntegrationTest extends SpringDbTest {

    private static final String SESSION = "bento-crm-main";
    private static final ZoneId CLINIC_ZONE = ZoneId.of("Africa/Casablanca");

    @Autowired private DirectBookingService directBooking;
    @Autowired private BookingService booking;
    @Autowired private BookingProperties bookingProperties;
    @Autowired private MessagingProperties messagingProperties;
    @Autowired private ReminderScheduler scheduler;
    @Autowired private MessagingSettingsService settingsService;
    @Autowired private WhatsAppWebhookService webhook;
    @Autowired private FrontDeskService frontDesk;
    @Autowired private WaitingRoomJpaRepository waitingRooms;
    @Autowired private WaitingRoomFurnitureJpaRepository furniture;
    @Autowired private BillingService billingService;
    @Autowired private PaymentPlanService paymentPlanService;
    @Autowired private ConsentService consentService;
    @Autowired private InvoiceController invoiceController;
    @Autowired private PatientDevisController devisController;
    @Autowired private ConsultationController consultationController;
    @Autowired private TreatmentPassportController passportController;
    @Autowired private PublicDocumentController publicDocumentController;
    @Autowired private Tenancy tenancy;

    private JdbcTemplate jdbc;
    private UUID practice;
    private UUID doctorUser;
    private UUID typeId;
    private String savedDoctorEmail;
    private final MessagingProperties.WhatsApp savedWa = new MessagingProperties.WhatsApp();

    @BeforeEach
    void setUp() {
        jdbc = PostgresTestSupport.jdbc();
        practice = PostgresTestSupport.newPractice(jdbc);
        savedDoctorEmail = bookingProperties.getDoctorEmail();
        String doctorEmail = "wf-" + practice + "@bentosolutions.com";
        bookingProperties.setDoctorEmail(doctorEmail);

        MessagingProperties.WhatsApp w = messagingProperties.getWhatsapp();
        savedWa.setSessionId(w.getSessionId());
        savedWa.setPracticeId(w.getPracticeId());
        savedWa.setInboundFrom(w.getInboundFrom());
        w.setSessionId(SESSION);
        w.setPracticeId(practice);
        w.setInboundFrom(MessagingProperties.InboundFrom.LANDING_PAGE);

        signInTo(practice);
        booking.saveSettings(practice, new Settings(true, 0, 30, 30, true));
        settingsService.put(practice, new MessagingSettingsService.Settings(true, 20, true, 2, false, 3, 1));

        doctorUser = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, first_name, last_name, role, practice_id, active) "
                        + "VALUES (?, ?, 'x', 'Achraf', 'Ouajid', 'DOCTOR', ?, true)",
                doctorUser, doctorEmail, practice);
        jdbc.update("INSERT INTO practitioners (id, practice_id, user_id, display_name, active) VALUES (?, ?, ?, 'Dr Achraf', true)",
                UUID.randomUUID(), practice, doctorUser);
        typeId = UUID.randomUUID();
        jdbc.update("INSERT INTO appointment_types (id, practice_id, code, name_fr, name_en, name_ar, default_duration_minutes, bookable_online, active) "
                        + "VALUES (?, ?, 'CONSULT', 'Consultation', 'Consultation', 'استشارة', 30, true, true)",
                typeId, practice);
        for (int weekday = 1; weekday <= 7; weekday++) {
            jdbc.update("""
                    INSERT INTO practice_opening_hours (id, practice_id, weekday, closed, open_time, close_time)
                    VALUES (?, ?, ?, FALSE, '09:00', '17:00')
                    """, UUID.randomUUID(), practice, weekday);
        }
        WaitingRoom room = waitingRooms.save(WaitingRoom.builder().practiceId(practice).name("Salle A").active(true).displayOrder(0).build());
        furniture.save(WaitingRoomFurniture.builder()
                .practiceId(practice).waitingRoomId(room.getId()).kind(FurnitureKind.BENCH)
                .seatCount(3).posX(0).posY(0).rotation(0).displayOrder(0).build());
        signOut();
    }

    @AfterEach
    void restore() {
        bookingProperties.setDoctorEmail(savedDoctorEmail);
        MessagingProperties.WhatsApp w = messagingProperties.getWhatsapp();
        w.setSessionId(savedWa.getSessionId());
        w.setPracticeId(savedWa.getPracticeId());
        w.setInboundFrom(savedWa.getInboundFrom());
    }

    private void deliverInbound(String phone, String body) {
        String json = """
                {"events":[{"id":"%s","sessionId":"%s","type":"message.upsert",
                  "data":{"direction":"IN","wamid":"%s","phoneE164":"%s","body":"%s"}}]}
                """.formatted(UUID.randomUUID(), SESSION, UUID.randomUUID(), phone, body);
        assertThat(tenancy.callAcrossClinics(() -> webhook.handle(json))).isEmpty();
    }

    private List<OffsetDateTime> freeSlotsFor(LocalDate day) {
        Availability free = tenancy.callAs(practice, () -> booking.directAvailability(typeId, day, 1, null));
        return free.days().get(day).stream()
                .map(t -> day.atTime(LocalTime.parse(t)).atZone(CLINIC_ZONE).toOffsetDateTime())
                .toList();
    }

    @Test
    void preVisit30MinYesSuggestsNewSlotAndNoSendsConfirmationThanks() {
        LocalDate visitDay = LocalDate.now(CLINIC_ZONE).plusDays(2);
        if (visitDay.getDayOfWeek() == DayOfWeek.SUNDAY) {
            visitDay = visitDay.plusDays(1);
        }
        List<OffsetDateTime> slots = freeSlotsFor(visitDay);
        assertThat(slots).hasSizeGreaterThanOrEqualTo(3);

        DirectBookResponse onTimeBook = tenancy.callAs(practice, () -> directBooking.bookForConfiguredDoctor(
                new DirectBookRequest(typeId, null, slots.get(0), "Nadia OnTime", "0641111111", "+212", null, "en", true, null, null),
                null, "10.0.0.10"));
        DirectBookResponse lateBook = tenancy.callAs(practice, () -> directBooking.bookForConfiguredDoctor(
                new DirectBookRequest(typeId, null, slots.get(1), "Karim Late", "0642222222", "+212", null, "en", true, null, null),
                null, "10.0.0.11"));

        // Booking confirmation queued immediately
        assertThat(jdbc.queryForObject("SELECT count(*) FROM message_outbox WHERE related_id = ? AND purpose = 'BOOKING_CONFIRMED'",
                Integer.class, onTimeBook.appointmentId())).isEqualTo(1);

        // 30 min before first visit
        scheduler.runFrequentFor(practice, slots.get(0).minusMinutes(30));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM message_outbox WHERE related_id = ? AND purpose = 'APPOINTMENT_PRE30_CHECK'",
                Integer.class, onTimeBook.appointmentId())).isEqualTo(1);

        // Patient 1 replies NO (not expecting to be late) -> thanks for confirmation
        deliverInbound("+212641111111", "NO");
        String thanksBody = jdbc.queryForObject(
                "SELECT body FROM message_outbox WHERE related_id = ? AND purpose = 'APPOINTMENT_CONFIRMATION_THANKS'",
                String.class, onTimeBook.appointmentId());
        assertThat(thanksBody).contains("Thank you for your confirmation");

        // 30 min before second visit
        scheduler.runFrequentFor(practice, slots.get(1).minusMinutes(30));
        // Patient 2 replies YES (expects to be late) -> suggested new times
        deliverInbound("+212642222222", "YES");
        String suggestBody = jdbc.queryForObject(
                "SELECT body FROM message_outbox WHERE related_id = ? AND purpose = 'APPOINTMENT_LATE_SUGGEST_TIME'",
                String.class, lateBook.appointmentId());
        assertThat(suggestBody).contains("1)");
        assertThat(jdbc.queryForObject("SELECT status FROM appointments WHERE id = ?", String.class, lateBook.appointmentId()))
                .isEqualTo("LATE");

        // Patient 2 replies "1" to pick the first suggested new time -> rescheduled and confirmed
        deliverInbound("+212642222222", "1");
        assertThat(jdbc.queryForObject("SELECT status FROM appointments WHERE id = ?", String.class, lateBook.appointmentId()))
                .isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM message_outbox WHERE related_id = ? AND purpose = 'APPOINTMENT_CONFIRMED' AND channel = 'WHATSAPP'",
                Integer.class, lateBook.appointmentId())).isEqualTo(1);
    }

    @Test
    void arrivalTimeYesSeatsPatientOnFrontDeskAndNoAsksIfLate() {
        LocalDate visitDay = LocalDate.now(CLINIC_ZONE).plusDays(3);
        if (visitDay.getDayOfWeek() == DayOfWeek.SUNDAY) {
            visitDay = visitDay.plusDays(1);
        }
        List<OffsetDateTime> slots = freeSlotsFor(visitDay);
        assertThat(slots).hasSizeGreaterThanOrEqualTo(3);

        DirectBookResponse arrivedBook = tenancy.callAs(practice, () -> directBooking.bookForConfiguredDoctor(
                new DirectBookRequest(typeId, null, slots.get(0), "Salma Arrived", "0651111111", "+212", null, "en", true, null, null),
                null, "10.0.0.20"));
        DirectBookResponse notHereLate = tenancy.callAs(practice, () -> directBooking.bookForConfiguredDoctor(
                new DirectBookRequest(typeId, null, slots.get(1), "Youssef Delayed", "0652222222", "+212", null, "en", true, null, null),
                null, "10.0.0.21"));
        DirectBookResponse notHereOnTime = tenancy.callAs(practice, () -> directBooking.bookForConfiguredDoctor(
                new DirectBookRequest(typeId, null, slots.get(2), "Amira Prompt", "0653333333", "+212", null, "en", true, null, null),
                null, "10.0.0.22"));

        // Time arrives for slot 0 -> arrival check sent -> patient says YES -> seated on front desk
        scheduler.runFrequentFor(practice, slots.get(0).plusMinutes(1));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM message_outbox WHERE related_id = ? AND purpose = 'APPOINTMENT_ARRIVAL_CHECK'",
                Integer.class, arrivedBook.appointmentId())).isEqualTo(1);
        deliverInbound("+212651111111", "YES");

        var board = tenancy.callAs(practice, () -> frontDesk.board(practice));
        assertThat(board.waiting()).anyMatch(w -> w.appointmentId().equals(arrivedBook.appointmentId()) && w.seatId() != null);
        assertThat(jdbc.queryForObject("SELECT status FROM appointments WHERE id = ?", String.class, arrivedBook.appointmentId()))
                .isEqualTo("ARRIVED");

        // Time arrives for slot 1 -> patient says NO -> asked if late -> patient says YES -> suggested new time
        scheduler.runFrequentFor(practice, slots.get(1).plusMinutes(1));
        deliverInbound("+212652222222", "NO");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM message_outbox WHERE related_id = ? AND purpose = 'APPOINTMENT_ASK_IF_LATE'",
                Integer.class, notHereLate.appointmentId())).isEqualTo(1);
        deliverInbound("+212652222222", "YES");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM message_outbox WHERE related_id = ? AND purpose = 'APPOINTMENT_LATE_SUGGEST_TIME'",
                Integer.class, notHereLate.appointmentId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM appointments WHERE id = ?", String.class, notHereLate.appointmentId()))
                .isEqualTo("LATE");

        // Time arrives for slot 2 -> patient says NO -> asked if late -> patient says NO -> thanks for confirmation
        scheduler.runFrequentFor(practice, slots.get(2).plusMinutes(1));
        deliverInbound("+212653333333", "NO");
        deliverInbound("+212653333333", "NO");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM message_outbox WHERE related_id = ? AND purpose = 'APPOINTMENT_CONFIRMATION_THANKS'",
                Integer.class, notHereOnTime.appointmentId())).isEqualTo(1);
    }

    @Test
    void printedDocumentsAreSentViaWhatsAppWithPublicDownloadLinksAndPaymentDueRemindersQueue() throws Exception {
        UUID patient = PostgresTestSupport.patient(jdbc, practice, "Hiba", "Mansouri", "1992-03-15", "+212661234567", null);
        var authUser = new com.orthoflow.common.security.AuthenticatedUser(doctorUser, "doc@example.com", "DOCTOR", practice);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        authUser, null, List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_DOCTOR"))));
        consentService.recordFor(practice, patient, MessageChannel.WHATSAPP, true, "STAFF");

        // Create an issued invoice due tomorrow
        CreateInvoiceRequest invReq = new CreateInvoiceRequest();
        invReq.setPatientId(patient);
        invReq.setCurrency("MAD");
        invReq.setRegionCode("MA");
        InvoiceLineRequest line = new InvoiceLineRequest();
        line.setActCode("D700");
        line.setLabel("Détartrage");
        line.setQuantity(BigDecimal.ONE);
        line.setUnitPrice(new BigDecimal("600.00"));
        line.setDiscountPct(BigDecimal.ZERO);
        line.setSortOrder(0);
        invReq.setLines(List.of(line));
        var inv = billingService.createInvoice(invReq, doctorUser);
        billingService.issueInvoice(inv.getId(), doctorUser);
        jdbc.update("UPDATE invoices SET due_date = ? WHERE id = ?", LocalDate.now(CLINIC_ZONE).plusDays(1), inv.getId());

        // Also create a payment plan with an instalment due tomorrow
        paymentPlanService.create(practice, doctorUser, patient, new PaymentPlanService.Create(
                null, null, null, new BigDecimal("1200.00"), new BigDecimal("200.00"), 2, PaymentPlan.Frequency.MONTHLY,
                LocalDate.now(CLINIC_ZONE).plusDays(1), null));

        // 1) Print Invoice -> WhatsApp
        invoiceController.pdf(inv.getId(), "fr", true);
        // 2) Print Devis -> WhatsApp
        devisController.pdf(patient, "fr", true);
        // 3) Print Medical Report -> WhatsApp
        consultationController.document(new ConsultationDocumentRequest(
                patient, ConsultationDocumentRequest.Kind.REPORT, "fr", "Compte rendu", "29/11/2026",
                "Dr Achraf", List.of(new ConsultationDocumentRequest.Field("Patient", "Hiba Mansouri")),
                List.of(new ConsultationDocumentRequest.Section("Observations", "Examen normal", null, false, null)),
                "Signature", "Confidentiel"), true);
        // 4) Print Treatment Plan -> WhatsApp
        passportController.pdf(patient, "fr", true);

        List<String> docBodies = jdbc.queryForList(
                "SELECT body FROM message_outbox WHERE patient_id = ? AND purpose = 'PATIENT_DOCUMENT' ORDER BY created_at",
                String.class, patient);
        assertThat(docBodies).hasSize(4);
        assertThat(docBodies).anyMatch(b -> b.contains("facture"));
        assertThat(docBodies).anyMatch(b -> b.contains("devis"));
        assertThat(docBodies).anyMatch(b -> b.contains("compte rendu"));
        assertThat(docBodies).anyMatch(b -> b.contains("plan de traitement"));

        // Verify the expiring public document link serves real PDF bytes
        String firstBody = docBodies.get(0);
        String token = firstBody.substring(firstBody.lastIndexOf('/') + 1).trim();
        var publicRes = publicDocumentController.download(token);
        assertThat(publicRes.getStatusCode().value()).isEqualTo(200);
        assertThat(publicRes.getBody().getInputStream().readNBytes(4)).isEqualTo("%PDF".getBytes());

        // Payment due reminders (both invoice due and instalment due)
        signOut();
        OffsetDateTime at20h = LocalDate.now(CLINIC_ZONE).atTime(20, 0).atZone(CLINIC_ZONE).toOffsetDateTime();
        tenancy.runAs(practice, () -> scheduler.runFor(practice, at20h));
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM message_outbox WHERE patient_id = ? AND purpose = 'INVOICE_DUE_REMINDER'",
                Integer.class, patient)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM message_outbox WHERE patient_id = ? AND purpose = 'INSTALMENT_REMINDER'",
                Integer.class, patient)).isEqualTo(1);
    }
}
