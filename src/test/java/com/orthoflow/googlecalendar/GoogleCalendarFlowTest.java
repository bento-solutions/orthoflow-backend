package com.orthoflow.googlecalendar;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.common.security.AuthenticatedUser;
import com.orthoflow.googlecalendar.application.GoogleCalendarDtos.GoogleCalendarOptions;
import com.orthoflow.googlecalendar.application.GoogleCalendarDtos.GoogleCalendarState;
import com.orthoflow.googlecalendar.application.GoogleCalendarDtos.GoogleCalendarStatus;
import com.orthoflow.googlecalendar.application.GoogleCalendarService;
import com.orthoflow.googlecalendar.application.GoogleCalendarSync;
import com.orthoflow.googlecalendar.application.GoogleLinkException;
import com.orthoflow.scheduling.application.dto.AgendaDtos.EventRequest;
import com.orthoflow.scheduling.application.dto.AgendaDtos.EventResponse;
import com.orthoflow.scheduling.application.service.AgendaConfigService;
import com.orthoflow.scheduling.application.service.SlotBlockChecker;
import com.orthoflow.testsupport.PostgresTestSupport;
import com.orthoflow.testsupport.SpringDbTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Linking a Google Calendar and keeping it in step, against the real database and a stand-in for Google. */
class GoogleCalendarFlowTest extends SpringDbTest {

    private static final FakeGoogle GOOGLE = new FakeGoogle();

    @DynamicPropertySource
    static void google(DynamicPropertyRegistry registry) {
        registry.add("orthoflow.google-calendar.client-id", () -> FakeGoogle.CLIENT_ID);
        registry.add("orthoflow.google-calendar.client-secret", () -> FakeGoogle.CLIENT_SECRET);
        registry.add("orthoflow.google-calendar.token-key", () -> FakeGoogle.TOKEN_KEY);
        registry.add("orthoflow.google-calendar.redirect-uri", () -> "http://localhost:4200/account");
        registry.add("orthoflow.google-calendar.token-url", () -> GOOGLE.baseUrl() + "/token");
        registry.add("orthoflow.google-calendar.revoke-url", () -> GOOGLE.baseUrl() + "/revoke");
        registry.add("orthoflow.google-calendar.api-url", () -> GOOGLE.baseUrl() + "/calendar");
        registry.add("orthoflow.google-calendar.sync-initial-delay-ms", () -> "3600000");
    }

    @Autowired GoogleCalendarService service;
    @Autowired GoogleCalendarSync sync;
    @Autowired AgendaConfigService agenda;
    @Autowired SlotBlockChecker blocks;
    @Autowired JdbcTemplate jdbc;

    private UUID practice;
    private UUID doctor;
    private UUID doctorUser;
    private UUID otherDoctor;
    private UUID admin;
    private UUID assistant;
    private UUID patient;
    /** Tomorrow at ten, so every visit is still to come. */
    private OffsetDateTime ten;

    @BeforeEach
    void clinic() {
        GOOGLE.reset();
        practice = PostgresTestSupport.newPractice(jdbc);
        doctorUser = user("DOCTOR");
        admin = user("ADMIN");
        assistant = user("ASSISTANT");
        doctor = practitioner(doctorUser, "Dr Salma Bennis");
        otherDoctor = practitioner(null, "Dr Yassine Alami");
        patient = PostgresTestSupport.patient(jdbc, practice, "Karima", "Tazi", "1990-01-01", "0611223344", null);
        ten = OffsetDateTime.now(ZoneOffset.UTC).plusDays(1).truncatedTo(ChronoUnit.DAYS).plusHours(10);
        asDoctor();
    }

    /** Leaves nothing linked, so a change in another test's clinic never reaches this stand-in. */
    @AfterEach
    void unlinkEveryone() {
        jdbc.update("DELETE FROM google_calendar_accounts");
    }

