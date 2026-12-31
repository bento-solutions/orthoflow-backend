package com.orthoflow.dataimport.application;

import com.orthoflow.auth.domain.model.Permission;
import com.orthoflow.clinical.application.dto.AddAllergyRequest;
import com.orthoflow.clinical.application.dto.AddMedicalHistoryRequest;
import com.orthoflow.clinical.application.dto.CreateClinicalNoteRequest;
import com.orthoflow.clinical.application.service.ClinicalRecordService;
import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.dataimport.application.Draft.Record;
import com.orthoflow.dataimport.application.Draft.Written;
import com.orthoflow.dataimport.application.Persons.Person;
import com.orthoflow.patient.application.dto.CreatePatientRequest;
import com.orthoflow.patient.application.dto.PatientExtras;
import com.orthoflow.patient.application.service.PatientService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** The patient list: the first thing a clinic brings, and the most untidy. */
@Component
@RequiredArgsConstructor
class PatientImporter implements KindImporter {

    /** Marks the rows of the medical file an import wrote. */
    static final String SOURCE = "import";
    private static final Set<String> CLINICAL = Set.of("allergies", "medicalHistory", "medications", "notes");

    static final Column LAST = Column.of("lastName", "Nom", "Last name", "الاسم العائلي", 1, "nom de famille", "nom patient", "nom du patient", "=noms",
            "surname", "family name", "nom usuel", "nom client", "اللقب", "النسب", "الاسم العايلي");
    static final Column FIRST = Column.of("firstName", "Prénom", "First name", "الاسم الشخصي", 2, "prenoms", "prenom patient", "given name", "forename", "الاسم الاول");
    static final Column FULL = Column.of("fullName", "Nom et prénom", "Full name", "الاسم الكامل", 2, "nom complet", "nom prenom", "nom prenoms", "nom et prenoms",
            "nom & prenom", "prenom nom", "prenom et nom", "nom complet du patient", "=patient", "=patients", "=name", "display name", "patient name", "=client", "=contact",
            "=malade", "الاسم والنسب", "=الاسم", "=المريض", "اسم المريض", "الاسم و النسب");
    static final Column BIRTH = Column.of("dateOfBirth", "Date de naissance", "Date of birth", "تاريخ الميلاد", 3, "=naissance", "date de naissance", "date of birth", "date naissance", "date naiss",
            "ne le", "nee le", "ne e le", "ddn", "=dn", "=d n", "dob", "birthday", "birth date", "birthdate", "تاريخ الازدياد", "الازدياد");
    static final Column SEX = Column.of("gender", "Sexe", "Sex", "الجنس", 2, "genre", "gender", "civilite", "=titre", "النوع");
    static final Column PHONE = Column.of("phone", "Téléphone", "Phone", "الهاتف", 1, "tel", "telephone", "telephone portable", "gsm", "portable", "mobile", "numero de telephone",
            "numero telephone", "num tel", "phone 1 value", "phone number", "mobile phone", "cell", "whatsapp", "contact telephonique", "رقم الهاتف", "هاتف", "المحمول");
    static final Column PHONE2 = Column.of("phone2", "Téléphone 2", "Phone 2", "الهاتف 2", 1, "tel 2", "tel2", "gsm 2", "autre telephone", "autre tel", "tel fixe", "telephone fixe", "fixe",
            "telephone domicile", "tel domicile", "phone 2 value", "home phone", "second telephone", "الهاتف الثاني", "الهاتف الثابت");
    static final Column EMAIL = Column.of("email", "E-mail", "Email", "البريد الإلكتروني", 1, "mail", "email", "e mail", "courriel", "adresse mail", "adresse email", "adresse e mail",
            "adresse electronique", "e mail 1 value", "e mail address", "البريد");
    private static final Column ADDRESS = Column.of("address", "Adresse", "Address", "العنوان", 1, "adresse", "address", "adresse postale", "adresse complete", "domicile", "address 1 formatted", "home street", "السكن");
    private static final Column CITY = Column.of("city", "Ville", "City", "المدينة", 1, "localite", "commune", "quartier", "home city");
    private static final Column CIN = Column.of("cin", "CIN", "ID card", "رقم البطاقة الوطنية", 3, "cin", "cni", "cnie", "carte nationale", "carte d identite", "numero cin", "num cin", "piece d identite",
            "id number", "national id", "البطاقة الوطنية", "رقم البطاقة", "ب ت و");
    static final Column CODE = Column.of("patientCode", "N° de dossier", "File number", "رقم الملف", 2, "numero dossier", "num dossier", "no dossier", "n dossier", "=dossier", "code patient",
            "numero patient", "num patient", "id patient", "=code", "=numero", "=id", "=reference", "=ref", "patient id", "patient code", "matricule", "numero fiche", "=fiche");
    private static final Column JOB = Column.of("occupation", "Profession", "Occupation", "المهنة", 2, "metier", "fonction", "job", "job title", "emploi");
    private static final Column INSURER = Column.of("insuranceProvider", "Mutuelle / assurance", "Insurer", "التأمين", 2, "mutuelle", "assurance", "organisme", "couverture", "amo", "cnss cnops",
            "insurance", "caisse", "assureur", "type de couverture", "التغطية الصحية", "التعاضدية");
    private static final Column INSURANCE_NO = Column.of("insuranceNumber", "N° d'immatriculation", "Insurance number", "رقم التأمين", 2, "numero affiliation", "numero d affiliation", "immatriculation",
            "numero immatriculation", "numero mutuelle", "numero cnss", "numero assure", "affiliation", "numero securite sociale", "policy number", "رقم الانخراط");
    private static final Column GUARDIAN = Column.of("guardianName", "Tuteur (parent)", "Guardian (parent)", "ولي الأمر", 2, "tuteur", "parent", "nom du parent", "responsable", "responsable legal",
            "nom du tuteur", "pere", "mere", "guardian", "parent name", "الاب", "الام", "الوصي");
    private static final Column GUARDIAN_PHONE = Column.of("guardianPhone", "Téléphone du tuteur", "Guardian phone", "هاتف ولي الأمر", 2, "tel parent", "tel tuteur", "telephone parent",
            "telephone du parent", "telephone du responsable", "tel pere", "tel mere", "parent phone");
    private static final Column REFERRAL = Column.of("referralSource", "Adressé par", "Referred by", "من طرف", 2, "adresse par", "envoye par", "recommande par", "origine", "source", "provenance",
            "comment nous avez vous connu", "medecin traitant", "correspondant", "referral");
    private static final Column ALLERGIES = Column.of("allergies", "Allergies", "Allergies", "الحساسية", 3, "allergie", "allergy", "حساسيه");
    private static final Column HISTORY = Column.of("medicalHistory", "Antécédents médicaux", "Medical history", "السوابق المرضية", 3, "antecedents", "antecedent", "atcd", "antecedents medicaux",
            "maladie", "maladies", "pathologie", "pathologies", "etat de sante", "conditions", "الامراض", "السوابق");
    private static final Column MEDICATION = Column.of("medications", "Médicaments pris", "Medication", "الأدوية", 3, "medicament", "medicaments", "traitement en cours", "traitements en cours", "medication",
            "ordonnance en cours");
    private static final Column NOTES = Column.of("notes", "Remarques", "Notes", "ملاحظات", 1, "note", "remarque", "observation", "observations", "commentaire", "commentaires", "comments", "ملاحظه");

