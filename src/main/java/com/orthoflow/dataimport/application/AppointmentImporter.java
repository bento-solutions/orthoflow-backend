package com.orthoflow.dataimport.application;

import com.orthoflow.auth.domain.model.Permission;
import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.dataimport.application.Draft.Record;
import com.orthoflow.dataimport.application.Draft.Written;
import com.orthoflow.dataimport.application.Persons.Person;
import com.orthoflow.patient.application.dto.CreatePatientRequest;
import com.orthoflow.patient.application.service.PatientService;
import com.orthoflow.scheduling.domain.model.Appointment;
import com.orthoflow.scheduling.domain.model.AppointmentStatus;
import com.orthoflow.scheduling.domain.repository.AppointmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The agenda: visits to come and visits past. Written past the booking service on purpose: a visit of two
 * years ago has no arrival to stamp, sends no satisfaction survey, and is not news for the open screens.
 */
@Component
@RequiredArgsConstructor
class AppointmentImporter implements KindImporter {

    private static final Column PATIENT = Column.of("patient", "Patient", "Patient", "المريض", 2, "nom et prenom", "nom complet", "nom prenom", "nom du patient", "nom patient",
            "patient name", "=client", "=objet", "=subject", "=titre", "=summary", "=evenement", "=rdv", "prenom et nom", "full name", "=name", "الاسم الكامل", "اسم المريض", "=الاسم");
    private static final Column LAST = Column.of("lastName", "Nom", "Last name", "الاسم العائلي", 1, "nom de famille", "surname", "النسب", "اللقب");
    private static final Column FIRST = Column.of("firstName", "Prénom", "First name", "الاسم الشخصي", 1, "prenom patient");
    private static final Column CODE = Column.of("patientCode", "N° de dossier", "File number", "رقم الملف", 1, "numero dossier", "num dossier", "=dossier", "code patient", "patient id",
            "numero patient", "=code");
    private static final Column PHONE = Column.of("phone", "Téléphone", "Phone", "الهاتف", 1, "tel", "telephone", "gsm", "portable", "mobile", "phone number", "هاتف");
    private static final Column DATE = Column.of("date", "Date", "Date", "التاريخ", 3, "date rdv", "date du rdv", "date rendez vous", "date du rendez vous", "date de rendez vous", "date de rdv",
            "date consultation", "date visite", "=jour", "start date", "appointment date", "date de debut", "date debut", "تاريخ الموعد");
    private static final Column DATE_TIME = Column.of("dateTime", "Date et heure", "Date and time", "التاريخ والساعة", 4, "date heure", "=debut", "=start", "date et heure du rdv", "datetime",
            "start time date", "horodatage");
    private static final Column TIME = Column.of("time", "Heure", "Time", "الساعة", 4, "heure rdv", "heure du rdv", "heure de rdv", "heure debut", "heure de debut", "=horaire", "=h", "start time",
            "=creneau", "الوقت", "ساعه الموعد");
    private static final Column END = Column.of("endTime", "Heure de fin", "End time", "ساعة النهاية", 2, "heure fin", "=fin", "=end", "=end date");
    private static final Column LENGTH = Column.of("duration", "Durée (minutes)", "Length (minutes)", "المدة (دقائق)", 2, "duree", "duration", "duree min", "المده");
    private static final Column WHO = Column.of("practitioner", "Praticien", "Practitioner", "الطبيب", 2, "medecin", "docteur", "dentiste", "=dr", "doctor", "dentist", "praticien traitant", "طبيب الاسنان");
    private static final Column TYPE = Column.of("type", "Motif", "Reason", "سبب الزيارة", 2, "type de rdv", "type rdv", "=type", "motif de consultation", "=acte", "=soin", "=soins", "nature", "reason",
            "type de rendez vous", "=traitement", "categorie");
    private static final Column STATUS = Column.of("status", "État", "Status", "الحالة", 1, "statut", "status", "=presence", "etat du rdv");
    private static final Column NOTES = Column.of("notes", "Remarques", "Notes", "ملاحظات", 1, "note", "remarque", "observation", "observations", "commentaire", "commentaires", "description");

    private static final DateTimeFormatter SHOWN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final int USUAL = 30;

    private final PatientService patients;
    private final AppointmentRepository appointments;
    private final CurrentUserProvider currentUser;
    private final JdbcTemplate jdbc;

    @Override
    public ImportKind kind() {
        return ImportKind.APPOINTMENTS;
    }

    @Override
    public List<Column> columns() {
        return List.of(PATIENT.needed(), DATE.needed(), TIME.needed(), LENGTH, WHO, TYPE, PHONE, STATUS, NOTES, CODE, DATE_TIME, END, LAST, FIRST);
    }