    @Test
    void aDoctorLinksTheirCalendarAndTheirVisitsGoThereWithoutNamingThePatient() {
        UUID mine = visit(doctor, ten, 45);
        visit(otherDoctor, ten, 30);

        GoogleCalendarStatus status = link(null);

        assertThat(status.state()).isEqualTo(GoogleCalendarState.CONNECTED);
        assertThat(status.email()).isEqualTo(FakeGoogle.MAILBOX);
        assertThat(status.practitionerId()).isEqualTo(doctor);
        assertThat(status.lastSyncOk()).isTrue();
        assertThat(GOOGLE.liveEvents()).singleElement().satisfies(e -> {
            assertThat(e.path("summary").asText()).isEqualTo("Patient : K. T.");
            assertThat(Instant.parse(e.path("start").path("dateTime").asText())).isEqualTo(ten.toInstant());
            assertThat(Instant.parse(e.path("end").path("dateTime").asText())).isEqualTo(ten.plusMinutes(45).toInstant());
            assertThat(e.path("visibility").asText()).isEqualTo("private");
            assertThat(e.toString()).doesNotContain("Karima", "Tazi", "Détartrage", "secret note");
            assertThat(e.path("extendedProperties").path("private").path("vocaldentId").asText()).isEqualTo(mine.toString());
        });
        // The token is never kept in clear.
        assertThat(jdbc.queryForObject("SELECT refresh_token_enc FROM google_calendar_accounts WHERE user_id = ?", String.class, doctorUser))
                .isNotBlank().doesNotContain(FakeGoogle.REFRESH_TOKEN);
    }

    @Test
    void namesAreSentOnlyWhenAskedForAndTakenBackWhenNot() {
        visit(doctor, ten, 30);
        link(null);
        service.changeOptions(new GoogleCalendarOptions(true, doctor));
        settle();
        assertThat(titles()).containsExactly("Patient : Karima Tazi");
        service.changeOptions(new GoogleCalendarOptions(false, doctor));
        settle();
        assertThat(titles()).containsExactly("Patient : K. T.");
    }

    @Test
    void aSyncWithNothingNewWritesNothing() {
        visit(doctor, ten, 30);
        GOOGLE.remoteSave(null, "Banque", at(14), at(15), Instant.now());
        link(null);
        int writes = GOOGLE.writes().size();
        sync.sync(doctorUser);
        sync.sync(doctorUser);
        assertThat(GOOGLE.writes()).hasSize(writes);
        assertThat(googleEvents()).hasSize(1);
    }

    @Test
    void movedCancelledAndReassignedVisitsFollow() {
        UUID moved = visit(doctor, ten, 30);
        UUID cancelled = visit(doctor, ten.plusHours(1), 30);
        UUID reassigned = visit(doctor, ten.plusHours(2), 30);
        UUID deleted = visit(doctor, ten.plusHours(3), 30);
        link(null);
        assertThat(GOOGLE.liveEvents()).hasSize(4);

        jdbc.update("UPDATE appointments SET date_time = ? WHERE id = ?", ten.plusHours(5), moved);
        jdbc.update("UPDATE appointments SET status = 'CANCELLED' WHERE id = ?", cancelled);
        jdbc.update("UPDATE appointments SET practitioner_id = ? WHERE id = ?", otherDoctor, reassigned);
        jdbc.update("DELETE FROM appointments WHERE id = ?", deleted);
        sync.sync(doctorUser);

        assertThat(GOOGLE.liveEvents()).singleElement().satisfies(e ->
                assertThat(Instant.parse(e.path("start").path("dateTime").asText())).isEqualTo(ten.plusHours(5).toInstant()));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM google_calendar_links WHERE user_id = ?", Integer.class, doctorUser)).isEqualTo(1);
    }