    private final PatientService patients;
    private final ClinicalRecordService records;
    private final CurrentUserProvider currentUser;
    private final JdbcTemplate jdbc;

    @Override
    public ImportKind kind() {
        return ImportKind.PATIENTS;
    }

    @Override
    public List<Column> columns() {
        return List.of(LAST.needed(), FIRST.needed(), FULL, BIRTH, SEX, PHONE, PHONE2, EMAIL, CIN, ADDRESS, CITY, CODE, JOB, INSURER, INSURANCE_NO,
                GUARDIAN, GUARDIAN_PHONE, REFERRAL, ALLERGIES, HISTORY, MEDICATION, NOTES);
    }

    @Override
    public List<String> example() {
        return List.of("ALAOUI", "Fatima", "", "25/03/1985", "F", "0612345678", "", "fatima@exemple.ma", "AB123456", "12 rue Atlas", "Casablanca", "", "Enseignante",
                "CNOPS", "", "", "", "Bouche à oreille", "Pénicilline", "Diabète", "", "");
    }

    @Override
    public boolean allowed() {
        return currentUser.hasAuthority(Permission.PATIENT_WRITE.name());
    }

    @Override
    public Set<String> reserved() {
        return currentUser.hasAuthority(Permission.CLINICAL_WRITE.name()) ? Set.of() : CLINICAL;
    }

