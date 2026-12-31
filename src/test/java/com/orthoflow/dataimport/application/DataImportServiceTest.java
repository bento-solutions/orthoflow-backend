package com.orthoflow.dataimport.application;

import com.orthoflow.auth.domain.model.Permission;
import com.orthoflow.common.security.AuthenticatedUser;
import com.orthoflow.dataimport.application.ImportViews.Check;
import com.orthoflow.dataimport.application.ImportViews.CheckedLine;
import com.orthoflow.dataimport.application.ImportViews.Job;
import com.orthoflow.dataimport.application.ImportViews.JobStatus;
import com.orthoflow.testsupport.PostgresTestSupport;
import com.orthoflow.testsupport.SpringDbTest;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The files clinics have, as untidy as they are, from the reading to the records and back. */
class DataImportServiceTest extends SpringDbTest {

    private static final ImportOptions NONE = options(null, null, null);

    @Autowired
    private DataImportService imports;
    @Autowired
    private ImportWorkbooks workbooks;
    @Autowired
    private JdbcTemplate jdbc;

    private UUID practice;
    private UUID user;

    @BeforeEach
    void clinic() {
        practice = PostgresTestSupport.newPractice(jdbc);
        user = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, first_name, last_name, role, practice_id) VALUES (?, ?, 'x', 'Sara', 'Bennani', 'ADMIN', ?)",
                user, user + "@example.com", practice);
        as("ADMIN", Permission.values());
    }

    private void as(String role, Permission... permissions) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new AuthenticatedUser(user, "test@example.com", role, practice), null,
                Arrays.stream(permissions).map(p -> new SimpleGrantedAuthority(p.name())).toList()));
    }

    private static ImportOptions options(ImportKind kind, Map<Integer, String> mapping, Map<Integer, Map<String, String>> corrections) {
        return new ImportOptions(kind, null, mapping, corrections, null, null, null, null);
    }

    private Check check(String name, String content) {
        return imports.check(name, content.getBytes(StandardCharsets.UTF_8), NONE, "fr");
    }

    private Job run(String name, byte[] file, ImportOptions options) {
        Job job = imports.start(name, file, options);
        long until = System.currentTimeMillis() + 60_000;
        while (job.status() == JobStatus.RUNNING && System.currentTimeMillis() < until) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            job = imports.job(job.id());
        }
        return job;
    }

    private Job run(String name, String content) {
        return run(name, content.getBytes(StandardCharsets.UTF_8), NONE);
    }

    private static CheckedLine line(Check check, int number) {
        return check.lines().stream().filter(l -> l.number() == number).findFirst().orElseThrow();
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE practice_id = ?", Integer.class, practice);
    }

    private Map<String, Object> patient(String last) {
        return jdbc.queryForMap("SELECT * FROM patients WHERE practice_id = ? AND last_name = ?", practice, last);
    }

    // ── Patients ──

    private static final String PATIENTS = """
            Cabinet dentaire Dr Bennani;;;;;;;;;
            Liste des patients au 30/12/2026;;;;;;;;;
            ;;;;;;;;;
            N° dossier;Nom;Prénom;Date de naissance;Sexe;Tél;N° CIN;Mutuelle;Antécédents;Solde
            101;ALAOUI;Fatima;25/03/1985;F;612345678;ab123456;CNOPS;Diabète, HTA;200
            102;BENALI;Karim;12-07-79;Homme;06 61 00 00 01 / 0522 33 44 55;;Aucune;néant;0
            103;TAZI;;45/45/2000;;123;;AXA;;0
            104;;;01/01/1990;F;0600000000;;;;0
            101;ALAOUI;Fatima;25/03/1985;F;0612345678;AB123456;CNOPS;;0
            Total : 5 patients;;;;;;;;;
            """;

    @Test
    void readsAnUntidyPatientList() {
        Check c = check("export.csv", PATIENTS);

        assertThat(c.kind()).isEqualTo(ImportKind.PATIENTS);
        assertThat(c.sure()).isTrue();
        assertThat(c.counts()).isEqualTo(new ImportViews.Counts(5, 3, 0, 1, 1, 0, 1));
        assertThat(line(c, 5).values()).containsEntry("phone", "0612345678").containsEntry("cin", "AB123456").containsEntry("dateOfBirth", "1985-03-25")
                .containsEntry("patientCode", "101");
        assertThat(line(c, 6).values()).containsEntry("phone", "0661000001 / 0522334455").containsEntry("dateOfBirth", "1979-07-12").containsEntry("gender", "M")
                .doesNotContainKey("insuranceProvider");
        assertThat(line(c, 7).messages()).extracting(ImportViews.Message::field).containsExactlyInAnyOrder("firstName", "dateOfBirth", "phone");
        assertThat(line(c, 8).status()).isEqualTo(Draft.Status.PROBLEM);
        assertThat(line(c, 9).messages().get(0).text()).isEqualTo("En double : identique à la ligne 5");
        assertThat(c.columns()).filteredOn(x -> x.field() == null).extracting(ImportViews.FileColumn::title).containsExactly("Solde");
    }

    @Test
    void recordsPatientsWithTheirMedicalFileAndTakesThemBack() {
        Job job = run("export.csv", PATIENTS);

        assertThat(job.status()).isEqualTo(JobStatus.DONE);
        assertThat(job.created()).isEqualTo(3);
        assertThat(job.failed()).isZero();
        assertThat(job.startedBy()).isEqualTo("Sara Bennani");
        Map<String, Object> fatima = patient("ALAOUI");
        assertThat(fatima).containsEntry("patient_code", "101").containsEntry("cin", "AB123456").containsEntry("phone", "0612345678");
        assertThat(patient("TAZI")).containsEntry("first_name", "-");
        assertThat(jdbc.queryForList("SELECT label FROM patient_medical_history WHERE patient_id = ? ORDER BY label", String.class, fatima.get("id")))
                .containsExactly("Diabète", "HTA");
        assertThat(count("patient_phones")).isEqualTo(1);

        assertThat(check("export.csv", PATIENTS).counts().ready()).as("importing the same file again adds nobody").isZero();

        // Someone books a visit for one of them, and corrects another: both have become the clinic's own.
        jdbc.update("INSERT INTO appointments (id, practice_id, patient_id, date_time, type, status) VALUES (gen_random_uuid(), ?, ?, now(), 'Contrôle', 'SCHEDULED')",
                practice, fatima.get("id"));
        jdbc.update("UPDATE patients SET first_name = 'Omar', updated_at = now() WHERE practice_id = ? AND last_name = 'TAZI'", practice);
        Job undone = imports.undo(job.id());

        assertThat(undone.status()).isEqualTo(JobStatus.UNDONE);
        assertThat(undone.undoneRemoved()).isEqualTo(1);
        assertThat(undone.undoneKept()).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT last_name FROM patients WHERE practice_id = ? ORDER BY 1", String.class, practice)).containsExactly("ALAOUI", "TAZI");
        assertThatThrownBy(() -> imports.undo(job.id())).isInstanceOf(ImportException.class);
    }

    @Test
    void anUndoneListLeavesNothing() {
        Job job = run("export.csv", PATIENTS);
        assertThat(imports.undo(job.id()).undoneRemoved()).isEqualTo(3);
        assertThat(count("patients")).isZero();
        assertThat(count("patient_medical_history")).isZero();
    }

    @Test
    void aLineIsFixedOnScreen() {
        ImportOptions fixed = options(null, null, Map.of(8, Map.of("lastName", "Idrissi", "firstName", "Nadia")));
        Check c = imports.check("export.csv", PATIENTS.getBytes(StandardCharsets.UTF_8), fixed, "fr");
        assertThat(c.counts().problem()).isZero();
        assertThat(line(c, 8).values()).containsEntry("lastName", "Idrissi");
    }

    @Test
    void knowsTheSamePersonFromANamesake() {
        PostgresTestSupport.patient(jdbc, practice, "Fatima", "Alaoui", "1985-03-25", "0612345678", "AB1");
        Check c = check("p.csv", """
                Nom et prénom;Date de naissance;Tél;CIN
                ALAOUI Fatima;25/03/1985;;
                Fatima ALAOUI;;+212612345678;
                ALAOUI Fatima;02/02/2002;0699999999;
                TAZI Omar;01/01/1980;0600000001;AB1
                """);
        assertThat(line(c, 2).status()).isEqualTo(Draft.Status.EXISTS);
        assertThat(line(c, 3).status()).isEqualTo(Draft.Status.EXISTS);
        assertThat(line(c, 4).status()).isEqualTo(Draft.Status.READY);
        assertThat(line(c, 5).status()).isEqualTo(Draft.Status.READY);
        assertThat(line(c, 5).messages().get(0).text()).contains("Alaoui Fatima");
    }

    @Test
    void anAssistantSeesTheMedicalColumnsSetAside() {
        as("ASSISTANT", Permission.defaultsFor(com.orthoflow.auth.domain.model.UserRole.ASSISTANT).toArray(Permission[]::new));
        Check c = check("export.csv", PATIENTS);
        assertThat(c.columns()).filteredOn(ImportViews.FileColumn::reserved).extracting(ImportViews.FileColumn::title).containsExactly("Antécédents");
        run("export.csv", PATIENTS);
        assertThat(count("patients")).isEqualTo(3);
        assertThat(count("patient_medical_history")).isZero();
        assertThatThrownBy(() -> check("tarifs.csv", "Acte;Tarif\nDétartrage;300\n")).isInstanceOf(ImportException.class).hasMessageContaining("notAllowed");
    }

    @Test
    void readsAFileWithoutTitles() {
        Check c = check("liste.csv", "ALAOUI,Fatima,0612345678,25/03/1985\nBENALI,Karim,0661000001,12/07/1979\n");
        assertThat(c.titled()).isFalse();
        assertThat(c.sure()).isFalse();
        assertThat(c.counts().ready()).isEqualTo(2);
        assertThat(line(c, 1).values()).containsEntry("lastName", "ALAOUI").containsEntry("firstName", "Fatima").containsEntry("dateOfBirth", "1985-03-25");
    }

    @Test
    void readsArabic() {
        Check c = check("المرضى.csv", "الاسم العائلي,الاسم الشخصي,الهاتف,تاريخ الازدياد,الجنس\nالعلوي,فاطمة,٠٦١٢٣٤٥٦٧٨,٢٥/٠٣/١٩٨٥,أنثى\n");
        assertThat(line(c, 2).values()).containsEntry("lastName", "العلوي").containsEntry("phone", "0612345678").containsEntry("dateOfBirth", "1985-03-25").containsEntry("gender", "F");
    }

    // ── Every format ──

    private static final String[][] TABLE = {
            {"Nom", "Prénom", "Téléphone", "Date de naissance", "E-mail"},
            {"ALAOUI", "Fatima", "0612345678", "25/03/1985", "fatima@exemple.ma"},
            {"EL IDRISSI", "Élodie", "0661000001", "12/07/1979", ""}};

    private void readsTheTable(String name, byte[] file) {
        Check c = imports.check(name, file, NONE, "fr");
        assertThat(c.counts().ready()).as(name).isEqualTo(2);
        assertThat(c.lines()).as(name).anySatisfy(l -> assertThat(l.values()).containsEntry("lastName", "ALAOUI").containsEntry("firstName", "Fatima")
                .containsEntry("phone", "0612345678").containsEntry("dateOfBirth", "1985-03-25").containsEntry("email", "fatima@exemple.ma"));
        assertThat(c.lines()).as(name).anySatisfy(l -> assertThat(l.values()).containsEntry("lastName", "EL IDRISSI").containsEntry("firstName", "Élodie")
                .containsEntry("dateOfBirth", "1979-07-12"));
    }

    private static String joined(String separator) {
        return String.join("\r\n", Arrays.stream(TABLE).map(r -> String.join(separator, r)).toList());
    }

    private static byte[] workbook(Workbook book) throws Exception {
        Sheet cover = book.createSheet("Couverture");
        cover.createRow(0).createCell(0).setCellValue("Mon cabinet");
        Sheet sheet = book.createSheet("Feuil2");
        CellStyle date = book.createCellStyle();
        date.setDataFormat(book.createDataFormat().getFormat("dd/mm/yyyy"));
        for (int r = 0; r < TABLE.length; r++) {
            Row row = sheet.createRow(r + 2);
            for (int c = 0; c < TABLE[r].length; c++) {
                if (r > 0 && c == 2) row.createCell(c).setCellValue(Long.parseLong(TABLE[r][c]));
                else if (r > 0 && c == 3) {
                    row.createCell(c).setCellValue(LocalDate.parse(TABLE[r][c], java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")));
                    row.getCell(c).setCellStyle(date);
                } else row.createCell(c).setCellValue(TABLE[r][c]);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        book.write(out);
        book.close();
        return out.toByteArray();
    }

    @Test
    void readsTextInEveryEncodingAndSeparator() {
        readsTheTable("a.csv", joined(";").getBytes(StandardCharsets.UTF_8));
        readsTheTable("b.csv", ("\uFEFF" + joined(",")).getBytes(StandardCharsets.UTF_8));
        readsTheTable("c.csv", joined(";").getBytes(Charset.forName("windows-1252")));
        readsTheTable("d.txt", ("\uFEFF" + joined("\t")).getBytes(StandardCharsets.UTF_16LE));
        readsTheTable("e.csv", joined(";").getBytes(Charset.forName("x-MacRoman")));
        readsTheTable("f.csv", ("sep=|\r\n" + joined("|")).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void readsExcelNewAndOld() throws Exception {
        readsTheTable("liste.xlsx", workbook(new XSSFWorkbook()));
        readsTheTable("liste.xls", workbook(new HSSFWorkbook()));
    }

    @Test
    void readsAWebPageCalledXls() {
        String rows = String.join("", Arrays.stream(TABLE).map(r -> "<tr>" + String.join("", Arrays.stream(r).map(c -> "<td class=x>" + c.replace("É", "&Eacute;") + "</td>").toList()) + "</tr>").toList());
        readsTheTable("export.xls", ("<html><body><h1>Patients</h1><table border=1>" + rows + "</table></body></html>").getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void readsExcel2003Xml() {
        String rows = String.join("", Arrays.stream(TABLE).map(r -> "<Row>" + String.join("", Arrays.stream(r).map(c -> "<Cell><Data ss:Type=\"String\">" + c + "</Data></Cell>").toList()) + "</Row>").toList());
        readsTheTable("export.xls", ("<?xml version=\"1.0\"?><Workbook xmlns=\"urn:schemas-microsoft-com:office:spreadsheet\" xmlns:ss=\"urn:schemas-microsoft-com:office:spreadsheet\"><Worksheet ss:Name=\"P\"><Table>"
                + rows + "</Table></Worksheet></Workbook>").getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void readsOpenDocument() throws Exception {
        String rows = String.join("", Arrays.stream(TABLE).map(r -> "<table:table-row>" + String.join("", Arrays.stream(r).map(c -> c.matches("\\d\\d/.*")
                ? "<table:table-cell office:value-type=\"date\" office:date-value=\"" + c.substring(6) + "-" + c.substring(3, 5) + "-" + c.substring(0, 2) + "\"><text:p>" + c + "</text:p></table:table-cell>"
                : c.isEmpty() ? "<table:table-cell table:number-columns-repeated=\"1000\"/>" : "<table:table-cell office:value-type=\"string\"><text:p>" + c + "</text:p></table:table-cell>").toList())
                + "</table:table-row>").toList());
        String content = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><office:document-content xmlns:office=\"o\" xmlns:table=\"t\" xmlns:text=\"x\"><office:body><office:spreadsheet><table:table table:name=\"Patients\">"
                + rows + "<table:table-row table:number-rows-repeated=\"1048000\"><table:table-cell table:number-columns-repeated=\"1024\"/></table:table-row></table:table></office:spreadsheet></office:body></office:document-content>";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("mimetype"));
            zip.write("application/vnd.oasis.opendocument.spreadsheet".getBytes());
            zip.putNextEntry(new ZipEntry("content.xml"));
            zip.write(content.getBytes(StandardCharsets.UTF_8));
        }
        readsTheTable("liste.ods", out.toByteArray());
    }

    @Test
    void readsAWordTable() throws Exception {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.createParagraph().createRun().setText("Mes patients");
            XWPFTable table = doc.createTable(TABLE.length, TABLE[0].length);
            for (int r = 0; r < TABLE.length; r++) for (int c = 0; c < TABLE[r].length; c++) table.getRow(r).getCell(c).setText(TABLE[r][c]);
            doc.write(out);
            readsTheTable("liste.docx", out.toByteArray());
        }
    }

    @Test
    void readsAPrintedPdf() throws Exception {
        float[] at = {50, 150, 240, 340, 430};
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int page = 0; page < 2; page++) {
                PDPage p = new PDPage();
                doc.addPage(p);
                try (PDPageContentStream s = new PDPageContentStream(doc, p)) {
                    write(s, 50, 750, "Cabinet dentaire du centre, liste des patients");
                    for (int c = 0; c < at.length; c++) write(s, at[c], 720, TABLE[0][c]);
                    for (int c = 0; c < at.length; c++) write(s, at[c], 700, TABLE[page + 1][c]);
                    write(s, 300, 40, "Page " + (page + 1) + "/2");
                }
            }
            doc.save(out);
            readsTheTable("liste.pdf", out.toByteArray());
        }
    }

    private static void write(PDPageContentStream s, float x, float y, String text) throws Exception {
        if (text.isEmpty()) return;
        s.beginText();
        s.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 9);
        s.newLineAtOffset(x, y);
        s.showText(text);
        s.endText();
    }

    @Test
    void readsAPhonesContacts() {
        Check c = check("contacts.vcf", """
                BEGIN:VCARD
                VERSION:3.0
                N:Alaoui;Fatima;;;
                FN:Fatima Alaoui
                item1.TEL;type=CELL:+212 612-345678
                BDAY:1985-03-25
                END:VCARD
                BEGIN:VCARD
                VERSION:2.1
                FN;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:=C3=89lodie El Idrissi
                TEL;CELL:0661000001
                END:VCARD
                """);
        assertThat(c.kind()).isEqualTo(ImportKind.PATIENTS);
        assertThat(line(c, 1).values()).containsEntry("lastName", "Alaoui").containsEntry("phone", "+212612345678").containsEntry("dateOfBirth", "1985-03-25");
        assertThat(line(c, 2).values()).containsEntry("lastName", "El Idrissi").containsEntry("firstName", "Élodie");
    }

    @Test
    void saysWhatToDoWithAFileItCannotRead() {
        for (var e : Map.of("photo.jpg", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0, 1, 2}, "base.sql", "CREATE TABLE x (id int);".getBytes(), "vide.csv", new byte[0]).entrySet()) {
            assertThatThrownBy(() -> imports.check(e.getKey(), e.getValue(), NONE, "fr")).isInstanceOf(ImportException.class).satisfies(x -> {
                String code = ((ImportException) x).code();
                assertThat(code).isEqualTo(Map.of("photo.jpg", "picture", "base.sql", "database", "vide.csv", "emptyFile").get(e.getKey()));
                for (String lang : List.of("fr", "en", "ar")) assertThat(ImportText.of(lang, code)).isNotBlank();
            });
        }
        assertThatThrownBy(() -> imports.check("x.csv", "Nom;Prénom\n".getBytes(StandardCharsets.UTF_8), NONE, "fr")).hasMessageContaining("noLines");
    }

    // ── The other lists ──

    @Test
    void importsAnAgendaWithTheVisitsOfTheCalendar() {
        PostgresTestSupport.patient(jdbc, practice, "Fatima", "Alaoui", "1985-03-25", "0612345678", null);
        String ics = """
                BEGIN:VCALENDAR
                BEGIN:VEVENT
                SUMMARY:RDV Fatima Alaoui détartrage
                DTSTART:20270115T143000
                DTEND:20270115T151500
                END:VEVENT
                BEGIN:VEVENT
                SUMMARY:Omar Tazi 0661000009
                DTSTART:20200115T090000
                DTEND:20200115T093000
                END:VEVENT
                BEGIN:VEVENT
                SUMMARY:Fête
                DTSTART;VALUE=DATE:20270111
                END:VEVENT
                END:VCALENDAR
                """;
        Check c = check("agenda.ics", ics);
        assertThat(c.kind()).isEqualTo(ImportKind.APPOINTMENTS);
        assertThat(c.missingPatients()).isEqualTo(1);
        assertThat(line(c, 1).values()).containsEntry("patient", "Alaoui Fatima").containsEntry("time", "14:30").containsEntry("duration", "45").containsEntry("type", "détartrage");

        Job job = run("agenda.ics", ics.getBytes(StandardCharsets.UTF_8), new ImportOptions(null, null, null, null, null, null, true, null));
        assertThat(job.created()).isEqualTo(2);
        assertThat(patient("Tazi")).containsEntry("first_name", "Omar").containsEntry("phone", "0661000009");
        assertThat(jdbc.queryForList("SELECT status FROM appointments WHERE practice_id = ? ORDER BY date_time", String.class, practice)).containsExactly("COMPLETED", "SCHEDULED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM appointments WHERE practice_id = ? AND finished_at IS NOT NULL", Integer.class, practice)).isZero();
        assertThat(check("agenda.ics", ics).counts().exists()).isEqualTo(2);

        assertThat(imports.undo(job.id()).undoneRemoved()).isEqualTo(3);
        assertThat(count("appointments")).isZero();
        assertThat(count("patients")).isEqualTo(1);
    }

    @Test
    void anAgendaKeepsAPractitionerFromTwoPlacesAtOnce() {
        UUID who = UUID.randomUUID();
        jdbc.update("INSERT INTO practitioners (id, practice_id, display_name) VALUES (?, ?, 'Dr Karim Bennani')", who, practice);
        String file = """
                Date;Heure;Patient;Praticien;Statut
                05/01/2027;9h00;Alaoui Fatima;Dr Bennani;confirmé
                05/01/2027;9h15;Tazi Omar;Bennani;
                05/01/2027;9h30;Idrissi Nadia;Dr Inconnu;
                05/01/2027;;Idrissi Nadia;;
                """;
        ImportOptions create = new ImportOptions(null, null, null, null, null, null, true, null);
        Check c = imports.check("rdv.csv", file.getBytes(StandardCharsets.UTF_8), create, "fr");
        assertThat(line(c, 2).values()).containsEntry("practitioner", "Dr Karim Bennani").containsEntry("status", "CONFIRMED");
        assertThat(line(c, 3).values()).doesNotContainKey("practitioner");
        assertThat(line(c, 5).status()).isEqualTo(Draft.Status.PROBLEM);
        Job job = run("rdv.csv", file.getBytes(StandardCharsets.UTF_8), create);
        assertThat(job.created()).isEqualTo(3);
        assertThat(job.failed()).isZero();
        assertThat(job.leftOut()).isEqualTo(1);
    }

    @Test
    void importsAPriceListWithItsHeadingsAndPutsAPriceBack() {
        String file = """
                TARIFS 2026;
                Acte;Prix
                SOINS CONSERVATEURS;
                Composite une face;400 DH
                Détartrage;1.250 DH
                Couronne;sur devis
                """;
        Check c = check("tarifs.csv", file);
        assertThat(c.kind()).isEqualTo(ImportKind.TREATMENTS);
        assertThat(c.counts().ready()).isEqualTo(2);
        assertThat(c.counts().problem()).isEqualTo(1);
        run("tarifs.csv", file);
        assertThat(jdbc.queryForMap("SELECT base_price, category FROM treatments WHERE practice_id = ? AND name = 'Détartrage'", practice))
                .containsEntry("category", "Soins conservateurs").satisfies(m -> assertThat(m.get("base_price").toString()).startsWith("1250"));

        byte[] dearer = "Acte;Prix\nDétartrage;1300\n".getBytes(StandardCharsets.UTF_8);
        assertThat(imports.check("t.csv", dearer, NONE, "fr").priceChanges()).isEqualTo(1);
        Job update = run("t.csv", dearer, new ImportOptions(null, null, null, null, null, null, null, true));
        assertThat(update.updated()).isEqualTo(1);
        imports.undo(update.id());
        assertThat(jdbc.queryForObject("SELECT base_price FROM treatments WHERE practice_id = ? AND name = 'Détartrage'", java.math.BigDecimal.class, practice))
                .isEqualByComparingTo("1250");
    }

    @Test
    void importsAStockWithItsSuppliersAndTakesItBack() {
        String file = """
                Désignation,Quantité,Unité,Prix d'achat,Seuil,Fournisseur
                Gants nitrile M,12,Boîte,65,3,Dentaire Plus
                "Composite A2, seringue",4,,250,,Dentaire Plus
                """;
        Check c = check("inventaire.csv", file);
        assertThat(c.kind()).isEqualTo(ImportKind.STOCK);
        Job job = run("inventaire.csv", file);
        assertThat(job.created()).isEqualTo(2);
        assertThat(jdbc.queryForMap("SELECT category, unit_of_measure, current_stock FROM stock_items WHERE practice_id = ? AND name LIKE 'Gants%'", practice))
                .containsEntry("category", "HYGIENE").containsEntry("unit_of_measure", "BOX");
        assertThat(count("suppliers")).isEqualTo(1);
        assertThat(imports.undo(job.id()).undoneKept()).isZero();
        assertThat(count("stock_items") + count("suppliers") + count("stock_movements")).isZero();
    }

    @Test
    void importsSuppliers() {
        run("fournisseurs.csv", "Nom,Téléphone,Email\nDentaire Plus,0522334455,contact@exemple.ma\nLabo Prothèse Atlas,0522000000,\n");
        assertThat(jdbc.queryForList("SELECT kind FROM suppliers WHERE practice_id = ? ORDER BY name", String.class, practice)).containsExactly("SUPPLIER", "LAB");
    }

    // ── What is handed out ──

    @Test
    void everyTemplateComesBackAsWhatItIs() throws Exception {
        for (ImportKind kind : ImportKind.values()) {
            for (String lang : List.of("fr", "en", "ar")) {
                byte[] template = workbooks.template(kind, lang);
                assertThatThrownBy(() -> imports.check("m.xlsx", template, NONE, lang)).as(kind + " " + lang).hasMessageContaining("noLines");
                // Filled in with its own examples.
                try (XSSFWorkbook book = new XSSFWorkbook(new java.io.ByteArrayInputStream(template)); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    Sheet help = book.getSheetAt(1);
                    Row row = book.getSheetAt(0).createRow(1);
                    for (int i = 0; i < book.getSheetAt(0).getRow(0).getLastCellNum(); i++) row.createCell(i).setCellValue(help.getRow(5 + i).getCell(1).getStringCellValue());
                    book.write(out);
                    Check c = imports.check("m.xlsx", out.toByteArray(), new ImportOptions(null, null, null, null, null, null, true, null), lang);
                    assertThat(c.kind()).as(lang).isEqualTo(kind);
                    assertThat(c.sure()).as(kind + " " + lang).isTrue();
                    assertThat(c.columns()).as(kind + " " + lang).allSatisfy(x -> assertThat(x.field()).as(x.title()).isNotNull());
                    assertThat(c.counts().ready()).as(kind + " " + lang + " " + c.lines()).isEqualTo(1);
                }
            }
        }
    }

    @Test
    void handsBackTheLinesToFix() {
        byte[] left = workbooks.problems("export.csv", PATIENTS.getBytes(StandardCharsets.UTF_8), NONE, "fr");
        Check c = imports.check("export-a-corriger.xlsx", left, NONE, "fr");
        assertThat(c.counts().total()).isEqualTo(1);
        assertThat(c.columns()).extracting(ImportViews.FileColumn::title).contains("À corriger", "Solde");
    }

    @Test
    void aClinicSeesOnlyItsOwnImports() {
        Job job = run("export.csv", PATIENTS);
        practice = PostgresTestSupport.newPractice(jdbc);
        as("ADMIN", Permission.values());
        assertThat(imports.list()).isEmpty();
        assertThatThrownBy(() -> imports.undo(job.id())).hasMessageContaining("not found");
        assertThat(check("export.csv", PATIENTS).counts().ready()).isEqualTo(3);
    }

    @Test
    void oneImportAtATimeAndOneLeftByItsServerIsClosed() {
        jdbc.update("INSERT INTO data_import (id, practice_id, kind, file_name, status, total, started_by) VALUES (gen_random_uuid(), ?, 'PATIENTS', 'x', 'RUNNING', 10, ?)", practice, user);
        assertThatThrownBy(() -> imports.start("export.csv", PATIENTS.getBytes(StandardCharsets.UTF_8), NONE)).hasMessageContaining("running");
        jdbc.update("UPDATE data_import SET heartbeat_at = now() - interval '5 minutes' WHERE practice_id = ?", practice);
        assertThat(imports.list().get(0).status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(run("export.csv", PATIENTS).created()).isEqualTo(3);
    }

    @Test
    void theNextCodeSkipsOneThatCameWithTheFile() {
        run("p.csv", "Code patient;Nom;Prénom\nP-00001;Alaoui;Fatima\n;Tazi;Omar\n");
        assertThat(jdbc.queryForList("SELECT patient_code FROM patients WHERE practice_id = ? ORDER BY 1", String.class, practice)).containsExactly("P-00001", "P-00002");
    }
}