    @Test
    void aVisitMovedOrDeletedInGoogleIsPutBack() {
        UUID visit = visit(doctor, ten, 30);
        link(null);
        String id = GOOGLE.liveEvents().get(0).path("id").asText();

        GOOGLE.remoteEdit(id, e -> ((ObjectNode) e.get("start")).put("dateTime", ten.plusHours(4).toInstant().toString()));
        sync.sync(doctorUser);
        assertThat(Instant.parse(GOOGLE.event(id).path("start").path("dateTime").asText())).isEqualTo(ten.toInstant());

        GOOGLE.remoteCancel(id);
        sync.sync(doctorUser);
        assertThat(GOOGLE.liveEvents()).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT date_time FROM appointments WHERE id = ?", OffsetDateTime.class, visit).toInstant()).isEqualTo(ten.toInstant());
    }

    @Test
    void aColourChosenInGoogleIsLeftAlone() {
        visit(doctor, ten, 30);
        link(null);
        String id = GOOGLE.liveEvents().get(0).path("id").asText();
        int writes = GOOGLE.writes().size();
        GOOGLE.remoteEdit(id, e -> e.put("colorId", "5"));
        sync.sync(doctorUser);
        sync.sync(doctorUser);
        assertThat(GOOGLE.writes()).hasSize(writes);
        assertThat(GOOGLE.event(id).path("colorId").asText()).isEqualTo("5");
    }

    @Test
    void googleEventsBlockTheirOwnersSlotsAndOnlyTheOwnerReadsThem() {
        GOOGLE.remoteSave(null, "Avocat", at(14), at(15), Instant.now());
        link(null);

        OffsetDateTime two = ten.plusHours(4);
        assertThatThrownBy(() -> blocks.assertFree(practice, doctor, null, two, two.plusMinutes(30)))
                .isInstanceOf(ConflictException.class).hasMessageContaining("busy").hasMessageNotContaining("Avocat");
        blocks.assertFree(practice, otherDoctor, null, two, two.plusMinutes(30));

        assertThat(eventsSeenBy(doctorUser)).singleElement().satisfies(e -> {
            assertThat(e.title()).isEqualTo("Avocat");
            assertThat(e.fromGoogle()).isTrue();
            assertThat(e.mine()).isTrue();
        });
        assertThat(eventsSeenBy(assistant)).singleElement().satisfies(e -> {
            assertThat(e.title()).isEqualTo("Occupé");
            assertThat(e.mine()).isFalse();
        });
        UUID id = googleEvents().get(0);
        assertThatThrownBy(() -> agenda.deleteEvent(practice, assistant, id)).isInstanceOf(ConflictException.class);
    }

    @Test
    void freeDeclinedAndInstantEventsStayInGoogle() {
        String free = GOOGLE.remoteSave(null, "Libre", at(9), at(10), Instant.now());
        GOOGLE.remoteEdit(free, e -> e.put("transparency", "transparent"));
        String declined = GOOGLE.remoteSave(null, "Refusé", at(11), at(12), Instant.now());
        GOOGLE.remoteEdit(declined, e -> e.putArray("attendees").addObject().put("self", true).put("responseStatus", "declined"));
        GOOGLE.remoteSave(null, "Rappel", at(13), at(13), Instant.now());
        String later = GOOGLE.remoteSave(null, "Réunion", at(15), at(16), Instant.now());
        link(null);
        assertThat(googleTitles()).containsExactly("Réunion");
        // Marked free afterwards: the time opens again.
        GOOGLE.remoteEdit(later, e -> e.put("transparency", "transparent"));
        sync.sync(doctorUser);
        assertThat(googleTitles()).isEmpty();
        assertThat(GOOGLE.event(later).path("status").asText()).isEqualTo("confirmed");
    }

    @Test
    void googleEventsFollowBothWaysForTheirOwner() {
        String id = GOOGLE.remoteSave(null, "Formation", at(14), at(15), Instant.now(), "guest@example.test");
        link(null);
        GOOGLE.remoteSave(id, "Formation implants", at(15), at(16), Instant.now(), "guest@example.test");
        sync.sync(doctorUser);
        assertThat(googleTitles()).containsExactly("Formation implants");

        UUID event = googleEvents().get(0);
        agenda.updateEvent(practice, doctorUser, event, new EventRequest("Formation implants", ten.plusHours(7), ten.plusHours(8), null, doctor, null, null));
        sync.sync(doctorUser);
        ObjectNode there = GOOGLE.event(id);
        assertThat(Instant.parse(there.path("start").path("dateTime").asText())).isEqualTo(ten.plusHours(7).toInstant());
        assertThat(there.path("attendees")).hasSize(1);
        assertThat(there.path("visibility").isMissingNode()).isTrue();

        agenda.deleteEvent(practice, doctorUser, event);
        sync.sync(doctorUser);
        assertThat(there.path("status").asText()).isEqualTo("cancelled");
    }

