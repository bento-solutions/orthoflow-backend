package com.orthoflow.reminders.application.service;

import com.orthoflow.billing.domain.model.Invoice;
import com.orthoflow.billing.domain.model.InvoiceStatus;
import com.orthoflow.billing.domain.model.Payment;
import com.orthoflow.billing.domain.model.PaymentPlanInstalment;
import com.orthoflow.billing.infrastructure.adapter.persistence.InvoiceJpaRepository;
import com.orthoflow.billing.infrastructure.adapter.persistence.PaymentPlanJpaRepository;
import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.common.tenancy.PracticeZone;
import com.orthoflow.export.infrastructure.Cells;
import com.orthoflow.messaging.application.dto.OutgoingMessage;
import com.orthoflow.messaging.application.service.DefaultTemplates;
import com.orthoflow.messaging.application.service.MessageService;
import com.orthoflow.messaging.domain.model.MessageChannel;
import com.orthoflow.messaging.domain.model.MessagePurpose;
import com.orthoflow.messaging.domain.model.OutboxMessage;
import com.orthoflow.patient.application.port.PatientLookup;
import com.orthoflow.patient.application.port.PatientSummary;
import com.orthoflow.publicapi.application.service.PublicLinkService;
import com.orthoflow.publicapi.domain.model.PublicLinkPurpose;
import com.orthoflow.registration.application.service.RegistrationService;
import com.orthoflow.scheduling.domain.model.Appointment;
import com.orthoflow.scheduling.domain.model.AppointmentStatus;
import com.orthoflow.scheduling.infrastructure.adapter.persistence.AppointmentJpaRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * The messages the clinic sends without being asked: tomorrow's appointments,
 * instalments falling due, recall notices, a survey after a visit. Each goes
 * through the outbox in the patient's own language, only to a patient who agreed,
 * and carries a dedupe key, so running a job twice — a restart, an overlapping
 * schedule — never sends anything twice.
 */
@Service
@RequiredArgsConstructor
public class ReminderService {