    @Override
    public List<String> example() {
        return List.of("ALAOUI Fatima", "15/01/2027", "14:30", "30", "", "Contrôle", "0612345678", "", "");
    }

    @Override
    public boolean allowed() {
        return currentUser.hasAuthority(Permission.AGENDA_MANAGE.name());
    }

    private record Kind(UUID id, String label, int minutes) {
    }

    private record Slot(Instant from, Instant to) {
    }

    /** What the clinic has, and what the lines before took. */
    private static final class Agenda {
        Persons persons;
        final Map<String, UUID> practitioners = new HashMap<>();
        final Map<UUID, String> practitionerNames = new HashMap<>();
        final Map<String, Kind> kinds = new HashMap<>();
        final Set<String> visits = new HashSet<>();
        final Map<UUID, NavigableMap<Instant, Slot>> taken = new HashMap<>();
        boolean mayCreate;
    }

    @Override
    public void prepare(List<Draft> drafts, Context x) {
        Agenda a = new Agenda();
        a.persons = Persons.of(jdbc, x.practiceId());
        a.mayCreate = x.options().createsPatients() && currentUser.hasAuthority(Permission.PATIENT_WRITE.name());
        jdbc.query("""
                SELECT p.id, p.display_name, u.first_name || ' ' || u.last_name AS person
                FROM practitioners p LEFT JOIN users u ON u.id = p.user_id WHERE p.practice_id = ? AND p.active""", rs -> {
            UUID id = rs.getObject(1, UUID.class);
            a.practitionerNames.put(id, rs.getString(2));
            for (int i = 2; i <= 3; i++) {
                if (rs.getString(i) != null) a.practitioners.putIfAbsent(Values.nameKey(Values.civility(rs.getString(i)).last()), id);
            }
        }, x.practiceId());
        jdbc.query("SELECT id, code, name_fr, name_en, name_ar, default_duration_minutes FROM appointment_types WHERE practice_id = ? ORDER BY active DESC", rs -> {
            Kind kind = new Kind(rs.getObject(1, UUID.class), rs.getString(3), rs.getInt(6));
            for (int i = 2; i <= 5; i++) a.kinds.putIfAbsent(Column.norm(rs.getString(i)), kind);
        }, x.practiceId());
        jdbc.query("SELECT patient_id, date_time, duration_minutes, practitioner_id, status FROM appointments WHERE practice_id = ?", rs -> {
            Instant from = rs.getObject(2, OffsetDateTime.class).toInstant();
            a.visits.add(rs.getObject(1, UUID.class) + "@" + from);
            UUID who = rs.getObject(4, UUID.class);
            if (who != null && !Set.of("CANCELLED", "NO_SHOW").contains(rs.getString(5))) take(a, who, new Slot(from, from.plusSeconds(rs.getInt(3) * 60L)));
        }, x.practiceId());
        for (Draft d : drafts) prepare(d, x, a);
    }

    private static void take(Agenda a, UUID who, Slot slot) {
        a.taken.computeIfAbsent(who, k -> new TreeMap<>()).put(slot.from(), slot);
    }

    /** No visit of one practitioner overlaps another, so only the nearest on each side can touch this one. */
    private static boolean free(Agenda a, UUID who, Slot slot) {
        NavigableMap<Instant, Slot> day = a.taken.getOrDefault(who, new TreeMap<>());
        Map.Entry<Instant, Slot> before = day.floorEntry(slot.from()), after = day.ceilingEntry(slot.from());
        return (before == null || !before.getValue().to().isAfter(slot.from())) && (after == null || !after.getValue().from().isBefore(slot.to()));
    }