    @Test
    void anEventRemovedFromTheDatabaseSomeOtherWayIsNotDeletedInGoogle() {
        String id = GOOGLE.remoteSave(null, "Personnel", at(14), at(15), Instant.now());
        link(null);
        jdbc.update("DELETE FROM calendar_events WHERE google_user_id = ?", doctorUser);
        sync.sync(doctorUser);
        assertThat(GOOGLE.event(id).path("status").asText()).isEqualTo("confirmed");
    }

    @Test
    void someoneElsesMeetingGoesBackToWhereGoogleHasIt() {
        String id = GOOGLE.remoteSave(null, "Congrès", at(14), at(15), Instant.now());
        GOOGLE.ownedBySomeoneElse(id);
        link(null);
        agenda.updateEvent(practice, doctorUser, googleEvents().get(0), new EventRequest("Congrès", ten.plusHours(7), ten.plusHours(8), null, doctor, null, null));
        sync.sync(doctorUser);
        assertThat(eventsSeenBy(doctorUser)).singleElement().satisfies(e -> assertThat(e.startsAt().toInstant()).isEqualTo(ten.plusHours(4).toInstant()));
        assertThat(service.status().lastSyncOk()).isTrue();
    }

    @Test
    void ownEventsAndClosuresGoToGoogleAndOnlyTheOwnOnesComeBackChanged() {
        ZoneId zone = ZoneId.of("Africa/Casablanca");
        LocalDate day = LocalDate.now(zone).plusDays(3);
        EventResponse own = agenda.createEvent(practice, doctorUser, new EventRequest("Labo", ten, ten.plusHours(1), null, doctor, null, null));
        agenda.createEvent(practice, doctorUser, new EventRequest("Fermeture", day.atStartOfDay(zone).toOffsetDateTime(),
                day.plusDays(2).atStartOfDay(zone).toOffsetDateTime(), null, null, null, null));
        agenda.createEvent(practice, doctorUser, new EventRequest("Autre docteur", ten, ten.plusHours(1), null, otherDoctor, null, null));
        link(null);

        assertThat(titles()).containsExactlyInAnyOrder("Labo", "Fermeture");
        ObjectNode closure = named("Fermeture");
        assertThat(closure.path("start").path("date").asText()).isEqualTo(day.toString());
        assertThat(closure.path("end").path("date").asText()).isEqualTo(day.plusDays(2).toString());

        String ownId = named("Labo").path("id").asText();
        GOOGLE.remoteEdit(ownId, e -> e.put("summary", "Labo de prothèse"));
        GOOGLE.remoteCancel(closure.path("id").asText());
        sync.sync(doctorUser);
        assertThat(jdbc.queryForObject("SELECT title FROM calendar_events WHERE id = ?", String.class, own.id())).isEqualTo("Labo de prothèse");
        assertThat(titles()).containsExactlyInAnyOrder("Labo de prothèse", "Fermeture");

        GOOGLE.remoteCancel(ownId);
        sync.sync(doctorUser);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM calendar_events WHERE id = ?", Integer.class, own.id())).isZero();
    }

