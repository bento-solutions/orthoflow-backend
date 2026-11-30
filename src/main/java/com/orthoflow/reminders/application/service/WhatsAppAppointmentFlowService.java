package com.orthoflow.reminders.application.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orthoflow.auth.domain.model.Permission;
import com.orthoflow.booking.infrastructure.BookingProperties;
import com.orthoflow.common.tenancy.PracticeZone;
import com.orthoflow.messaging.application.dto.OutgoingMessage;
import com.orthoflow.messaging.application.service.ConsentService;
import com.orthoflow.messaging.application.service.MessageService;
import com.orthoflow.messaging.application.service.StaffNotifier;
import com.orthoflow.messaging.domain.model.MessageChannel;
import com.orthoflow.messaging.domain.model.MessagePurpose;
import com.orthoflow.patient.application.port.PatientLookup;
import com.orthoflow.patient.application.port.PatientSummary;
import com.orthoflow.scheduling.application.dto.AppointmentRequest;
import com.orthoflow.scheduling.application.service.AppointmentService;
import com.orthoflow.scheduling.application.service.FrontDeskService;
import com.orthoflow.scheduling.application.service.SlotFinder;
import com.orthoflow.scheduling.application.service.WaitingRoomLayoutService;
import com.orthoflow.scheduling.domain.model.Appointment;
import com.orthoflow.scheduling.domain.model.AppointmentStatus;
import com.orthoflow.scheduling.infrastructure.adapter.persistence.AppointmentJpaRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Manages interactive WhatsApp appointment workflows:
 * <ul>
 *   <li>30 minutes before the visit: asks if the patient expects to be late (YES/NO).
 *       YES suggests new available times; NO confirms and sends thanks.</li>
 *   <li>At appointment time: asks if the patient has arrived (YES/NO).
 *       YES checks the patient in and seats them on the Front Desk board;
 *       NO asks if they are going to be late (YES -> suggest new time, NO -> thanks for confirmation).</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class WhatsAppAppointmentFlowService {

    public enum FlowStep {
        AWAITING_PRE30_LATE_YES_NO,
        ON_TIME_CONFIRMED,
        AWAITING_ARRIVAL_YES_NO,
        AWAITING_ARRIVAL_LATE_YES_NO,
        AWAITING_RESCHEDULE_CHOICE,
        COMPLETED
    }

    public enum YesNo { YES, NO }

    private record FlowRow(UUID id, UUID appointmentId, FlowStep step, String suggestedSlotsJson, OffsetDateTime expiresAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(WhatsAppAppointmentFlowService.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter SHORT_DAY = DateTimeFormatter.ofPattern("dd/MM");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final Pattern DIGIT_CHOICE = Pattern.compile("^([1-3])(?:\\s*[.):\\-]+.*|\\s+.*)?$");
    private static final Set<String> YES_EXACT = Set.of("oui", "ouii", "o", "yes", "y", "yeah", "yep", "ok", "okay", "daccord", "d'accord", "نعم", "أجل", "اجل", "اي", "ايه", "واخا", "1");
    private static final Set<String> NO_EXACT = Set.of("non", "no", "n", "nope", "لا", "2");

    private final AppointmentJpaRepository appointments;
    private final AppointmentService appointmentService;
    private final FrontDeskService frontDeskService;
    private final WaitingRoomLayoutService waitingRoomLayout;
    private final SlotFinder slotFinder;
    private final PatientLookup patientLookup;
    private final ConsentService consent;
    private final MessageService messages;
    private final StaffNotifier notifier;
    private final PracticeZone practiceZone;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final BookingProperties bookingProperties;

    /**
     * Queues the 30-minute pre-visit WhatsApp prompt for visits starting in 25 to 31 minutes.
     */
    @Transactional
    public int queuePreVisitChecks(UUID practiceId, OffsetDateTime now) {
        OffsetDateTime from = now.plusMinutes(25);
        OffsetDateTime to = now.plusMinutes(31);
        List<Appointment> visits = appointments.inStatuses(
                practiceId, List.of(AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED), from, to);
        if (visits.isEmpty()) {
            return 0;
        }
        ZoneId zone = practiceZone.of(practiceId);
        Map<UUID, PatientSummary> patients = patientLookup.findSummaries(
                visits.stream().map(Appointment::getPatientId).distinct().toList());
        int queued = 0;
        for (Appointment a : visits) {
            PatientSummary p = patients.get(a.getPatientId());
            if (!canReachWhatsApp(p)) {
                continue;
            }
            String key = "pre30:" + a.getId() + ":" + a.getDateTime().toInstant().getEpochSecond();
            if (messages.alreadyQueued(key)) {
                continue;
            }
            var local = a.getDateTime().atZoneSameInstant(zone);
            upsertFlow(practiceId, a.getId(), p.id(), FlowStep.AWAITING_PRE30_LATE_YES_NO, null, flowExpiry(a, now));
            messages.enqueue(OutgoingMessage.builder()
                    .practiceId(practiceId)
                    .channel(MessageChannel.WHATSAPP)
                    .purpose(MessagePurpose.APPOINTMENT_PRE30_CHECK)
                    .patientId(p.id())
                    .language(p.preferredLanguage())
                    .variables(Map.of("date", DAY.format(local), "time", TIME.format(local)))
                    .relatedType("APPOINTMENT")
                    .relatedId(a.getId())
                    .dedupeKey(key)
                    .build());
            queued++;
        }
        return queued;
    }

    /**
     * Queues the arrival check when the scheduled appointment time has arrived (within the last 10 minutes)
     * and the patient has not yet checked in.
     */
    @Transactional
    public int queueArrivalChecks(UUID practiceId, OffsetDateTime now) {
        OffsetDateTime from = now.minusMinutes(10);
        List<Appointment> visits = appointments.inStatuses(
                practiceId, List.of(AppointmentStatus.SCHEDULED, AppointmentStatus.CONFIRMED), from, now);
        if (visits.isEmpty()) {
            return 0;
        }
        ZoneId zone = practiceZone.of(practiceId);
        Map<UUID, PatientSummary> patients = patientLookup.findSummaries(
                visits.stream().map(Appointment::getPatientId).distinct().toList());
        int queued = 0;
        for (Appointment a : visits) {
            if (a.getArrivedAt() != null) {
                continue;
            }
            PatientSummary p = patients.get(a.getPatientId());
            if (!canReachWhatsApp(p)) {
                continue;
            }
            String key = "arrival:" + a.getId() + ":" + a.getDateTime().toInstant().getEpochSecond();
            if (messages.alreadyQueued(key)) {
                continue;
            }
            var local = a.getDateTime().atZoneSameInstant(zone);
            upsertFlow(practiceId, a.getId(), p.id(), FlowStep.AWAITING_ARRIVAL_YES_NO, null, flowExpiry(a, now));
            messages.enqueue(OutgoingMessage.builder()
                    .practiceId(practiceId)
                    .channel(MessageChannel.WHATSAPP)
                    .purpose(MessagePurpose.APPOINTMENT_ARRIVAL_CHECK)
                    .patientId(p.id())
                    .language(p.preferredLanguage())
                    .variables(Map.of("date", DAY.format(local), "time", TIME.format(local)))
                    .relatedType("APPOINTMENT")
                    .relatedId(a.getId())
                    .dedupeKey(key)
                    .build());
            queued++;
        }
        return queued;
    }

    /**
     * Handles an inbound WhatsApp message if the patient currently has an active workflow step.
     * Returns true when consumed so the message does not trigger legacy parsers or land unhandled in the inbox.
     */
    @Transactional
    public boolean handleInbound(UUID practiceId, UUID patientId, String phoneDigits, String body) {
        Optional<FlowRow> maybeFlow = findActiveFlow(practiceId, patientId);
        if (maybeFlow.isEmpty()) {
            return false;
        }
        FlowRow flow = maybeFlow.get();
        Appointment a = appointments.findById(flow.appointmentId()).orElse(null);
        if (a == null || !practiceId.equals(a.getPracticeId()) || !a.getStatus().isUpcoming()) {
            return false;
        }
        PatientSummary patient = patientLookup.findSummary(patientId).orElse(null);
        String lang = patient == null || patient.preferredLanguage() == null ? "fr" : patient.preferredLanguage();
        ZoneId zone = practiceZone.of(practiceId);
        OffsetDateTime now = OffsetDateTime.now();

        return switch (flow.step()) {
            case AWAITING_PRE30_LATE_YES_NO -> handlePre30Reply(practiceId, patient, phoneDigits, lang, zone, now, a, body);
            case AWAITING_ARRIVAL_YES_NO -> handleArrivalReply(practiceId, patient, phoneDigits, lang, zone, now, a, body);
            case AWAITING_ARRIVAL_LATE_YES_NO -> handleArrivalLateReply(practiceId, patient, phoneDigits, lang, zone, now, a, body);
            case AWAITING_RESCHEDULE_CHOICE -> handleRescheduleChoice(practiceId, patient, phoneDigits, lang, zone, now, a, flow, body);
            default -> false;
        };
    }

    private boolean handlePre30Reply(UUID practiceId, PatientSummary patient, String phoneDigits, String lang,
                                     ZoneId zone, OffsetDateTime now, Appointment a, String body) {
        YesNo answer = interpretLateYesNo(body);
        if (answer == null) {
            return false;
        }
        if (answer == YesNo.YES) {
            markLateAndSuggestSlots(practiceId, patient, phoneDigits, lang, zone, now, a, body,
                    "Patient en retard (rappel 30 min)");
        } else {
            confirmOnTime(practiceId, patient, phoneDigits, lang, zone, now, a, body, FlowStep.ON_TIME_CONFIRMED);
        }
        return true;
    }

    private boolean handleArrivalReply(UUID practiceId, PatientSummary patient, String phoneDigits, String lang,
                                       ZoneId zone, OffsetDateTime now, Appointment a, String body) {
        YesNo answer = interpretArrivalYesNo(body);
        if (answer == null) {
            return false;
        }
        if (answer == YesNo.YES) {
            var checkedIn = frontDeskService.checkIn(practiceId, a.getId(), null);
            waitingRoomLayout.assignFirstFreeSeat(practiceId, a.getId(), checkedIn.getWaitingRoomId());
            appointments.findById(a.getId()).ifPresent(updated -> {
                updated.setReplyStatus("ARRIVED");
                updated.setReplyReceivedAt(now);
                updated.setReplyNote(clip(body));
                appointments.save(updated);
            });
            upsertFlow(practiceId, a.getId(), a.getPatientId(), FlowStep.COMPLETED, null, now.plusHours(1));
            sendReply(practiceId, patient, phoneDigits, lang, MessagePurpose.APPOINTMENT_ARRIVED_SEATED, a, Map.of(
                    "date", DAY.format(a.getDateTime().atZoneSameInstant(zone)),
                    "time", TIME.format(a.getDateTime().atZoneSameInstant(zone))));
            log.info("Patient {} checked in & seated on front desk via WhatsApp for appointment {}", a.getPatientId(), a.getId());
        } else {
            upsertFlow(practiceId, a.getId(), a.getPatientId(), FlowStep.AWAITING_ARRIVAL_LATE_YES_NO, null, now.plusHours(3));
            sendReply(practiceId, patient, phoneDigits, lang, MessagePurpose.APPOINTMENT_ASK_IF_LATE, a, Map.of(
                    "date", DAY.format(a.getDateTime().atZoneSameInstant(zone)),
                    "time", TIME.format(a.getDateTime().atZoneSameInstant(zone))));
        }
        return true;
    }

    private boolean handleArrivalLateReply(UUID practiceId, PatientSummary patient, String phoneDigits, String lang,
                                           ZoneId zone, OffsetDateTime now, Appointment a, String body) {
        YesNo answer = interpretLateYesNo(body);
        if (answer == null) {
            return false;
        }
        if (answer == YesNo.YES) {
            markLateAndSuggestSlots(practiceId, patient, phoneDigits, lang, zone, now, a, body,
                    "Patient en retard (heure du RDV)");
        } else {
            confirmOnTime(practiceId, patient, phoneDigits, lang, zone, now, a, body, FlowStep.COMPLETED);
        }
        return true;
    }

    private boolean handleRescheduleChoice(UUID practiceId, PatientSummary patient, String phoneDigits, String lang,
                                           ZoneId zone, OffsetDateTime now, Appointment a, FlowRow flow, String body) {
        Integer index = interpretSlotChoice(body);
        if (index == null || flow.suggestedSlotsJson() == null) {
            return false;
        }
        List<OffsetDateTime> slots = readSlots(flow.suggestedSlotsJson());
        if (index < 1 || index > slots.size()) {
            return false;
        }
        OffsetDateTime chosen = slots.get(index - 1);
        if (!slotFinder.isFree(practiceId, chosen, a.getDurationMinutes(), a.getPractitionerId(), List.of())) {
            return false;
        }
        AppointmentRequest update = new AppointmentRequest();
        update.setDateTime(chosen);
        update.setStatus(AppointmentStatus.CONFIRMED);
        appointmentService.updateAppointment(a.getId(), update);
        appointments.findById(a.getId()).ifPresent(updated -> {
            updated.setReplyStatus("CONFIRMED_ON_TIME");
            updated.setReplyReceivedAt(now);
            updated.setReplyNote(clip(body));
            appointments.save(updated);
        });
        upsertFlow(practiceId, a.getId(), a.getPatientId(), FlowStep.COMPLETED, null, chosen.plusHours(2));
        var local = chosen.atZoneSameInstant(zone);
        Map<String, String> vars = Map.of("date", DAY.format(local), "time", TIME.format(local));
        sendReply(practiceId, patient, phoneDigits, lang, MessagePurpose.APPOINTMENT_CONFIRMED, a, vars);
        String name = patient == null ? "Un patient" : patient.fullName();
        notifier.toPermission(practiceId, Permission.AGENDA_MANAGE, MessagePurpose.APPOINTMENT_CONFIRMED,
                "Rendez-vous reporté par le patient",
                name + " a choisi un nouveau créneau le " + vars.get("date") + " à " + vars.get("time") + " (WhatsApp).",
                "APPOINTMENT", a.getId());
        return true;
    }

    public void markLateAndSuggestSlots(UUID practiceId, PatientSummary patient, String phoneDigits, String lang,
                                        ZoneId zone, OffsetDateTime now, Appointment a, String body, String alertTitle) {
        AppointmentRequest change = new AppointmentRequest();
        change.setStatus(AppointmentStatus.LATE);
        appointmentService.updateAppointment(a.getId(), change);
        appointments.findById(a.getId()).ifPresent(updated -> {
            updated.setReplyStatus("CONFIRMED_LATE");
            updated.setReplyReceivedAt(now);
            updated.setReplyNote(clip(body));
            appointments.save(updated);
        });

        List<OffsetDateTime> suggested = suggestNextSlots(practiceId, a, now, zone);
        var apptLocal = a.getDateTime().atZoneSameInstant(zone);
        String name = patient == null ? "Un patient" : patient.fullName();
        notifier.toPermission(practiceId, Permission.AGENDA_MANAGE, MessagePurpose.APPOINTMENT_CONFIRMED,
                alertTitle,
                name + " a signalé du retard pour le rendez-vous de " + TIME.format(apptLocal) + " (WhatsApp).",
                "APPOINTMENT", a.getId());

        if (suggested.isEmpty()) {
            upsertFlow(practiceId, a.getId(), a.getPatientId(), FlowStep.COMPLETED, null, now.plusHours(2));
            sendReply(practiceId, patient, phoneDigits, lang, MessagePurpose.APPOINTMENT_LATE_NO_SLOTS, a,
                    Map.of("date", DAY.format(apptLocal), "time", TIME.format(apptLocal)));
        } else {
            String slotsText = formatSlots(suggested, now.atZoneSameInstant(zone).toLocalDate(), zone, lang);
            upsertFlow(practiceId, a.getId(), a.getPatientId(), FlowStep.AWAITING_RESCHEDULE_CHOICE,
                    writeSlots(suggested), now.plusHours(4));
            sendReply(practiceId, patient, phoneDigits, lang, MessagePurpose.APPOINTMENT_LATE_SUGGEST_TIME, a,
                    Map.of("date", DAY.format(apptLocal), "time", TIME.format(apptLocal), "slotsText", slotsText));
        }
    }

    private void confirmOnTime(UUID practiceId, PatientSummary patient, String phoneDigits, String lang,
                               ZoneId zone, OffsetDateTime now, Appointment a, String body, FlowStep nextStep) {
        if (a.getStatus() == AppointmentStatus.SCHEDULED) {
            AppointmentRequest change = new AppointmentRequest();
            change.setStatus(AppointmentStatus.CONFIRMED);
            appointmentService.updateAppointment(a.getId(), change);
        }
        appointments.findById(a.getId()).ifPresent(updated -> {
            updated.setReplyStatus("CONFIRMED_ON_TIME");
            updated.setReplyReceivedAt(now);
            updated.setReplyNote(clip(body));
            appointments.save(updated);
        });
        upsertFlow(practiceId, a.getId(), a.getPatientId(), nextStep, null, a.getDateTime().plusHours(2));
        var local = a.getDateTime().atZoneSameInstant(zone);
        sendReply(practiceId, patient, phoneDigits, lang, MessagePurpose.APPOINTMENT_CONFIRMATION_THANKS, a,
                Map.of("date", DAY.format(local), "time", TIME.format(local)));
    }

    private List<OffsetDateTime> suggestNextSlots(UUID practiceId, Appointment a, OffsetDateTime now, ZoneId zone) {
        OffsetDateTime minStart = (now.isAfter(a.getDateTime()) ? now : a.getDateTime()).plusMinutes(15);
        LocalDate startDay = minStart.atZoneSameInstant(zone).toLocalDate();
        List<OffsetDateTime> picked = new ArrayList<>(3);
        for (int offset = 0; offset <= 3 && picked.size() < 3; offset++) {
            LocalDate day = startDay.plusDays(offset);
            List<OffsetDateTime> free = slotFinder.freeSlots(
                    practiceId, day, a.getDurationMinutes(), a.getPractitionerId(), 0, 30, List.of());
            for (OffsetDateTime slot : free) {
                if (!slot.isBefore(minStart)) {
                    picked.add(slot);
                    if (picked.size() >= 3) {
                        break;
                    }
                }
            }
        }
        return picked;
    }

    private String formatSlots(List<OffsetDateTime> slots, LocalDate today, ZoneId zone, String lang) {
        String botPhone = bookingProperties != null ? bookingProperties.getBaileysPhoneNumber() : null;
        String digits = (botPhone != null) ? botPhone.replaceAll("[^0-9]", "") : "";
        String waPrefix = digits.isBlank() ? "https://wa.me/?text=" : ("https://wa.me/" + digits + "?text=");

        List<String> parts = new ArrayList<>(slots.size());
        for (int i = 0; i < slots.size(); i++) {
            var local = slots.get(i).atZoneSameInstant(zone);
            String label = local.toLocalDate().equals(today)
                    ? TIME.format(local)
                    : SHORT_DAY.format(local) + " " + TIME.format(local);
            int slotNum = i + 1;
            parts.add(slotNum + ") " + label + " 👉 " + waPrefix + slotNum);
        }
        return String.join("\n", parts);
    }

    private void sendReply(UUID practiceId, PatientSummary patient, String phoneDigits, String lang,
                           MessagePurpose purpose, Appointment a, Map<String, String> variables) {
        if (patient == null && (phoneDigits == null || phoneDigits.isBlank())) {
            return;
        }
        messages.enqueue(OutgoingMessage.builder()
                .practiceId(practiceId)
                .channel(MessageChannel.WHATSAPP)
                .purpose(purpose)
                .patientId(patient == null ? a.getPatientId() : patient.id())
                .recipient(phoneDigits)
                .language(lang)
                .variables(variables)
                .relatedType("APPOINTMENT")
                .relatedId(a.getId())
                .skipConsentCheck(true)
                .build());
    }

    private boolean canReachWhatsApp(PatientSummary p) {
        return p != null && p.phone() != null && !p.phone().isBlank()
                && consent.isOptedIn(p.id(), MessageChannel.WHATSAPP);
    }

    private void upsertFlow(UUID practiceId, UUID appointmentId, UUID patientId, FlowStep step,
                            String suggestedSlotsJson, OffsetDateTime expiresAt) {
        jdbc.update("""
                INSERT INTO whatsapp_appointment_flows (id, practice_id, appointment_id, patient_id, step, suggested_slots_json, prompted_at, expires_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, NOW(), ?, NOW())
                ON CONFLICT (appointment_id) DO UPDATE SET
                    step = EXCLUDED.step,
                    suggested_slots_json = EXCLUDED.suggested_slots_json,
                    responded_at = CASE WHEN EXCLUDED.step = 'COMPLETED' THEN NOW() ELSE whatsapp_appointment_flows.responded_at END,
                    expires_at = EXCLUDED.expires_at,
                    updated_at = NOW()
                """, UUID.randomUUID(), practiceId, appointmentId, patientId, step.name(), suggestedSlotsJson, expiresAt);
    }

    private Optional<FlowRow> findActiveFlow(UUID practiceId, UUID patientId) {
        return jdbc.query("""
                SELECT id, appointment_id, step, suggested_slots_json, expires_at
                FROM whatsapp_appointment_flows
                WHERE practice_id = ? AND patient_id = ?
                  AND step IN ('AWAITING_PRE30_LATE_YES_NO', 'AWAITING_ARRIVAL_YES_NO', 'AWAITING_ARRIVAL_LATE_YES_NO', 'AWAITING_RESCHEDULE_CHOICE')
                  AND expires_at > NOW()
                ORDER BY updated_at DESC
                LIMIT 1
                """, (rs, i) -> new FlowRow(
                rs.getObject("id", UUID.class),
                rs.getObject("appointment_id", UUID.class),
                FlowStep.valueOf(rs.getString("step")),
                rs.getString("suggested_slots_json"),
                rs.getObject("expires_at", OffsetDateTime.class)), practiceId, patientId)
                .stream().findFirst();
    }

    private String writeSlots(List<OffsetDateTime> slots) {
        try {
            return objectMapper.writeValueAsString(slots.stream().map(OffsetDateTime::toString).toList());
        } catch (Exception e) {
            return "[]";
        }
    }

    private List<OffsetDateTime> readSlots(String json) {
        try {
            List<String> raw = objectMapper.readValue(json, new TypeReference<>() {});
            return raw.stream().map(OffsetDateTime::parse).toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    public static YesNo interpretLateYesNo(String body) {
        String text = normalize(body);
        if (text == null || hasRescheduleQuestion(text)) {
            return null;
        }
        if (YES_EXACT.contains(text) || startsWithToken(text, "oui", "yes", "نعم")) {
            return YesNo.YES;
        }
        if (NO_EXACT.contains(text) || startsWithToken(text, "non", "no", "لا")) {
            return YesNo.NO;
        }
        if (containsAny(text, "pas de retard", "a l'heure", "on time", "في الوقت", "لا تأخير")) {
            return YesNo.NO;
        }
        if (containsAny(text, "retard", "late", "متاخر", "تاخر", "ساتاخر", "اتأخر")) {
            return YesNo.YES;
        }
        return null;
    }

    public static YesNo interpretArrivalYesNo(String body) {
        String text = normalize(body);
        if (text == null || hasRescheduleQuestion(text)) {
            return null;
        }
        if (YES_EXACT.contains(text) || startsWithToken(text, "oui", "yes", "نعم")) {
            return YesNo.YES;
        }
        if (NO_EXACT.contains(text) || startsWithToken(text, "non", "no", "لا")) {
            return YesNo.NO;
        }
        if (containsAny(text, "pas encore", "pas arrive", "not yet", "not arrived", "ليس بعد", "لم اصل")) {
            return YesNo.NO;
        }
        if (containsAny(text, "je suis la", "suis la", "arrive", "arrived", "i am here", "im here", "here", "وصلت", "انا هنا")) {
            return YesNo.YES;
        }
        return null;
    }

    public static Integer interpretSlotChoice(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        Matcher m = DIGIT_CHOICE.matcher(body.trim());
        return m.matches() ? Integer.parseInt(m.group(1)) : null;
    }

    private static String normalize(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        String text = Normalizer.normalize(body.trim().toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .replaceAll("[\\s.!,؟?!]+$", "")
                .trim();
        return text.isEmpty() ? null : text;
    }

    private static boolean hasRescheduleQuestion(String text) {
        return containsAny(text, "mais", "but", "plutot", "decaler", "changer", "reschedul");
    }

    private static boolean startsWithToken(String text, String... prefixes) {
        for (String p : prefixes) {
            if (text.equals(p) || text.startsWith(p + " ") || text.startsWith(p + ",")) {
                return true;
            }
        }
        return false;
    }

    private static OffsetDateTime flowExpiry(Appointment a, OffsetDateTime now) {
        OffsetDateTime wall = OffsetDateTime.now().plusHours(4);
        OffsetDateTime appt = a.getDateTime().plusHours(3);
        OffsetDateTime sim = now.plusHours(4);
        OffsetDateTime max = wall.isAfter(appt) ? wall : appt;
        return max.isAfter(sim) ? max : sim;
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) {
                return true;
            }
        }
        return false;
    }

    private static String clip(String body) {
        if (body == null) {
            return null;
        }
        String t = body.trim();
        return t.length() > 300 ? t.substring(0, 300) : t;
    }
}