    /** The name in the cells: two columns, or one to cut. */
    static Values.Name name(Draft d, String wholeKey, KindImporter.Context x) {
        Values.Name name;
        if (d.has("lastName") && d.has("firstName")) {
            Values.Name last = Values.civility(d.get("lastName")), first = Values.civility(d.get("firstName"));
            name = new Values.Name(last.last(), first.last(), last.sex() != null ? last.sex() : first.sex());
        } else {
            String whole = d.has(wholeKey) ? d.get(wholeKey) : d.has("lastName") ? d.get("lastName") : d.get("firstName");
            name = Values.split(whole, d.has(wholeKey) && x.firstNameFirst());
        }
        if (x.options().swap() && !name.first().isBlank()) name = new Values.Name(name.first(), name.last(), name.sex());
        return name;
    }

    @Override
    public void prepare(List<Draft> drafts, Context x) {
        Persons persons = Persons.of(jdbc, x.practiceId());
        Map<String, UUID> insurers = insurers(x.practiceId());
        Map<UUID, String> insurerNames = new HashMap<>();
        jdbc.query("SELECT id, name FROM insurers WHERE practice_id = ?", rs -> {
            insurerNames.put(rs.getObject(1, UUID.class), rs.getString(2));
        }, x.practiceId());
        Set<String> reserved = reserved();
        for (Draft d : drafts) prepare(d, x, persons, insurers, insurerNames, reserved);
    }