    @Test
    void anAdministratorChoosesTheAgendaAndTheWholeClinicTakesNoGoogleEvents() {
        visit(doctor, ten, 30);
        visit(otherDoctor, ten, 30);
        GOOGLE.remoteSave(null, "Personnel", at(14), at(15), Instant.now());
        as(admin, "AGENDA_VIEW", "SETTINGS_MANAGE");
        GoogleCalendarStatus whole = link(null);
        assertThat(whole.wholeClinic()).isTrue();
        assertThat(titles()).hasSize(3);
        assertThat(googleEvents()).isEmpty();

        service.changeOptions(new GoogleCalendarOptions(false, otherDoctor));
        settle();
        assertThat(GOOGLE.liveEvents()).hasSize(2); // the other doctor's visit, and the personal event
        assertThat(jdbc.queryForObject("SELECT practitioner_id FROM calendar_events WHERE google_user_id = ?", UUID.class, admin)).isEqualTo(otherDoctor);
    }

    @Test
    void whoMayLink() {
        as(assistant, "AGENDA_VIEW");
        assertThat(service.status().allowed()).isFalse();
        assertThatThrownBy(() -> service.consentUrl(null)).isInstanceOf(GoogleLinkException.class);
        asDoctor();
        assertThatThrownBy(() -> service.consentUrl(otherDoctor)).isInstanceOf(GoogleLinkException.class);
        // Another person's request, even one Google answered, links nothing.
        String state = state(service.consentUrl(null));
        as(admin, "AGENDA_VIEW", "SETTINGS_MANAGE");
        assertProblem(() -> service.link(FakeGoogle.GOOD_CODE, state), GoogleLinkException.Problem.EXPIRED);
        assertProblem(() -> service.link(FakeGoogle.GOOD_CODE, "made.up"), GoogleLinkException.Problem.EXPIRED);
    }

    @Test
    void refusalsAreSaidPlainly() {
        String state = state(service.consentUrl(null));
        assertProblem(() -> service.link("wrong", state), GoogleLinkException.Problem.REFUSED);
        GOOGLE.untickCalendar();
        assertProblem(() -> service.link(FakeGoogle.GOOD_CODE, state), GoogleLinkException.Problem.CALENDAR_UNTICKED);
        assertThat(service.status().state()).isEqualTo(GoogleCalendarState.NONE);
    }

    @Test
    void troubleOnGooglesSideIsRetried() {
        link(null);
        visit(doctor, ten, 30);
        GOOGLE.failNextWrites(1);
        sync.sync(doctorUser);
        assertThat(service.status().lastSyncOk()).isFalse();
        assertThat(service.status().lastSyncError()).isEqualTo("UNREACHABLE");
        sync.sync(doctorUser);
        assertThat(service.status().lastSyncOk()).isTrue();
        assertThat(GOOGLE.liveEvents()).hasSize(1);
    }

    @Test
    void aForgottenPlaceIsReadAgainFromTheStart() {
        GOOGLE.remoteSave(null, "Réunion", at(14), at(15), Instant.now());
        link(null);
        GOOGLE.remoteSave(null, "Banque", at(16), at(17), Instant.now());
        GOOGLE.expireSyncTokens();
        sync.sync(doctorUser);
        assertThat(googleTitles()).containsExactlyInAnyOrder("Réunion", "Banque");
    }

    @Test
    void accessTakenBackInGoogleAsksToLinkAgain() {
        link(null);
        GOOGLE.withdrawAccess();
        sync.sync(doctorUser);
        assertThat(service.status().state()).isEqualTo(GoogleCalendarState.NEEDS_RECONNECT);
        assertThat(service.status().lastSyncError()).isEqualTo("RECONNECT");
    }

    @Test
    void someoneWhoLeftIsNoLongerFollowed() {
        link(null);
        jdbc.update("UPDATE users SET active = FALSE WHERE id = ?", doctorUser);
        visit(doctor, ten, 30);
        sync.sync(doctorUser);
        sync.scheduled();
        assertThat(GOOGLE.liveEvents()).isEmpty();
    }

