package com.orthoflow.whatsappbooking.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.orthoflow.assistant.application.AssistantException;
import com.orthoflow.assistant.application.AssistantModel;
import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.common.tenancy.Tenancy;
import com.orthoflow.compliance.application.service.PatientDataPurger;
import com.orthoflow.messaging.application.service.WhatsAppWebhookService;
import com.orthoflow.messaging.infrastructure.MessagingProperties;
import com.orthoflow.messaging.infrastructure.MessagingProperties.InboundFrom;
import com.orthoflow.testsupport.PostgresTestSupport;
import com.orthoflow.testsupport.SpringDbTest;
import com.orthoflow.whatsappbooking.application.WhatsAppBookingSettings.Unavailable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The whole path with a scripted model: what the bridge delivers, what is answered on WhatsApp, what lands in the agenda. */
class WhatsAppBookingTest extends SpringDbTest {

    private static final String SESSION = "clinic-number";
    private static final String EXAMPLE = "karima bnani tnin jay m3a 5 dl 3chiya bghat t7ed senna";
    private static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");
    /** Always to come, never today. */
    private static final LocalDate MONDAY = LocalDate.now(ZONE).with(TemporalAdjusters.next(DayOfWeek.MONDAY));

    @Autowired
    private WhatsAppWebhookService webhook;
    @Autowired
    private WhatsAppBookingInbox inbox;
    @Autowired
    private WhatsAppBookingSettings settings;
    @Autowired
    private MessagingProperties properties;
    @Autowired
    private Tenancy tenancy;
    @Autowired
    private PatientDataPurger purger;
    @MockitoBean
    private AssistantModel model;

    private final ObjectMapper json = new ObjectMapper();
    private MessagingProperties.WhatsApp saved;
    private JdbcTemplate jdbc;
    private UUID practice;
    private UUID doctor;
    private UUID karima;