    private static final Logger log = LoggerFactory.getLogger(ReminderService.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final AppointmentJpaRepository appointments;
    private final PaymentPlanJpaRepository plans;
    private final InvoiceJpaRepository invoices;
    private final PatientLookup patientLookup;
    private final ChannelPicker channelPicker;
    private final MessageService messages;
    private final PublicLinkService publicLinks;
    private final RegistrationService registrationService;
    private final PracticeZone practiceZone;
    private final JdbcTemplate jdbc;

    @Value("${app.frontend-url:http://localhost:4200}")
    private String frontendUrl;

    /** Reminders for every booked visit on {@code day} that has not had one. Returns how many were queued. */
    @Transactional
    public int queueAppointmentReminders(UUID practiceId, LocalDate day) {
        ZoneId zone = practiceZone.of(practiceId);
        OffsetDateTime from = day.atStartOfDay(zone).toOffsetDateTime();
        List<Appointment> visits = appointments.inStatuses(practiceId, List.of(AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED), from, from.plusDays(1));
        Map<UUID, PatientSummary> patients = patientLookup.findSummaries(visits.stream().map(Appointment::getPatientId).distinct().toList());
        int queued = 0;
        for (Appointment a : visits) {
            PatientSummary p = patients.get(a.getPatientId());
            if (p == null) {
                continue;
            }
            Optional<MessageChannel> channel = channelPicker.pick(p);
            if (channel.isEmpty()) {
                continue;
            }
            String key = "reminder:" + a.getId() + ":" + day;
            if (messages.alreadyQueued(key)) {
                continue;
            }
            enqueueAppointmentReminder(practiceId, zone, a, p, channel.get(), key, null);
            queued++;
        }
        return queued;
    }

    /** Empty when the same reminder was queued meanwhile. */
    private Optional<OutboxMessage> enqueueAppointmentReminder(UUID practiceId, ZoneId zone, Appointment a, PatientSummary p,
                                                     MessageChannel channel, String key, UUID actorId) {
        // Include the personal registration link only when the patient's registration form is still incomplete.
        String registrationSection = "";
        if (!registrationService.isRegistrationCompleted(practiceId, p.id())) {
            try {
                String link = registrationService.issuePersonalRegistrationUrl(practiceId, p.id());
                registrationSection = DefaultTemplates.registrationSnippet(p.preferredLanguage(), link);
            } catch (RuntimeException ex) {
                log.warn("Could not attach registration link to reminder for patient {}: {}", p.id(), ex.getMessage());
            }
        }
        return messages.enqueue(OutgoingMessage.builder().practiceId(practiceId).channel(channel)
                .purpose(MessagePurpose.APPOINTMENT_REMINDER).patientId(p.id()).language(p.preferredLanguage())
                .variables(Map.of(
                        "date", DAY.format(a.getDateTime().atZoneSameInstant(zone)),
                        "time", TIME.format(a.getDateTime().atZoneSameInstant(zone)),
                        "registrationSection", registrationSection))
                .relatedType("APPOINTMENT").relatedId(a.getId()).dedupeKey(key).createdBy(actorId).build());
    }

    /** A notice for every instalment due in {@code daysBefore} days (and the ones due today). */
    @Transactional
    public int queueInstalmentReminders(UUID practiceId, LocalDate today, int daysBefore) {
        LocalDate target = today.plusDays(daysBefore);
        List<PaymentPlanInstalment> due = plans.due(practiceId, target).stream()
                .filter(i -> !i.getDueDate().isBefore(today)).collect(Collectors.toList());
        Map<UUID, PatientSummary> patients = patientLookup.findSummaries(due.stream().map(i -> i.getPlan().getPatientId()).distinct().toList());
        int queued = 0;
        for (PaymentPlanInstalment i : due) {
            PatientSummary p = patients.get(i.getPlan().getPatientId());
            Optional<MessageChannel> channel = p == null ? Optional.empty() : channelPicker.pick(p);
            String key = "instalment:" + i.getId() + ":" + i.getDueDate();
            if (channel.isEmpty() || messages.alreadyQueued(key)) {
                continue;
            }
            messages.enqueue(OutgoingMessage.builder().practiceId(practiceId).channel(channel.get()).purpose(MessagePurpose.INSTALMENT_REMINDER)
                    .patientId(p.id()).language(p.preferredLanguage())
                    .variables(Map.of("date", DAY.format(i.getDueDate()), "amount", Cells.money(i.remaining()), "currency", "MAD"))
                    .relatedType("INSTALMENT").relatedId(i.getId()).dedupeKey(key).build());
            queued++;
        }
        return queued;
    }

    /** Reminder for every unpaid issued invoice whose due date falls on or before {@code today + daysBefore}. */
    @Transactional
    public int queueInvoiceDueReminders(UUID practiceId, LocalDate today, int daysBefore) {
        LocalDate target = today.plusDays(daysBefore);
        LocalDate earliest = today.minusDays(7);
        List<Invoice> due = invoices.findDueInvoices(practiceId, target).stream()
                .filter(inv -> !inv.getDueDate().isBefore(earliest))
                .toList();
        if (due.isEmpty()) {
            return 0;
        }
        Map<UUID, PatientSummary> patients = patientLookup.findSummaries(
                due.stream().map(Invoice::getPatientId).distinct().toList());
        int queued = 0;
        for (Invoice inv : due) {
            BigDecimal paid = inv.getPayments().stream()
                    .map(Payment::getAmount)
                    .filter(Objects::nonNull)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal remaining = (inv.getTotal() == null ? BigDecimal.ZERO : inv.getTotal()).subtract(paid);
            if (remaining.signum() <= 0) {
                continue;
            }
            PatientSummary p = patients.get(inv.getPatientId());
            Optional<MessageChannel> channel = p == null ? Optional.empty() : channelPicker.pick(p);
            String key = "invoice-due:" + inv.getId() + ":" + inv.getDueDate();
            if (channel.isEmpty() || messages.alreadyQueued(key)) {
                continue;
            }
            enqueueInvoiceReminder(practiceId, inv, remaining, p, channel.get(), key, null);
            queued++;
        }
        return queued;
    }

    private Optional<OutboxMessage> enqueueInvoiceReminder(UUID practiceId, Invoice inv, BigDecimal remaining, PatientSummary p,
                                                 MessageChannel channel, String key, UUID actorId) {
        String currency = inv.getCurrency() == null || inv.getCurrency().isBlank() ? "MAD" : inv.getCurrency();
        return messages.enqueue(OutgoingMessage.builder()
                .practiceId(practiceId)
                .channel(channel)
                .purpose(MessagePurpose.INVOICE_DUE_REMINDER)
                .patientId(p.id())
                .language(p.preferredLanguage())
                .variables(Map.of(
                        "invoiceNumber", inv.getInvoiceNumber() == null ? "" : inv.getInvoiceNumber(),
                        "date", DAY.format(inv.getDueDate() == null ? inv.getIssueDate() : inv.getDueDate()),
                        "amount", Cells.money(remaining),
                        "currency", currency))
                .relatedType("INVOICE")
                .relatedId(inv.getId())
                .dedupeKey(key)
                .createdBy(actorId)
                .build());
    }

    // ── Asked for by someone, for one visit or one invoice ──

    /** @param channel WHATSAPP or EMAIL: whichever the patient agreed to */
    public record ReminderQueued(UUID messageId, String patientName, String channel, String recipient) {
    }

    /** Refuses, saying why, where the nightly run would skip: someone is waiting to know. At most once a day per visit. */
    @Transactional
    public ReminderQueued remindAppointment(UUID practiceId, UUID actorId, UUID appointmentId) {
        Appointment a = appointments.findById(appointmentId).filter(x -> practiceId.equals(x.getPracticeId()))
                .orElseThrow(() -> new NotFoundException("Appointment not found"));
        if (!List.of(AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED).contains(a.getStatus())
                || a.getDateTime().isBefore(OffsetDateTime.now())) {
            throw new ConflictException("Only an appointment still to come can be reminded: nothing was sent");
        }
        PatientSummary p = patientLookup.findSummary(a.getPatientId()).orElseThrow(() -> new NotFoundException("Patient not found"));
        String key = askedToday(practiceId, "reminder-asked:" + a.getId());
        return queued(p, enqueueAppointmentReminder(practiceId, practiceZone.of(practiceId), a, p, reachable(p), key, actorId));
    }

    /** The same for what is left to pay on one invoice, due or not. */
    @Transactional
    public ReminderQueued remindInvoice(UUID practiceId, UUID actorId, UUID invoiceId) {
        Invoice inv = invoices.findById(invoiceId).filter(x -> practiceId.equals(x.getPracticeId()))
                .orElseThrow(() -> new NotFoundException("Invoice not found"));
        BigDecimal paid = inv.getPayments().stream().map(Payment::getAmount).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal remaining = (inv.getTotal() == null ? BigDecimal.ZERO : inv.getTotal()).subtract(paid);
        if (!List.of(InvoiceStatus.SENT, InvoiceStatus.PARTIALLY_PAID).contains(inv.getStatus()) || remaining.signum() <= 0) {
            throw new ConflictException("Nothing is left to pay on this invoice, or it is not issued: nothing was sent");
        }
        PatientSummary p = patientLookup.findSummary(inv.getPatientId()).orElseThrow(() -> new NotFoundException("Patient not found"));
        String key = askedToday(practiceId, "invoice-asked:" + inv.getId());
        return queued(p, enqueueInvoiceReminder(practiceId, inv, remaining, p, reachable(p), key, actorId));
    }

    private String askedToday(UUID practiceId, String what) {
        String key = what + ":" + LocalDate.now(practiceZone.of(practiceId));
        if (messages.alreadyQueued(key)) {
            throw alreadySent();
        }
        return key;
    }

    private static ConflictException alreadySent() {
        return new ConflictException("This reminder was already sent today: it was not sent again");
    }

    private MessageChannel reachable(PatientSummary p) {
        return channelPicker.pick(p).orElseThrow(() -> new ConflictException(p.fullName()
                + " has no phone or email on file, or has not agreed to receive messages: nothing was sent"));
    }

    private static ReminderQueued queued(PatientSummary p, Optional<OutboxMessage> queued) {
        OutboxMessage m = queued.orElseThrow(ReminderService::alreadySent);
        return new ReminderQueued(m.getId(), p.fullName(), m.getChannel().name(), m.getRecipient());
    }

    /** "Come and see us": one per patient per month, to the patients staff chose from a recall list. */
    @Transactional
    public int sendRecallReminders(UUID practiceId, UUID actorId, List<UUID> patientIds) {
        String month = LocalDate.now(practiceZone.of(practiceId)).toString().substring(0, 7);
        Map<UUID, PatientSummary> patients = patientLookup.findSummaries(patientIds);
        int queued = 0;
        for (UUID id : patientIds) {
            PatientSummary p = patients.get(id);
            Optional<MessageChannel> channel = p == null ? Optional.empty() : channelPicker.pick(p);
            String key = "recall:" + id + ":" + month;
            if (channel.isPresent() && !messages.alreadyQueued(key)) {
                messages.enqueue(OutgoingMessage.builder().practiceId(practiceId).channel(channel.get())
                        .purpose(MessagePurpose.RECALL).patientId(id).language(p.preferredLanguage()).createdBy(actorId)
                        .relatedType("PATIENT").relatedId(id).dedupeKey(key).build());
                queued++;
            }
        }
        return queued;
    }

    /**
     * Asks for feedback on visits finished {@code delayHours} ago or more, once each.
     * The survey row and its single-use link are created only when there is a way and
     * a right to reach the patient, so an unreachable patient leaves nothing behind.
     */
    @Transactional
    public int requestSurveys(UUID practiceId, OffsetDateTime now, int delayHours) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT a.id, a.patient_id, a.practitioner_id FROM appointments a
                WHERE a.practice_id = ? AND a.status = 'COMPLETED' AND a.finished_at IS NOT NULL
                  AND a.finished_at <= ? AND a.finished_at > ? AND NOT EXISTS (SELECT 1 FROM satisfaction_surveys s WHERE s.appointment_id = a.id)
                ORDER BY a.finished_at LIMIT 200
                """, practiceId, now.minusHours(delayHours), now.minusHours(delayHours).minusHours(24));
        int queued = 0;
        for (Map<String, Object> row : rows) {
            UUID appointmentId = (UUID) row.get("id");
            UUID patientId = (UUID) row.get("patient_id");
            PatientSummary p = patientLookup.findSummary(patientId).orElse(null);
            Optional<MessageChannel> channel = p == null ? Optional.empty() : channelPicker.pick(p);
            if (channel.isEmpty()) {
                continue;
            }
            var link = publicLinks.issue(practiceId, PublicLinkPurpose.SURVEY, "APPOINTMENT", appointmentId, Duration.ofDays(14), 1, null);
            jdbc.update("INSERT INTO satisfaction_surveys (id, practice_id, appointment_id, patient_id, practitioner_id, link_id) VALUES (?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), practiceId, appointmentId, patientId, row.get("practitioner_id"), link.id());
            messages.enqueue(OutgoingMessage.builder().practiceId(practiceId).channel(channel.get()).purpose(MessagePurpose.SURVEY_REQUEST)
                    .patientId(patientId).language(p.preferredLanguage()).variables(Map.of("link", frontendUrl + "/public/survey/" + link.token()))
                    .relatedType("APPOINTMENT").relatedId(appointmentId).dedupeKey("survey:" + appointmentId).build());
            queued++;
        }
        if (queued > 0) {
            log.info("Requested {} satisfaction survey(s) for practice {}", queued, practiceId);
        }
        return queued;
    }
}