    @Test
    void unlinkingTakesTheirEventsOutAndLinkingAgainWritesNothingTwice() {
        visit(doctor, ten, 30);
        GOOGLE.remoteSave(null, "Banque", at(14), at(15), Instant.now());
        link(null);
        service.changeOptions(new GoogleCalendarOptions(true, doctor));
        assertThat(service.unlink()).satisfies(s -> {
            assertThat(s.state()).isEqualTo(GoogleCalendarState.DISCONNECTED);
            assertThat(s.showPatientNames()).isFalse();
        });
        assertThat(googleEvents()).isEmpty();
        assertThat(GOOGLE.requests()).anySatisfy(r -> assertThat(r.path()).isEqualTo("/revoke"));
        assertThat(GOOGLE.liveEvents()).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT refresh_token_enc FROM google_calendar_accounts WHERE user_id = ?", String.class, doctorUser)).isNull();

        link(null);
        assertThat(GOOGLE.liveEvents()).hasSize(2);
        assertThat(googleTitles()).containsExactly("Banque");
    }

    @Test
    void aChangeInTheAgendaReachesGoogleByItself() {
        link(null);
        agenda.createEvent(practice, doctorUser, new EventRequest("Labo", ten, ten.plusHours(1), null, doctor, null, null));
        waitFor(() -> titles().contains("Labo"));
    }

    // ── Helpers ──

    private GoogleCalendarStatus link(UUID practitioner) {
        service.link(FakeGoogle.GOOD_CODE, state(service.consentUrl(practitioner)));
        settle();
        return service.status();
    }

    private void settle() {
        waitFor(() -> !service.status().syncing());
    }

    private static void waitFor(java.util.function.BooleanSupplier done) {
        long until = System.currentTimeMillis() + 10_000;
        while (!done.getAsBoolean()) {
            assertThat(System.currentTimeMillis()).as("still waiting").isLessThan(until);
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static void assertProblem(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, GoogleLinkException.Problem problem) {
        assertThatThrownBy(call).isInstanceOfSatisfying(GoogleLinkException.class, e -> assertThat(e.problem()).isEqualTo(problem));
    }

    private static String state(String url) {
        return URLDecoder.decode(UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst("state"), StandardCharsets.UTF_8);
    }

    private String at(int hour) {
        return ten.withHour(hour).toInstant().toString();
    }

    private List<String> titles() {
        return GOOGLE.liveEvents().stream().map(e -> e.path("summary").asText()).toList();
    }

    private ObjectNode named(String title) {
        return GOOGLE.liveEvents().stream().filter(e -> e.path("summary").asText().equals(title)).findFirst().orElseThrow();
    }

    private List<UUID> googleEvents() {
        return jdbc.query("SELECT id FROM calendar_events WHERE practice_id = ? AND google_user_id IS NOT NULL", (rs, i) -> rs.getObject(1, UUID.class), practice);
    }

    private List<String> googleTitles() {
        return jdbc.query("SELECT title FROM calendar_events WHERE practice_id = ? AND google_user_id IS NOT NULL", (rs, i) -> rs.getString(1), practice);
    }

    private List<EventResponse> eventsSeenBy(UUID user) {
        return agenda.events(practice, user, ten.minusDays(1), ten.plusDays(2));
    }

    private void asDoctor() {
        as(doctorUser, "AGENDA_VIEW", "AGENDA_MANAGE");
    }

    private void as(UUID user, String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new AuthenticatedUser(user, "test@example.com", "DOCTOR", practice), null,
                Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
    }

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, practice_id, email, password_hash, first_name, last_name, role, active, created_at, updated_at)
                VALUES (?, ?, ?, 'x', 'Test', 'User', ?, TRUE, now(), now())
                """, id, practice, id + "@example.test", role);
        return id;
    }

    private UUID practitioner(UUID user, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO practitioners (id, practice_id, user_id, display_name) VALUES (?, ?, ?, ?)", id, practice, user, name);
        return id;
    }

    private UUID visit(UUID practitioner, OffsetDateTime at, int minutes) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO appointments (id, practice_id, patient_id, practitioner_id, date_time, duration_minutes, type, status, notes, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 'Détartrage', 'SCHEDULED', 'secret note', now(), now())
                """, id, practice, patient, practitioner, at, minutes);
        return id;
    }
}