    private void prepare(Draft d, Context x, Agenda a) {
        // ── When ──
        String dateKey = d.has("dateTime") ? "dateTime" : "date";
        LocalDate date = null;
        if (!d.has(dateKey)) d.problem("date", "missing", DATE);
        else {
            date = Values.date(d.get(dateKey), x.monthFirst().contains(dateKey), false);
            if (date == null) d.problem(dateKey, "dateUnreadable", d.get(dateKey));
        }
        String timeKey = d.has("time") ? "time" : dateKey;
        // "05/01/2026 14:30": the hour is what comes after the day.
        List<LocalTime> times = Values.times(timeKey.equals("time") ? d.get("time") : d.get(dateKey).replaceFirst("^\\S+", ""));
        if (date != null && times.isEmpty()) {
            if (d.has("time")) d.problem("time", "timeUnreadable", d.get("time"));
            else d.problem("time", "missing", TIME);
        }
        if (date != null) d.show("date", date);
        if (!times.isEmpty()) d.show("time", times.get(0));

        // ── Who ──
        Person person = who(d, x, a);
        if (d.status() == Draft.Status.PROBLEM || date == null || times.isEmpty() || person == null) return;

        OffsetDateTime at = date.atTime(times.get(0)).atZone(x.zone()).toOffsetDateTime();
        String visit = (person.id != null ? person.id : "line" + person.line) + "@" + at.toInstant();
        if (!a.visits.add(visit)) {
            d.exists("already");
            return;
        }

        // ── What ──
        String label = d.text("type", TYPE, 100);
        Kind kind = label == null ? null : a.kinds.get(Column.norm(label));
        int minutes = minutes(d, times, kind);
        if (kind != null) label = kind.label();
        if (label == null) label = "Consultation";
        d.show("type", label);
        d.show("duration", minutes);

        boolean past = at.toInstant().isBefore(Instant.now());
        AppointmentStatus status = status(d, past);
        d.show("status", status);

        UUID practitioner = null;
        if (d.has("practitioner")) {
            practitioner = practitioner(a, d.get("practitioner"));
            if (practitioner == null) d.warn("practitioner", "practitionerUnknown", d.get("practitioner"));
        } else if (a.practitionerNames.size() == 1) {
            practitioner = a.practitionerNames.keySet().iterator().next();
        }
        if (practitioner != null && status != AppointmentStatus.CANCELLED && status != AppointmentStatus.NO_SHOW) {
            Slot slot = new Slot(at.toInstant(), at.toInstant().plusSeconds(minutes * 60L));
            if (free(a, practitioner, slot)) take(a, practitioner, slot);
            else {
                d.warn("practitioner", "practitionerBusy");
                practitioner = null;
            }
        }
        d.show("practitioner", practitioner == null ? null : a.practitionerNames.get(practitioner));
        d.show("notes", d.get("notes"));

        final UUID with = practitioner;
        final UUID typeId = kind == null ? null : kind.id();
        final String type = label;
        d.action(() -> {
            List<Written> written = new ArrayList<>();
            if (person.id == null) {
                // The patient is created with the first of their visits.
                CreatePatientRequest r = new CreatePatientRequest();
                r.setLastName(Values.cut(person.last, 255));
                r.setFirstName(person.first.isBlank() ? "-" : Values.cut(person.first, 255));
                r.setPhone(d.has("phone") && !Values.phones(d.get("phone")).isEmpty() ? Values.phones(d.get("phone")).get(0) : null);
                r.setPatientCode(person.code);
                d.onFailure(() -> person.id = null);
                person.id = patients.createPatient(r).id();
                written.add(new Written(Record.PATIENT, person.id, true, null));
            }
            Appointment saved = appointments.save(Appointment.builder().practiceId(x.practiceId()).patientId(person.id).dateTime(at)
                    .durationMinutes(minutes).type(type).appointmentTypeId(typeId).practitionerId(with).status(status)
                    .notes(d.has("notes") ? d.get("notes") : null).build());
            written.add(new Written(Record.APPOINTMENT, saved.getId(), true, null));
            return written;
        });
    }