    private void prepare(Draft d, Context x, Persons persons, Map<String, UUID> insurers, Map<UUID, String> insurerNames, Set<String> reserved) {
        Values.Name name = name(d, "fullName", x);
        if (name.last().isBlank() || !name.last().matches(".*\\p{L}.*")) {
            d.problem("lastName", "nameMissing");
            return;
        }
        CreatePatientRequest r = new CreatePatientRequest();
        r.setLastName(Values.cut(name.last(), 255));
        r.setFirstName(name.first().isBlank() ? "-" : Values.cut(name.first(), 255));
        if (name.first().isBlank()) d.warn("firstName", "oneName");
        d.show("lastName", r.getLastName());
        d.show("firstName", name.first());

        if (d.has("dateOfBirth")) {
            String written = d.get("dateOfBirth");
            LocalDate birth = Values.date(written, x.monthFirst().contains("dateOfBirth"), true);
            if (birth == null) d.warn("dateOfBirth", "birthDropped", written);
            else if (birth.isAfter(LocalDate.now())) d.warn("dateOfBirth", "birthFuture", written);
            // 01/01/1900 is what software writes for "not known".
            else if (birth.getYear() > 1900) r.setDateOfBirth(birth);
            d.show("dateOfBirth", r.getDateOfBirth());
        }

        String sex = d.has("gender") ? Values.sex(d.get("gender")) : null;
        if (d.has("gender") && sex == null) d.warn("gender", "sexDropped", d.get("gender"));
        r.setGender(sex != null ? sex : name.sex());
        d.show("gender", r.getGender());

        List<String> phones = new ArrayList<>();
        for (String key : List.of("phone", "phone2")) {
            if (!d.has(key)) continue;
            List<String> read = Values.phones(d.get(key));
            if (read.isEmpty()) d.warn(key, Values.roundedByExcel(d.get(key)) ? "phoneRounded" : "phoneDropped", d.get(key));
            read.stream().filter(p -> phones.stream().noneMatch(q -> Values.phoneKey(q).equals(Values.phoneKey(p)))).forEach(phones::add);
        }
        if (!phones.isEmpty()) {
            r.setPhone(phones.get(0));
            if (phones.size() > 1) r.setPhones(phones.stream().skip(1).limit(4).map(p -> new PatientExtras.PhoneEntry(p, null)).toList());
            d.show("phone", String.join(" / ", phones));
        }

        String cin = d.has("cin") ? Persons.cinKey(d.text("cin", CIN, 50)) : null;
        if (cin != null && cin.isBlank()) cin = null;
        String code = d.has("patientCode") ? d.get("patientCode").replaceAll("\\s+", "") : null;
        if (code != null && !code.matches("[A-Za-z0-9._/-]{1,30}")) code = null;

        Person same = known(persons, d, name, r.getDateOfBirth(), phones, cin, code);
        if (same != null) {
            if (same.line > 0) d.exists("sameLine", same.line);
            else d.exists(same.archived ? "alreadyArchived" : "already");
            return;
        }
        if (cin != null) {
            Person holder = persons.byCin(cin);
            if (holder != null) {
                d.warn("cin", "cinTaken", holder.name());
                cin = null;
            }
        }
        r.setCin(cin);
        d.show("cin", cin);
        if (code != null) {
            if (persons.byCode(code) != null) d.warn("patientCode", "codeTaken");
            else r.setPatientCode(code);
            d.show("patientCode", r.getPatientCode());
        }
        if (d.has("email")) {
            String email = Values.email(d.get("email"));
            Person holder = email == null ? null : persons.byEmail(email);
            if (email == null) d.warn("email", "emailDropped", d.get("email"));
            else if (holder != null) d.warn("email", "emailTaken", holder.name());
            else r.setEmail(email);
            d.show("email", r.getEmail());
        }

        String address = d.text("address", ADDRESS, 4000), city = d.text("city", CITY, 200);
        if (address != null && city != null && !Column.norm(address).contains(Column.norm(city))) address = address + ", " + city;
        r.setAddress(address != null ? address : city);
        d.show("address", r.getAddress());
        r.setOccupation(d.text("occupation", JOB, 150));
        d.show("occupation", r.getOccupation());
        r.setReferralSource(d.text("referralSource", REFERRAL, 120));
        d.show("referralSource", r.getReferralSource());

        if (d.has("insuranceProvider") && !Values.isNo(d.get("insuranceProvider"))) {
            UUID insurer = insurer(insurers, d.get("insuranceProvider"));
            r.setInsurerId(insurer);
            r.setInsuranceProvider(insurer != null ? Values.cut(insurerNames.get(insurer), 100) : d.text("insuranceProvider", INSURER, 100));
            d.show("insuranceProvider", r.getInsuranceProvider());
        }
        if (d.has("insuranceNumber")) {
            r.setInsuranceNumber(d.text("insuranceNumber", INSURANCE_NO, 100));
            r.setInsuranceAffiliationNumber(Values.cut(d.get("insuranceNumber"), 50));
            d.show("insuranceNumber", r.getInsuranceNumber());
        }
        r.setGuardianName(d.text("guardianName", GUARDIAN, 200));
        d.show("guardianName", r.getGuardianName());
        if (d.has("guardianPhone")) {
            List<String> read = Values.phones(d.get("guardianPhone"));
            if (read.isEmpty()) d.warn("guardianPhone", "phoneDropped", d.get("guardianPhone"));
            else r.setGuardianPhone(read.get(0));
            d.show("guardianPhone", r.getGuardianPhone());
        }
        CLINICAL.stream().filter(key -> !reserved.contains(key) && d.has(key) && !Values.isNo(d.get(key))).sorted().forEach(key -> d.show(key, d.get(key)));

        Person added = new Person();
        added.line = d.number();
        added.last = r.getLastName();
        added.first = name.first();
        added.birth = r.getDateOfBirth();
        added.cin = r.getCin();
        added.code = r.getPatientCode();
        phones.forEach(p -> added.phones.add(Values.phoneKey(p)));
        persons.add(added, r.getEmail(), true);

        d.action(() -> {
            UUID id = patients.createPatient(r).id();
            added.id = id;
            medicalFile(d, id, x.userId(), reserved);
            return List.of(new Written(Record.PATIENT, id, true, null));
        });
    }

