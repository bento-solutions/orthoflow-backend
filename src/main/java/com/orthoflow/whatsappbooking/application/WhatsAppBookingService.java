package com.orthoflow.whatsappbooking.application;

import com.orthoflow.assistant.application.AssistantException;
import com.orthoflow.auth.domain.model.Permission;
import com.orthoflow.booking.application.service.BookingService;
import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.common.tenancy.PracticeZone;
import com.orthoflow.messaging.application.dto.OutgoingMessage;
import com.orthoflow.messaging.application.service.MessageService;
import com.orthoflow.messaging.application.service.StaffNotifier;
import com.orthoflow.messaging.domain.model.MessageChannel;
import com.orthoflow.messaging.domain.model.MessagePurpose;
import com.orthoflow.messaging.infrastructure.MessagingProperties;
import com.orthoflow.patient.application.port.PatientLookup;
import com.orthoflow.patient.application.port.PatientLookup.Namesake;
import com.orthoflow.patient.application.port.PatientSummary;
import com.orthoflow.scheduling.application.dto.AppointmentRequest;
import com.orthoflow.scheduling.application.port.OpeningHoursProvider;
import com.orthoflow.scheduling.application.service.AppointmentService;
import com.orthoflow.scheduling.application.service.SlotFinder;
import com.orthoflow.scheduling.domain.model.Appointment;
import com.orthoflow.scheduling.domain.model.AppointmentType;
import com.orthoflow.scheduling.infrastructure.adapter.persistence.AppointmentJpaRepository;
import com.orthoflow.scheduling.infrastructure.adapter.persistence.AppointmentTypeJpaRepository;
import com.orthoflow.team.application.dto.PractitionerDtos;
import com.orthoflow.team.application.service.PractitionerService;
import com.orthoflow.whatsappbooking.application.BookingReader.Read;
import com.orthoflow.whatsappbooking.application.BookingText.Answer;
import com.orthoflow.whatsappbooking.application.BookingText.Kind;
import com.orthoflow.whatsappbooking.infrastructure.WhatsAppBookingStore;
import com.orthoflow.whatsappbooking.infrastructure.WhatsAppBookingStore.Incoming;
import com.orthoflow.whatsappbooking.infrastructure.WhatsAppBookingStore.Question;
import com.orthoflow.whatsappbooking.infrastructure.WhatsAppBookingStore.Request;
import com.orthoflow.whatsappbooking.infrastructure.WhatsAppBookingStore.Status;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * From "karima bnani tnin m3a 5 dl 3chiya, bghat t7eyed senna" to an appointment, in the clinic's WhatsApp
 * chat with itself. What is not certain (which patient, which practitioner, which hour) is asked with
 * numbered answers; then the whole appointment is written out, and it is booked only when somebody
 * replies "oui". Nothing here cancels, moves or creates a patient, and the replies give a name and an
 * hour, never anything from the record: whoever holds the phone reads them.
 */
@Slf4j
@Service
@RequiredArgsConstructor
class WhatsAppBookingService {