    @BeforeEach
    void aClinicWithItsOwnNumber() {
        jdbc = PostgresTestSupport.jdbc();
        practice = PostgresTestSupport.newPractice(jdbc);
        saved = properties.getWhatsapp();
        MessagingProperties.WhatsApp w = new MessagingProperties.WhatsApp();
        w.setEnabled(true);
        w.setApiKey("key");
        w.setSessionId(SESSION);
        w.setPracticeId(practice);
        properties.setWhatsapp(w);
        when(model.configured()).thenReturn(true);
        when(model.modelName()).thenReturn("scripted");

        doctor = practitioner("Dr Samir Tazi");
        type("CHECKUP", "Examen / contrôle", 30, 1);
        type("EXTRACTION", "Extraction", 45, 2);
        for (int weekday = 1; weekday <= 6; weekday++) {
            jdbc.update("INSERT INTO practice_opening_hours (id, practice_id, weekday, open_time, close_time) VALUES (?, ?, ?, '09:00', '19:00')",
                    UUID.randomUUID(), practice, weekday);
        }
        UUID assistant = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, email, password_hash, first_name, last_name, role, practice_id) VALUES (?, ?, 'x', 'A', 'B', 'ADMIN', ?)",
                assistant, assistant + "@x.ma", practice);
        karima = PostgresTestSupport.patient(jdbc, practice, "Karima", "Bennani", "1988-05-02", "0611111111", null);
        settings.put(practice, true);
    }

    @AfterEach
    void restore() {
        properties.setWhatsapp(saved);
    }

    // ── The usual case ──

    @Test
    void theMessageIsReadBackAndBookedOnlyAfterAYes() {
        understood("karima bnani", MONDAY, "MONDAY", 5, "AFTERNOON", "extraction d'une dent", 2);
        write(EXAMPLE);

        assertThat(lastReply()).startsWith("Vocaldent : ajouter ce rendez-vous ?").contains("Karima Bennani", "à 17:00 (45 min)",
                "Motif : extraction d'une dent", "Type : Extraction", "Répondez OUI pour l'ajouter").doesNotContain("0611111111", "1988");
        assertThat(booked()).isEmpty();

        write("oui");

        Map<String, Object> visit = booked().get(0);
        assertThat(visit).containsEntry("patient_id", karima).containsEntry("practitioner_id", doctor).containsEntry("duration_minutes", 45)
                .containsEntry("type", "Extraction").containsEntry("status", "SCHEDULED");
        assertThat(at(visit)).isEqualTo(monday(17, 0).toInstant());
        assertThat((String) visit.get("notes")).isEqualTo("extraction d'une dent\nVia WhatsApp : « " + EXAMPLE + " »");
        assertThat(lastReply()).startsWith("Vocaldent : c'est noté : Karima Bennani, lundi");
        assertThat(jdbc.queryForList("SELECT recipient FROM message_outbox WHERE practice_id = ? AND channel = 'WHATSAPP'", String.class, practice))
                .containsOnly("+212600000001");
        assertThat(jdbc.queryForObject("SELECT actor_name FROM activity_events WHERE practice_id = ? AND entity_type = 'APPOINTMENT'", String.class, practice))
                .isEqualTo("WhatsApp du cabinet");
        assertThat(jdbc.queryForObject("SELECT subject FROM message_outbox WHERE practice_id = ? AND channel = 'IN_APP'", String.class, practice))
                .isEqualTo("Rendez-vous ajouté par WhatsApp");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_usage WHERE practice_id = ? AND kind = 'whatsapp' AND user_id IS NULL", Integer.class, practice))
                .isOne();
    }

    @Test
    void aSecondYesAndASecondDeliveryBookNothingMore() {
        understood("Karima Bennani", MONDAY, "", 17, "UNSAID", "", 0);
        String request = UUID.randomUUID().toString();
        deliver(request, "Karima Bennani lundi 17h", null, OffsetDateTime.now());
        deliver(request, "Karima Bennani lundi 17h", null, OffsetDateTime.now());
        String yes = UUID.randomUUID().toString();
        deliver(yes, "oui", null, OffsetDateTime.now());
        deliver(yes, "oui", null, OffsetDateTime.now());
        write("oui");
        assertThat(booked()).hasSize(1);
        assertThat(replies()).hasSize(2);
    }

    @Test
    void aYesSentBeforeTheProposalCouldBeReadBooksNothing() {
        understood("Karima Bennani", MONDAY, "", 17, "UNSAID", "", 0);
        write("Karima Bennani lundi 17h");
        deliverUnread(UUID.randomUUID().toString(), "oui", null, OffsetDateTime.now());
        assertThat(booked()).isEmpty();
        assertThat(lastReply()).contains("avant ma question");
        deliver(UUID.randomUUID().toString(), "oui", null, OffsetDateTime.now().minusMinutes(1));
        assertThat(booked()).isEmpty();
        write("oui");
        assertThat(booked()).hasSize(1);
    }

    @Test
    void aNoLeavesTheAgendaAlone() {
        understood("Karima Bennani", MONDAY, "", 17, "UNSAID", "", 0);
        write("Karima Bennani lundi 17h");
        write("non");
        write("oui");
        assertThat(booked()).isEmpty();
        assertThat(lastReply()).contains("annulé, rien n'a été ajouté");
    }

    // ── What is not certain is asked ──

    @Test
    void severalPatientsThatFitAreOfferedAndNoneIsPicked() {
        PostgresTestSupport.patient(jdbc, practice, "Karima", "Benani", "1995-01-01", "0622222222", null);
        understood("karima bnani", MONDAY, "MONDAY", 5, "AFTERNOON", "", 0);
        write(EXAMPLE);
        assertThat(lastReply()).contains("quel patient", "1. ", "2. ", "1988", "1995").doesNotContain("06");

        write("oui");
        assertThat(lastReply()).contains("numéro de votre choix");
        write("7");
        assertThat(lastReply()).contains("de 1 à 2");
        String second = replies().get(0).lines().filter(l -> l.startsWith("2. ")).findFirst().orElseThrow();
        write("2");
        assertThat(lastReply()).contains("ajouter ce rendez-vous ?", second.substring(3, second.indexOf(',')));
        write("oui");
        assertThat(booked()).hasSize(1);
        assertThat((UUID) booked().get(0).get("patient_id")).isEqualTo(second.contains("1988") ? karima
                : jdbc.queryForObject("SELECT id FROM patients WHERE practice_id = ? AND last_name = 'Benani'", UUID.class, practice));
    }

    @Test
    void aNameWrittenExactlyIsThatPatientEvenWhenAnotherSoundsLikeIt() {
        PostgresTestSupport.patient(jdbc, practice, "Karima", "Benani", "1995-01-01", "0622222222", null);
        understood("Bennani Karima", MONDAY, "", 17, "UNSAID", "", 0);
        write("Bennani Karima lundi 17h");
        assertThat(lastReply()).contains("ajouter ce rendez-vous ?", "Karima Bennani");
    }

    @Test
    void anHourThatCanBeMorningOrEveningIsAskedOnlyWhenTheClinicIsOpenAtBoth() {
        understood("Karima Bennani", MONDAY, "", 5, "UNSAID", "", 0);
        write("Karima Bennani lundi 5h");
        assertThat(lastReply()).contains("à 17:00");
        write("non");

        jdbc.update("UPDATE practice_opening_hours SET open_time = '07:00', close_time = '21:00' WHERE practice_id = ?", practice);
        understood("Karima Bennani", MONDAY, "", 8, "UNSAID", "", 0);
        write("Karima Bennani lundi 8h");
        assertThat(lastReply()).contains("à quelle heure", "1. 08:00", "2. 20:00");
        write("2");
        write("oui");
        assertThat(at(booked().get(0))).isEqualTo(monday(20, 0).toInstant());
    }

    @Test
    void withSeveralPractitionersTheOneNamedOrThePatientsOwnIsTakenAndOtherwiseItIsAsked() {
        UUID other = practitioner("Dr Leila Idrissi");
        understood("Karima Bennani", MONDAY, "", 17, "UNSAID", "", 0);
        write("Karima Bennani lundi 17h");
        assertThat(lastReply()).contains("quel praticien", "Dr Samir Tazi", "Dr Leila Idrissi");
        write("non");

        answersWith(call("Karima Bennani", MONDAY, "", 17, "UNSAID", "", 0, "dr idrissi"));
        write("Karima Bennani lundi 17h avec dr idrissi");
        assertThat(lastReply()).contains("Praticien : Dr Leila Idrissi");
        write("non");

        jdbc.update("UPDATE patients SET primary_practitioner_id = ? WHERE id = ?", other, karima);
        understood("Karima Bennani", MONDAY, "", 17, "UNSAID", "", 0);
        write("Karima Bennani lundi 17h");
        assertThat(lastReply()).contains("Praticien : Dr Leila Idrissi");
    }

    // ── The agenda ──

    @Test
    void aTakenHourIsNeverDoubledAndOthersAreOffered() {
        visit(PostgresTestSupport.patient(jdbc, practice, "Omar", "Fassi", null, null, null), monday(17, 0), doctor);
        understood("Karima Bennani", MONDAY, "", 17, "UNSAID", "", 0);
        write("Karima Bennani lundi 17h");
        assertThat(lastReply()).contains("est déjà pris", "1. 16:15", "2. 16:30", "3. 17:30").doesNotContain("Omar", "Fassi");
        write("3");
        write("oui");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM appointments WHERE practice_id = ? AND patient_id = ? AND date_time = ?", Integer.class,
                practice, karima, monday(17, 30))).isOne();
    }

    @Test
    void aVisitEnteredWithoutAPractitionerTakesTheHourToo() {
        visit(PostgresTestSupport.patient(jdbc, practice, "Omar", "Fassi", null, null, null), monday(17, 0), null);
        understood("Karima Bennani", MONDAY, "", 17, "UNSAID", "", 0);
        write("Karima Bennani lundi 17h");
        assertThat(lastReply()).contains("est déjà pris");
    }

    @Test
    void anHourTakenBetweenTheProposalAndTheYesIsNotBooked() {
        understood("Karima Bennani", MONDAY, "", 17, "UNSAID", "", 0);
        write("Karima Bennani lundi 17h");
        visit(PostgresTestSupport.patient(jdbc, practice, "Omar", "Fassi", null, null, null), monday(17, 0), doctor);
        write("oui");
        assertThat(lastReply()).contains("est déjà pris");
        assertThat(booked()).hasSize(1);
    }

    @Test
    void theSamePatientIsNotBookedTwiceAtOnceAndAnotherVisitThatDayIsMentioned() {
        visit(karima, monday(17, 0), doctor);
        understood("Karima Bennani", MONDAY, "", 17, "UNSAID", "", 0);
        write("Karima Bennani lundi 17h");
        assertThat(lastReply()).contains("a déjà un rendez-vous");

        understood("Karima Bennani", MONDAY, "", 10, "MORNING", "", 0);
        write("Karima Bennani lundi 10h");
        assertThat(lastReply()).contains("Attention : déjà un rendez-vous ce jour-là à 17:00");
    }

    @Test
    void aClosedDayAPastHourAnUnknownNameAndAMissingDayAreSaidPlainly() {
        understood("Karima Bennani", MONDAY.minusDays(1), "SUNDAY", 17, "UNSAID", "", 0);
        write("Karima Bennani dimanche 17h");
        // Today being a Sunday, the hour may be gone already; either way nothing is proposed.
        assertThat(lastReply()).containsAnyOf("fermé", "déjà passé");
        understood("Karima Bennani", LocalDate.now(ZONE).minusDays(1), "", 17, "UNSAID", "", 0);
        write("Karima Bennani hier 17h");
        assertThat(lastReply()).contains("déjà passé");
        understood("Zineb Ouazzani", MONDAY, "", 17, "UNSAID", "", 0);
        write("Zineb Ouazzani lundi 17h");
        assertThat(lastReply()).contains("aucun patient ne s'appelle « Zineb Ouazzani »");
        understood("Karima Bennani", null, "", -1, "UNSAID", "", 0);
        write("Karima Bennani 2 dents");
        assertThat(lastReply()).contains("le jour", "l'heure", "Renvoyez le message complet");
        write("oui");
        assertThat(booked()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM patients WHERE practice_id = ?", Integer.class, practice)).isOne();
    }

    // ── Several at once ──

    @Test
    void aPlainYesIsNotGuessedBetweenTwoRequestsButANumberOrAQuoteIsFollowed() {
        UUID omar = PostgresTestSupport.patient(jdbc, practice, "Omar", "Fassi", null, null, null);
        answersWith(call("Karima Bennani", MONDAY, "", 17, "UNSAID", "", 0, ""), call("Omar Fassi", MONDAY, "", 10, "MORNING", "", 0, ""));
        write("lundi : Karima Bennani 17h, Omar Fassi 10h");
        write("oui");
        assertThat(lastReply()).contains("plusieurs demandes attendent", "1. Karima Bennani", "2. Omar Fassi");
        assertThat(booked()).isEmpty();

        write("oui 2");
        assertThat(booked()).hasSize(1);
        assertThat(booked().get(0)).containsEntry("patient_id", omar);
        assertThat((String) booked().get(0).get("notes")).isEqualTo("Via WhatsApp");

        understood("Omar Fassi", MONDAY, "", 15, "UNSAID", "", 0);
        write("Omar Fassi lundi 15h");
        jdbc.update("UPDATE message_outbox SET provider_message_id = 'Q' || replace(id::text, '-', '') WHERE practice_id = ?", practice);
        String first = jdbc.queryForObject("""
                SELECT o.provider_message_id FROM message_outbox o JOIN whatsapp_booking_requests r ON r.id = o.related_id
                WHERE r.practice_id = ? AND r.patient_id = ?""", String.class, practice, karima);
        deliver(UUID.randomUUID().toString(), "oui", first, OffsetDateTime.now());
        assertThat(booked()).hasSize(2).anyMatch(v -> v.get("patient_id").equals(karima));
    }

    // ── Who may, and what leaves ──

    @Test
    void offUntilSomebodyTurnsItOn() {
        settings.put(practice, false);
        write(EXAMPLE);
        verify(model, never()).complete(any(), any());
        assertThat(replies()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM whatsapp_booking_inbox WHERE practice_id = ?", Integer.class, practice)).isZero();
    }

    @Test
    void aNumberSharedWithTheCrmIsRefusedUnlessTheOperatorAllowsIt() {
        settings.put(practice, false);
        properties.getWhatsapp().setInboundFrom(InboundFrom.LANDING_PAGE);
        assertThat(settings.get(practice).unavailable()).isEqualTo(Unavailable.SHARED_NUMBER);
        assertThatThrownBy(() -> settings.put(practice, true)).isInstanceOf(ConflictException.class);
        properties.getWhatsapp().getBooking().setOnSharedNumber(true);
        assertThat(settings.put(practice, true).enabled()).isTrue();
        assertThat(settings.get(UUID.randomUUID()).unavailable()).isEqualTo(Unavailable.NO_WHATSAPP);
    }

    @Test
    void aPatientWritingTheSameWordsBooksNothing() {
        String event = """
                {"events":[{"id":"1","sessionId":"%s","type":"message.upsert","data":{"direction":"IN","wamid":"%s","phoneE164":"+212611111111","body":"%s"}},
                           {"id":"2","sessionId":"%s","type":"message.upsert","data":{"direction":"OUT","wamid":"%s","phoneE164":"+212611111111","body":"%s"}},
                           {"id":"3","sessionId":"other-clinic","type":"self.message","data":{"wamid":"%s","phoneE164":"+212600000009","occurredAt":"%s","body":"%s"}}]}
                """.formatted(SESSION, UUID.randomUUID(), EXAMPLE, SESSION, UUID.randomUUID(), EXAMPLE, UUID.randomUUID(), OffsetDateTime.now(), EXAMPLE);
        assertThat(tenancy.callAcrossClinics(() -> webhook.handle(event))).isEmpty();
        inbox.handleAll();
        verify(model, never()).complete(any(), any());
        assertThat(booked()).isEmpty();
    }

    @Test
    void theModelGetsTheMessageAndNoPatientFromTheFiles() {
        PostgresTestSupport.patient(jdbc, practice, "Omar", "Fassi", null, "0633333333", null);
        understood("karima bnani", MONDAY, "MONDAY", 5, "AFTERNOON", "", 0);
        write(EXAMPLE);
        ArgumentCaptor<ArrayNode> sent = ArgumentCaptor.forClass(ArrayNode.class);
        verify(model).complete(sent.capture(), any());
        assertThat(sent.getValue().toString()).contains(EXAMPLE, "Monday " + MONDAY).doesNotContain("Bennani", "Fassi", "0611111111", "0633333333", "Tazi");
    }

    @Test
    void aNoteIsNeitherKeptNorAnswered() {
        write("acheter du café");
        verify(model, never()).complete(any(), any());
        answersWith();
        write("payer le loyer avant le 5");
        assertThat(replies()).isEmpty();
        assertThat(jdbc.queryForList("SELECT body FROM whatsapp_booking_inbox WHERE practice_id = ?", String.class, practice)).containsExactly((String) null);
    }

    @Test
    void anOldMessageAUsedUpLimitAndAModelThatFailsBookNothing() {
        deliver(UUID.randomUUID().toString(), EXAMPLE, null, OffsetDateTime.now().minusHours(2));
        assertThat(lastReply()).contains("reçu trop tard");
        deliver(UUID.randomUUID().toString(), EXAMPLE, null, OffsetDateTime.now().minusDays(3));
        assertThat(replies()).hasSize(1);
        verify(model, never()).complete(any(), any());

        when(model.complete(any(), any())).thenThrow(new AssistantException(AssistantException.Code.MODEL_FAILED, "down"));
        write(EXAMPLE);
        assertThat(lastReply()).contains("ne répond pas");

        properties.getWhatsapp().getBooking().setDailyLimit(3);
        write(EXAMPLE);
        assertThat(lastReply()).contains("la limite de 3 demandes");
        write(EXAMPLE);
        assertThat(replies()).hasSize(3);
    }

    @Test
    void aProposalNobodyAnsweredExpires() {
        understood("Karima Bennani", MONDAY, "", 17, "UNSAID", "", 0);
        write("Karima Bennani lundi 17h");
        jdbc.update("UPDATE whatsapp_booking_requests SET expires_at = now() - interval '1 minute' WHERE practice_id = ?", practice);
        write("oui");
        assertThat(lastReply()).contains("a expiré");
        assertThat(booked()).isEmpty();
    }

    @Test
    void erasingThePatientTakesTheRequestAndTheAnswersThatNameThem() {
        understood("Karima Bennani", MONDAY, "", 17, "UNSAID", "", 0);
        write("Karima Bennani lundi 17h");
        signInTo(practice);
        purger.onPatientErased(karima);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM whatsapp_booking_requests WHERE practice_id = ?", Integer.class, practice)).isZero();
        assertThat(replies()).isEmpty();
    }

    // ── Helpers ──

    private void write(String body) {
        deliver(UUID.randomUUID().toString(), body, null, OffsetDateTime.now());
    }

    /** As the bridge delivers it, then waits until it is handled. */
    private void deliver(String wamid, String body, String quoted, OffsetDateTime sentAt) {
        jdbc.update("UPDATE message_outbox SET status = 'SENT', sent_at = now() WHERE practice_id = ? AND sent_at IS NULL", practice);
        deliverUnread(wamid, body, quoted, sentAt);
    }

    /** Without what was answered before having reached the phone. */
    private void deliverUnread(String wamid, String body, String quoted, OffsetDateTime sentAt) {
        ObjectNode data = json.createObjectNode().put("wamid", wamid).put("body", body).put("quotedWamid", quoted)
                .put("phoneE164", "+212600000001").put("occurredAt", sentAt.toString());
        ObjectNode batch = json.createObjectNode();
        batch.putArray("events").addObject().put("id", 1).put("sessionId", SESSION).put("type", "self.message").set("data", data);
        assertThat(tenancy.callAcrossClinics(() -> webhook.handle(batch.toString()))).isEmpty();
        inbox.handleAll();
    }

    private void understood(String name, LocalDate day, String weekday, int hour, String part, String reason, int type) {
        answersWith(call(name, day, weekday, hour, part, reason, type, ""));
    }

    private ObjectNode call(String name, LocalDate day, String weekday, int hour, String part, String reason, int type, String practitioner) {
        return json.createObjectNode().put("patient_name", name).put("date", day == null ? "" : day.toString()).put("weekday_said", weekday)
                .put("hour", hour).put("minute", 0).put("part_of_day", part).put("reason_fr", reason).put("visit_type", type)
                .put("practitioner_name", practitioner);
    }

    private void answersWith(ObjectNode... calls) {
        ObjectNode completion = json.createObjectNode();
        ArrayNode toolCalls = completion.putArray("choices").addObject().putObject("message").put("content", "NO").putArray("tool_calls");
        for (ObjectNode call : calls) {
            toolCalls.addObject().putObject("function").put("name", "book_appointment").put("arguments", call.toString());
        }
        completion.putObject("usage").put("prompt_tokens", 900).put("completion_tokens", 60);
        when(model.complete(any(), any())).thenReturn((JsonNode) completion);
    }

    private List<String> replies() {
        return jdbc.queryForList("SELECT body FROM message_outbox WHERE practice_id = ? AND channel = 'WHATSAPP' ORDER BY created_at", String.class, practice);
    }

    private String lastReply() {
        List<String> all = replies();
        assertThat(all).isNotEmpty();
        return all.get(all.size() - 1);
    }

    private List<Map<String, Object>> booked() {
        return jdbc.queryForList("SELECT * FROM appointments WHERE practice_id = ? ORDER BY created_at", practice);
    }

    private static java.time.Instant at(Map<String, Object> visit) {
        return ((java.sql.Timestamp) visit.get("date_time")).toInstant();
    }

    private static OffsetDateTime monday(int hour, int minute) {
        return MONDAY.atTime(hour, minute).atZone(ZONE).toOffsetDateTime();
    }

    private UUID practitioner(String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO practitioners (id, practice_id, display_name) VALUES (?, ?, ?)", id, practice, name);
        return id;
    }

    private void type(String code, String name, int minutes, int order) {
        jdbc.update("INSERT INTO appointment_types (id, practice_id, code, name_fr, name_en, name_ar, default_duration_minutes, display_order) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), practice, code, name, name, name, minutes, order);
    }

    private void visit(UUID patient, OffsetDateTime at, UUID practitioner) {
        jdbc.update("INSERT INTO appointments (id, practice_id, patient_id, date_time, duration_minutes, type, status, practitioner_id, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, 30, 'Contrôle', 'SCHEDULED', ?, now(), now())", UUID.randomUUID(), practice, patient, at, practitioner);
    }
}