    /**
     * The person this line is about, when they are already known: same ID card or number under a related name,
     * or the same name with the same birthday or telephone, or with nothing on either side to tell them apart.
     */
    private Person known(Persons persons, Draft d, Values.Name name, LocalDate birth, List<String> phones, String cin, String code) {
        for (Person p : new Person[] {cin == null ? null : persons.byCin(cin), code == null ? null : persons.byCode(code)}) {
            if (p != null && Persons.related(p, name.last(), name.first()) && (birth == null || p.birth == null || birth.equals(p.birth))) return p;
        }
        boolean namesake = false;
        for (Person p : persons.byName(name.last(), name.first())) {
            boolean otherCard = cin != null && p.cin != null && !Persons.cinKey(p.cin).equals(cin);
            if (otherCard || (birth != null && p.birth != null && !birth.equals(p.birth))) continue;
            boolean samePhone = phones.stream().anyMatch(q -> p.phones.contains(Values.phoneKey(q)));
            boolean nothingToCompare = birth == null && phones.isEmpty() || p.birth == null && p.phones.isEmpty();
            if ((birth != null && birth.equals(p.birth)) || samePhone || nothingToCompare) return p;
            namesake = true;
        }
        if (namesake) d.warn("lastName", "namesake");
        return null;
    }

    private void medicalFile(Draft d, UUID patientId, UUID author, Set<String> reserved) {
        if (reserved.isEmpty()) {
            List<String> notes = new ArrayList<>();
            if (d.has("allergies") && !Values.isNo(d.get("allergies"))) {
                if (Values.isYes(d.get("allergies"))) notes.add("Allergies : " + d.get("allergies"));
                else for (String substance : Values.several(d.get("allergies"))) {
                    AddAllergyRequest a = new AddAllergyRequest();
                    a.setSubstance(Values.cut(substance, 160));
                    if (substance.length() > 160) a.setReaction(substance);
                    a.setSource(SOURCE);
                    records.addAllergy(patientId, a, author);
                }
            }
            history(d, "medicalHistory", "CONDITION", "Antécédents", patientId, author, notes);
            history(d, "medications", "MEDICATION", "Médicaments", patientId, author, notes);
            if (d.has("notes") && !Values.isNo(d.get("notes"))) notes.add(d.get("notes"));
            if (!notes.isEmpty()) {
                CreateClinicalNoteRequest n = new CreateClinicalNoteRequest();
                n.setCategory("GENERAL");
                n.setContent(String.join("\n", notes));
                n.setSource(SOURCE);
                records.addNote(patientId, n, author);
            }
        }
    }

    private void history(Draft d, String key, String category, String title, UUID patientId, UUID author, List<String> notes) {
        if (!d.has(key) || Values.isNo(d.get(key))) return;
        if (Values.isYes(d.get(key))) {
            notes.add(title + " : " + d.get(key));
            return;
        }
        for (String entry : Values.several(d.get(key))) {
            AddMedicalHistoryRequest h = new AddMedicalHistoryRequest();
            h.setCategory(category);
            h.setLabel(Values.cut(entry, 240));
            if (entry.length() > 240) h.setDetail(entry);
            h.setSource(SOURCE);
            records.addMedicalHistory(patientId, h, author);
        }
    }

    /** The clinic's insurers under their code, their name and what people call them. */
    private Map<String, UUID> insurers(UUID practiceId) {
        Map<String, UUID> found = new HashMap<>();
        jdbc.query("SELECT id, code, name FROM insurers WHERE practice_id = ? ORDER BY active DESC, created_at", rs -> {
            UUID id = rs.getObject(1, UUID.class);
            found.putIfAbsent(Column.norm(rs.getString(2)), id);
            found.putIfAbsent(Column.norm(rs.getString(3)), id);
        }, practiceId);
        if (found.containsKey("cnss")) {
            found.putIfAbsent("amo", found.get("cnss"));
            found.putIfAbsent("amo cnss", found.get("cnss"));
        }
        return found;
    }

    private static UUID insurer(Map<String, UUID> insurers, String raw) {
        String n = Column.norm(raw);
        if (insurers.containsKey(n)) return insurers.get(n);
        // "CNOPS (secteur public)", "Assurance AXA": one known name in it, and only one.
        List<UUID> within = insurers.entrySet().stream().filter(e -> e.getKey().length() >= 3 && (" " + n + " ").contains(" " + e.getKey() + " "))
                .map(Map.Entry::getValue).distinct().toList();
        return within.size() == 1 ? within.get(0) : null;
    }
}