    private Person who(Draft d, Context x, Agenda a) {
        List<String> phones = Values.phones(d.get("phone"));
        if (d.has("patientCode")) {
            Person p = a.persons.byCode(d.get("patientCode"));
            if (p != null) return shown(d, p);
        }
        if (!d.has("patient") && !d.has("lastName") && !d.has("firstName")) {
            d.problem("patient", "missing", PATIENT);
            return null;
        }
        String whole = d.has("patient") ? d.get("patient") : (d.get("lastName") + " " + d.get("firstName")).strip();
        Person byCode = a.persons.byCode(whole);
        if (byCode != null) return shown(d, byCode);

        String bare = Values.civility(whole.replaceAll("(?i)^\\s*(rdv|rendez[- ]vous|consultation)\\b[\\s:.-]*", "")).last();
        if (phones.isEmpty()) phones = Values.phones(bare.replaceAll("^[^\\d+]+", ""));
        bare = bare.replaceAll("[+]?\\d[\\d\\s.-]{6,}\\d", " ").strip();
        List<Person> found = a.persons.byName(bare);
        if (found.isEmpty() && d.has("patient")) {
            // An agenda's entry says more than the name; the rest is the reason for the visit.
            found = a.persons.within(bare);
            if (found.size() == 1 && !d.has("type") && !d.has("notes")) {
                Set<String> name = new HashSet<>(Values.words(found.get(0).name()));
                String rest = List.of(bare.split("\\s+")).stream().filter(w -> !name.contains(Column.norm(w))).collect(Collectors.joining(" "));
                rest = rest.replaceAll("^[\\s:,;.()-]+|[\\s:,;.()-]+$", "");
                if (!rest.isBlank()) d.raw().put("type", rest);
            }
        }
        if (found.size() > 1 && !phones.isEmpty()) {
            List<String> numbers = phones;
            List<Person> same = found.stream().filter(p -> numbers.stream().anyMatch(n -> p.phones.contains(Values.phoneKey(n)))).toList();
            if (!same.isEmpty()) found = same;
        }
        if (found.size() > 1) {
            List<Person> kept = found.stream().filter(p -> !p.archived).toList();
            if (!kept.isEmpty()) found = kept;
        }
        if (found.size() == 1) return shown(d, found.get(0));
        if (found.size() > 1) {
            d.show("patient", bare);
            d.problem("patient", "patientAmbiguous", found.stream().map(p -> p.code == null ? p.name() : p.code).collect(Collectors.joining(", ")));
            return null;
        }
        d.show("patient", bare);
        if (bare.isBlank() || !bare.matches(".*\\p{L}.*")) {
            d.problem("patient", "missing", PATIENT);
            return null;
        }
        if (!a.mayCreate) {
            d.problem("patient", "patientNotFound");
            return null;
        }
        if (d.status() == Draft.Status.PROBLEM) return null;
        d.raw().put("patient", bare);
        Values.Name name = PatientImporter.name(d, "patient", x);
        Person p = new Person();
        p.line = d.number();
        p.last = name.last();
        p.first = name.first();
        String code = d.get("patientCode").replaceAll("\\s+", "");
        if (code.matches("[A-Za-z0-9._/-]{1,30}")) p.code = code;
        phones.forEach(n -> p.phones.add(Values.phoneKey(n)));
        if (!phones.isEmpty()) d.raw().put("phone", phones.get(0));
        a.persons.add(p, null, true);
        d.warn("patient", "newPatient");
        return shown(d, p);
    }

    private static Person shown(Draft d, Person p) {
        d.show("patient", p.name());
        return p;
    }

    private static UUID practitioner(Agenda a, String raw) {
        String name = Values.civility(raw).last();
        UUID exact = a.practitioners.get(Values.nameKey(name));
        if (exact != null) return exact;
        // "Dr Alaoui" for "Karim Alaoui", when only one of them is an Alaoui.
        List<String> words = Values.words(name);
        if (words.isEmpty()) return null;
        Set<UUID> found = a.practitioners.entrySet().stream().filter(e -> List.of(e.getKey().split(" ")).containsAll(words)).map(Map.Entry::getValue).collect(Collectors.toSet());
        return found.size() == 1 ? found.iterator().next() : null;
    }

    private static int minutes(Draft d, List<LocalTime> times, Kind kind) {
        int usual = kind != null && kind.minutes() > 0 ? kind.minutes() : USUAL;
        if (d.has("duration")) {
            Integer minutes = Values.minutes(d.get("duration"));
            if (minutes != null) return minutes;
            d.warn("duration", "durationDropped", d.get("duration"));
            return usual;
        }
        LocalTime end = times.size() > 1 ? times.get(1) : null;
        if (d.has("endTime")) {
            List<LocalTime> read = Values.times(d.get("endTime").replaceFirst("^\\d{4}-\\d{2}-\\d{2}\\s+|^\\d{1,2}/\\d{1,2}/\\d{2,4}\\s+", ""));
            if (!read.isEmpty()) end = read.get(0);
        }
        long minutes = end == null ? 0 : Duration.between(times.get(0), end).toMinutes();
        return minutes > 0 && minutes <= 720 ? (int) minutes : usual;
    }

    /** A visit past is done unless the file says otherwise; one to come is not done, whatever it says. */
    private static AppointmentStatus status(Draft d, boolean past) {
        AppointmentStatus usual = past ? AppointmentStatus.COMPLETED : AppointmentStatus.SCHEDULED;
        if (!d.has("status")) return usual;
        String n = Column.norm(d.get("status"));
        if (n.matches(".*(annul|cancel|report|decommand|ملغ).*")) return AppointmentStatus.CANCELLED;
        if (n.matches(".*(absent|absence|non venu|pas venu|no show|manque|غايب|غائب|غياب).*")) return AppointmentStatus.NO_SHOW;
        if (n.matches(".*(confirm|مؤكد|موكد).*")) return past ? AppointmentStatus.COMPLETED : AppointmentStatus.CONFIRMED;
        if (!n.matches(".*(honor|termin|fait|venu|present|vu|effectu|realis|clotur|complet|done|prevu|planifi|programm|attente|schedul|a venir|normal|ok|منجز|حضر|مبرمج).*")) {
            d.warn("status", "statusDropped", d.get("status"));
        }
        return usual;
    }
}