    static final String BOOKED_BY = "WhatsApp du cabinet";
    /** An older message may have been dealt with otherwise since, or say "tomorrow" of another day. */
    static final Duration TOO_LATE = Duration.ofMinutes(30);
    /** How long a question waits. */
    static final Duration OPEN_FOR = Duration.ofMinutes(30);
    /** WhatsApp dates a message to the second, by its own clock. */
    private static final Duration CLOCKS = Duration.ofSeconds(2);
    private static final int DEFAULT_MINUTES = 30;
    private static final int OTHER_TIMES = 4;
    private static final int MAX_DAYS_AHEAD = 400;
    /** The kind of visit when the message does not tell. */
    private static final List<String> USUAL_TYPES = List.of("CHECKUP", "INITIAL_CONSULTATION");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.FRENCH);
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm");

    private final BookingReader reader;
    private final WhatsAppBookingStore store;
    private final MessagingProperties properties;
    private final PatientLookup patients;
    private final PractitionerService practitioners;
    private final AppointmentTypeJpaRepository types;
    private final AppointmentJpaRepository appointments;
    private final AppointmentService appointmentService;
    private final SlotFinder slots;
    private final OpeningHoursProvider openingHours;
    private final BookingService onlineBooking;
    private final MessageService messages;
    private final StaffNotifier notifier;
    private final PracticeZone zones;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    void handle(Incoming m) {
        try {
            if (m.answer()) {
                answer(m);
            } else {
                request(m);
            }
        } catch (RuntimeException e) {
            // The type alone: a message can quote what was being written, and that names a patient.
            log.warn("A WhatsApp booking message could not be handled: {}", e.getClass().getSimpleName());
            log.debug("WhatsApp booking failure", e);
            finish(m, "je n'ai pas pu traiter ce message. Rien n'a été ajouté : passez par l'agenda.");
        }
    }

    // ── A request ──

    private void request(Incoming m) {
        ZoneId zone = zones.of(m.practiceId());
        OffsetDateTime now = OffsetDateTime.now();
        if (m.sentAt().isBefore(now.minus(TOO_LATE))) {
            boolean recent = m.sentAt().isAfter(now.minusDays(1));
            finish(m, recent ? "message de " + HOUR.format(m.sentAt().atZoneSameInstant(zone))
                    + " reçu trop tard, rien n'a été ajouté. Renvoyez-le s'il est toujours valable." : null);
            return;
        }
        int limit = properties.getWhatsapp().getBooking().getDailyLimit();
        int today = store.requestsSince(m.practiceId(), now.atZoneSameInstant(zone).toLocalDate().atStartOfDay(zone).toOffsetDateTime());
        if (today > limit) {
            finish(m, today == limit + 1 ? "la limite de " + limit + " demandes par jour est atteinte. Passez par l'agenda jusqu'à demain." : null);
            return;
        }

        List<AppointmentType> kinds = types.findByPracticeIdAndActiveTrueOrderByDisplayOrderAscNameFrAsc(m.practiceId());
        List<Read> reads;
        try {
            // Outside any transaction: the model takes seconds.
            reads = reader.read(m.practiceId(), m.body(), m.sentAt().atZoneSameInstant(zone), kinds.stream().map(AppointmentType::getNameFr).toList());
        } catch (AssistantException e) {
            finish(m, e.getCode() == AssistantException.Code.BUDGET_REACHED
                    ? "le budget de l'assistant est épuisé pour ce mois. Rien n'a été ajouté : passez par l'agenda."
                    : "la lecture du message ne répond pas pour le moment. Rien n'a été ajouté : renvoyez-le ou passez par l'agenda.");
            return;
        }
        tx.executeWithoutResult(s -> {
            if (!store.done(m)) return;
            for (Read read : reads) {
                // One that names several patients would put each one's name in the others' appointments.
                start(m, read, reads.size() == 1 ? m.body().trim() : "", kinds, zone);
            }
        });
    }

    private void start(Incoming m, Read read, String message, List<AppointmentType> kinds, ZoneId zone) {
        List<String> missing = new ArrayList<>();
        if (read.name().isBlank()) missing.add("le nom du patient");
        if (read.day() == null) missing.add("le jour (par exemple « lundi » ou « 04/01 »)");
        if (read.times().isEmpty()) missing.add("l'heure");
        if (!missing.isEmpty()) {
            say(m.practiceId(), m.replyTo(), null, "je n'ai pas compris " + String.join(", ni ", missing)
                    + (read.name().isBlank() ? "" : " pour " + read.name()) + ". Renvoyez le message complet.");
            return;
        }
        OffsetDateTime now = OffsetDateTime.now();
        List<OffsetDateTime> starts = read.times().stream().map(t -> read.day().atTime(t).atZone(zone).toOffsetDateTime())
                .filter(t -> t.isAfter(now)).toList();
        if (starts.isEmpty() || starts.get(0).isAfter(now.plusDays(MAX_DAYS_AHEAD))) {
            say(m.practiceId(), m.replyTo(), null, "le " + DAY.format(read.day()) + " à "
                    + HOUR.format(read.times().get(read.times().size() - 1)) + (starts.isEmpty() ? " est déjà passé" : " est trop loin")
                    + ". Renvoyez le message avec la bonne date pour " + read.name() + ".");
            return;
        }
        Set<Integer> used = store.open(m.practiceId()).stream().map(Request::number).collect(Collectors.toSet());
        int number = IntStream.iterate(1, i -> i + 1).filter(i -> !used.contains(i)).findFirst().orElseThrow();
        AppointmentType kind = read.visitType() >= 0 ? kinds.get(read.visitType())
                : kinds.stream().filter(t -> USUAL_TYPES.contains(t.getCode())).findFirst().orElse(kinds.isEmpty() ? null : kinds.get(0));
        Request r = new Request(UUID.randomUUID(), m.practiceId(), Status.ASKING, number, null, List.of(), message, m.replyTo(), read.name(),
                starts, read.reason().isBlank() ? null : read.reason(), null, named(m.practiceId(), read.practitioner()),
                kind == null ? null : kind.getId(), now.plus(OPEN_FOR));
        store.insert(advance(r));
    }

    /** The one practitioner whose name the message gives. */
    private UUID named(UUID practiceId, String said) {
        Set<String> words = words(said);
        List<UUID> found = practitioners.list(practiceId, false).stream()
                .filter(p -> words(p.displayName()).stream().anyMatch(words::contains)).map(PractitionerDtos.Response::id).toList();
        return found.size() == 1 ? found.get(0) : null;
    }

    private static Set<String> words(String name) {
        return Arrays.stream(BookingText.plain(name).split("[^\\p{L}]+"))
                .filter(w -> w.length() > 2 && !w.equals("docteur") && !w.equals("doctor")).collect(Collectors.toSet());
    }

    // ── What is still open about it, one question at a time ──

    /** Asks the next question, or writes the appointment out; closes the request when it cannot be booked. */
    private Request advance(Request r) {
        ZoneId zone = zones.of(r.practiceId());
        if (r.patientId() == null) {
            List<Namesake> found = patients.findByName(r.practiceId(), r.heardName());
            if (found.isEmpty()) {
                return close(r, "aucun patient ne s'appelle « " + r.heardName() + " ». Créez sa fiche dans Vocaldent, puis renvoyez le message.");
            }
            if (found.size() > 1) {
                return ask(r, Question.PATIENT, "quel patient, pour « " + r.heardName() + " » ?", found, n -> n.id().toString(),
                        n -> n.fullName() + (n.birthYear() == null ? "" : ", " + n.birthYear()) + (n.patientCode() == null ? "" : ", dossier " + n.patientCode()));
            }
            r = r.patient(found.get(0).id());
        }
        String patient = patientName(r);

        List<PractitionerDtos.Response> team = practitioners.list(r.practiceId(), false);
        if (r.practitionerId() == null && !team.isEmpty()) {
            UUID usual = patients.findPrimaryPractitionerId(r.patientId()).orElse(null);
            if (team.size() == 1) {
                r = r.practitioner(team.get(0).id());
            } else if (team.stream().anyMatch(p -> p.id().equals(usual))) {
                r = r.practitioner(usual);
            } else {
                return ask(r, Question.PRACTITIONER, "avec quel praticien, pour " + patient + " ?", team, p -> p.id().toString(), PractitionerDtos.Response::displayName);
            }
        }

        if (neverOpen(r.practiceId())) {
            return close(r, "les horaires du cabinet ne sont pas réglés dans Vocaldent. Réglez-les, puis renvoyez le message.");
        }
        int minutes = minutes(r);
        Request current = r;
        List<OffsetDateTime> open = r.starts().stream().filter(t -> isOpen(current, t, minutes, zone)).toList();
        if (open.isEmpty()) {
            return close(r, "le cabinet est fermé le " + DAY.format(r.starts().get(0).atZoneSameInstant(zone)) + " à "
                    + r.starts().stream().map(t -> hour(t, zone)).collect(Collectors.joining(" comme à ")) + ". Renvoyez le message pour " + patient + " avec une autre heure.");
        }
        if (open.size() > 1) {
            return ask(r, Question.TIME, "à quelle heure, pour " + patient + " ?", open, OffsetDateTime::toString, t -> hour(t, zone));
        }
        OffsetDateTime start = open.get(0);
        r = r.at(start);

        List<Appointment> sameDay = day(r, start, zone).stream().filter(a -> a.getPatientId().equals(current.patientId())).toList();
        if (sameDay.stream().anyMatch(a -> overlaps(a, start, minutes))) {
            return close(r, patient + " a déjà un rendez-vous le " + when(start, zone) + ". Rien n'a été ajouté.");
        }
        if (!isFree(r, start, minutes, zone)) {
            List<OffsetDateTime> others = otherTimes(r, start, minutes, zone);
            String taken = "le " + when(start, zone) + " est déjà pris.";
            return others.isEmpty() ? close(r, taken + " Plus rien n'est libre ce jour-là : renvoyez le message pour " + patient + " avec un autre jour.")
                    : ask(r, Question.TIME, taken + " Autre heure ce jour-là pour " + patient + " ?", others, OffsetDateTime::toString, t -> hour(t, zone));
        }
        return propose(r, patient, team, sameDay, minutes, zone);
    }

    private Request propose(Request r, String patient, List<PractitionerDtos.Response> team, List<Appointment> sameDay, int minutes, ZoneId zone) {
        StringBuilder text = new StringBuilder("ajouter ce rendez-vous ?\n\n").append(patient).append('\n')
                .append(when(r.starts().get(0), zone)).append(" (").append(minutes).append(" min)\n");
        if (r.reason() != null) text.append("Motif : ").append(r.reason()).append('\n');
        if (r.appointmentTypeId() != null) {
            types.findByIdAndPracticeId(r.appointmentTypeId(), r.practiceId()).ifPresent(t -> text.append("Type : ").append(t.getNameFr()).append('\n'));
        }
        if (team.size() > 1) {
            team.stream().filter(p -> p.id().equals(r.practitionerId())).forEach(p -> text.append("Praticien : ").append(p.displayName()).append('\n'));
        }
        if (!sameDay.isEmpty()) {
            text.append("Attention : déjà un rendez-vous ce jour-là à ").append(hour(sameDay.get(0).getDateTime(), zone)).append(".\n");
        }
        boolean alone = store.open(r.practiceId()).stream().allMatch(o -> o.id().equals(r.id()));
        String which = alone ? "" : " " + r.number();
        say(r.practiceId(), r.replyTo(), r.id(), text + "\nRépondez OUI" + which + " pour l'ajouter, NON" + which + " pour annuler.");
        return r.status(Status.PROPOSED);
    }

    private <T> Request ask(Request r, Question question, String text, List<T> choices, Function<T, String> value, Function<T, String> label) {
        StringBuilder out = new StringBuilder(text);
        for (int i = 0; i < choices.size(); i++) out.append('\n').append(i + 1).append(". ").append(label.apply(choices.get(i)));
        say(r.practiceId(), r.replyTo(), r.id(), out + "\n\nRépondez par le numéro, ou NON pour annuler.");
        return r.asking(question, choices.stream().map(value).toList());
    }

    private Request close(Request r, String why) {
        say(r.practiceId(), r.replyTo(), r.id(), why);
        return r.status(Status.CLOSED);
    }

    // ── An answer ──

    private void answer(Incoming m) {
        try {
            tx.executeWithoutResult(s -> {
                if (store.done(m)) answer(m, BookingText.answer(m.body()));
            });
        } catch (DataIntegrityViolationException | ConflictException e) {
            // Somebody took the slot in the agenda at the same moment. The database said so after the checks here
            // had passed, and undid everything: look again, which now offers other times.
            tx.executeWithoutResult(s -> {
                if (!store.done(m)) return;
                target(m, BookingText.answer(m.body())).ifPresent(r -> save(advance(r)));
            });
        }
    }

    private void answer(Incoming m, Answer answer) {
        Request r = target(m, answer).orElse(null);
        if (r == null) return;
        if (answer.kind() != Kind.NO && !store.toldBy(r, m.sentAt().plus(CLOCKS))) {
            say(r.practiceId(), r.replyTo(), null, "cette réponse est partie avant ma question sur " + r.heardName() + ". Lisez-la, puis répondez.");
            return;
        }
        switch (answer.kind()) {
            case NO -> save(close(r, "annulé, rien n'a été ajouté" + (r.patientId() == null ? "" : " pour " + patientName(r)) + "."));
            case YES -> {
                if (r.status() == Status.PROPOSED) confirm(r);
                else say(r.practiceId(), r.replyTo(), r.id(), "répondez d'abord par le numéro de votre choix, ou NON pour annuler.");
            }
            case CHOICE -> {
                if (r.status() != Status.ASKING) say(r.practiceId(), r.replyTo(), r.id(), "répondez OUI pour ajouter ce rendez-vous, NON pour annuler.");
                else if (answer.number() < 1 || answer.number() > r.options().size()) {
                    say(r.practiceId(), r.replyTo(), r.id(), "répondez par un numéro de 1 à " + r.options().size() + ", ou NON pour annuler.");
                } else {
                    String chosen = r.options().get(answer.number() - 1);
                    save(advance(switch (r.question()) {
                        case PATIENT -> r.patient(UUID.fromString(chosen));
                        case PRACTITIONER -> r.practitioner(UUID.fromString(chosen));
                        case TIME -> r.at(OffsetDateTime.parse(chosen));
                    }));
                }
            }
        }
    }

    /** The request an answer is about: the one it quotes, the one it numbers, or the only one it can mean. Says so and gives none otherwise. */
    private Optional<Request> target(Incoming m, Answer answer) {
        UUID practiceId = m.practiceId();
        UUID quoted = store.quoted(practiceId, m.quotedWamid()).orElse(null);
        List<Request> open = store.open(practiceId);
        List<Request> meant = open;
        if (quoted != null) {
            meant = open.stream().filter(r -> r.id().equals(quoted)).toList();
            if (meant.isEmpty()) {
                say(practiceId, m.replyTo(), null, "cette demande n'est plus en attente. Renvoyez-la si besoin.");
                return Optional.empty();
            }
        } else if (open.isEmpty()) {
            if (store.lastExpired(practiceId)) {
                say(practiceId, m.replyTo(), null, "la demande a expiré, rien n'a été ajouté. Renvoyez-la.");
            }
            return Optional.empty();
        } else if (answer.kind() != Kind.CHOICE && answer.number() != null) {
            meant = open.stream().filter(r -> r.number() == answer.number()).toList();
        } else if (open.size() > 1 && answer.kind() != Kind.NO) {
            Status status = answer.kind() == Kind.YES ? Status.PROPOSED : Status.ASKING;
            meant = open.stream().filter(r -> r.status() == status).toList();
        }
        if (meant.size() != 1) {
            ZoneId zone = zones.of(practiceId);
            say(practiceId, m.replyTo(), null, "plusieurs demandes attendent :\n" + open.stream()
                    .map(r -> r.number() + ". " + (r.patientId() == null ? r.heardName() : patientName(r)) + ", " + when(r.starts().get(0), zone))
                    .collect(Collectors.joining("\n")) + (answer.kind() == Kind.CHOICE
                    ? "\n\nRépondez en citant le message concerné." : "\n\nPrécisez le numéro, par exemple OUI " + open.get(0).number() + " ou NON " + open.get(0).number() + "."));
            return Optional.empty();
        }
        return store.lockOpen(practiceId, meant.get(0).id());
    }

    private void confirm(Request r) {
        // The same lock as online booking: two people cannot be given the last free moment.
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?::text))", Object.class, "booking:" + r.practiceId());
        ZoneId zone = zones.of(r.practiceId());
        OffsetDateTime start = r.starts().get(0);
        int minutes = minutes(r);
        if (!start.isAfter(OffsetDateTime.now())) {
            save(close(r, "cette heure est passée, rien n'a été ajouté."));
            return;
        }
        boolean twice = day(r, start, zone).stream().anyMatch(a -> a.getPatientId().equals(r.patientId()) && overlaps(a, start, minutes));
        if (twice || !isOpen(r, start, minutes, zone) || !isFree(r, start, minutes, zone)) {
            // The agenda changed since it was proposed: say so, and offer what is left.
            save(advance(r));
            return;
        }
        AppointmentRequest booking = new AppointmentRequest();
        booking.setPatientId(r.patientId());
        booking.setDateTime(start);
        booking.setDurationMinutes(minutes);
        booking.setPractitionerId(r.practitionerId());
        booking.setAppointmentTypeId(r.appointmentTypeId());
        if (r.appointmentTypeId() == null) booking.setType(r.reason() == null ? "Consultation" : r.reason());
        booking.setNotes((r.reason() == null ? "" : r.reason() + "\n") + "Via WhatsApp" + (r.message().isEmpty() ? "" : " : « " + r.message() + " »"));
        UUID appointmentId = appointmentService.createAppointment(booking, r.practiceId(), BOOKED_BY).getId();
        store.booked(r, appointmentId);

        String what = patientName(r) + ", " + when(start, zone);
        say(r.practiceId(), r.replyTo(), r.id(), "c'est noté : " + what + ".");
        notifier.toPermission(r.practiceId(), Permission.AGENDA_MANAGE, MessagePurpose.GENERIC, "Rendez-vous ajouté par WhatsApp",
                what + ", depuis le numéro du cabinet.", "APPOINTMENT", appointmentId);
    }

    // ── The agenda ──

    private int minutes(Request r) {
        return r.appointmentTypeId() == null ? DEFAULT_MINUTES
                : types.findByIdAndPracticeId(r.appointmentTypeId(), r.practiceId()).map(AppointmentType::getDefaultDurationMinutes).orElse(DEFAULT_MINUTES);
    }

    private boolean neverOpen(UUID practiceId) {
        return IntStream.rangeClosed(1, 7).allMatch(d -> openingHours.forWeekday(practiceId, d).isEmpty());
    }

    private boolean isOpen(Request r, OffsetDateTime start, int minutes, ZoneId zone) {
        var local = start.atZoneSameInstant(zone);
        return openingHours.forWeekday(r.practiceId(), local.getDayOfWeek().getValue()).filter(h -> {
            // In minutes of the day: a visit that ends at midnight or later would wrap round as a time.
            int from = local.toLocalTime().toSecondOfDay() / 60;
            int to = from + minutes;
            int close = h.close().getHour() == 23 && h.close().getMinute() == 59 ? 24 * 60 : h.close().toSecondOfDay() / 60;
            boolean inBreak = h.breakStart() != null && h.breakEnd() != null
                    && from < h.breakEnd().toSecondOfDay() / 60 && to > h.breakStart().toSecondOfDay() / 60;
            return from >= h.open().toSecondOfDay() / 60 && to <= close && !inBreak;
        }).isPresent();
    }

    private boolean isFree(Request r, OffsetDateTime start, int minutes, ZoneId zone) {
        LocalDate day = start.atZoneSameInstant(zone).toLocalDate();
        return slots.isFree(r.practiceId(), start, minutes, r.practitionerId(), onlineBooking.holds(r.practiceId(), day, zone))
                && !crowded(r, day(r, start, zone), start, minutes);
    }

    /**
     * Visits entered without a practitioner belong to nobody, so neither the free slots nor the database see
     * them as taking this one's time. Here they do: as many visits at once as there are practitioners.
     */
    private boolean crowded(Request r, List<Appointment> day, OffsetDateTime start, int minutes) {
        int team = practitioners.list(r.practiceId(), false).size();
        return team > 0 && day.stream().filter(a -> overlaps(a, start, minutes)).count() >= team;
    }

    private List<OffsetDateTime> otherTimes(Request r, OffsetDateTime wanted, int minutes, ZoneId zone) {
        LocalDate date = wanted.atZoneSameInstant(zone).toLocalDate();
        List<Appointment> day = day(r, wanted, zone);
        OffsetDateTime now = OffsetDateTime.now();
        return slots.freeSlots(r.practiceId(), date, minutes, r.practitionerId(), 0, 15, onlineBooking.holds(r.practiceId(), date, zone)).stream()
                .filter(t -> t.isAfter(now) && !crowded(r, day, t, minutes))
                .sorted(Comparator.comparing(t -> Duration.between(wanted, t).abs())).limit(OTHER_TIMES).sorted().toList();
    }

    private List<Appointment> day(Request r, OffsetDateTime when, ZoneId zone) {
        OffsetDateTime from = when.atZoneSameInstant(zone).toLocalDate().atStartOfDay(zone).toOffsetDateTime();
        return appointments.agenda(r.practiceId(), from, from.plusDays(1), null, null, null, null).stream().filter(a -> a.getStatus().holdsASlot()).toList();
    }

    private static boolean overlaps(Appointment a, OffsetDateTime start, int minutes) {
        return a.getDateTime().isBefore(start.plusMinutes(minutes)) && a.getDateTime().plusMinutes(a.getDurationMinutes()).isAfter(start);
    }

    // ── Words ──

    private String patientName(Request r) {
        return patients.findSummary(r.patientId()).map(PatientSummary::fullName).orElse(r.heardName());
    }

    private static String when(OffsetDateTime t, ZoneId zone) {
        return DAY.format(t.atZoneSameInstant(zone)) + " à " + hour(t, zone);
    }

    private static String hour(OffsetDateTime t, ZoneId zone) {
        return HOUR.format(t.atZoneSameInstant(zone));
    }

    private void save(Request r) {
        store.update(r, OffsetDateTime.now().plus(OPEN_FOR));
    }

    /** Marks the message handled, and answers it when there is something to say. */
    private void finish(Incoming m, String text) {
        tx.executeWithoutResult(s -> {
            if (store.done(m) && text != null) say(m.practiceId(), m.replyTo(), null, text);
        });
    }

    private void say(UUID practiceId, String to, UUID requestId, String text) {
        messages.enqueue(OutgoingMessage.builder().practiceId(practiceId).channel(MessageChannel.WHATSAPP).purpose(MessagePurpose.GENERIC)
                .recipient("+" + to).language("fr").body(BookingText.SIGNATURE + text)
                .relatedType(WhatsAppBookingStore.RELATED_TYPE).relatedId(requestId)
                // To the clinic's own number: no patient's agreement is involved.
                .skipConsentCheck(true).build());
    }
}
