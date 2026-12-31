package com.orthoflow.googlecalendar.application;

import com.orthoflow.audit.application.service.AuditLog;
import com.orthoflow.audit.application.service.AuditCategory;
import com.orthoflow.auth.domain.model.Permission;
import com.orthoflow.common.security.AuthenticatedUser;
import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.googlecalendar.application.GoogleCalendarDtos.GoogleCalendarOptions;
import com.orthoflow.googlecalendar.application.GoogleCalendarDtos.GoogleCalendarState;
import com.orthoflow.googlecalendar.application.GoogleCalendarDtos.GoogleCalendarStatus;
import com.orthoflow.googlecalendar.application.GoogleLinkException.Problem;
import com.orthoflow.googlecalendar.infrastructure.GoogleCalendarClient;
import com.orthoflow.googlecalendar.infrastructure.GoogleCalendarClient.GoogleException;
import com.orthoflow.googlecalendar.infrastructure.GoogleCalendarProperties;
import com.orthoflow.googlecalendar.infrastructure.GoogleTokenCipher;
import com.orthoflow.team.application.service.PractitionerService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * The signed-in person links, sets up and unlinks their own Google Calendar. They sign in on Google's page; Vocaldent
 * never sees the password, only a token Google can take back. {@link GoogleCalendarSync} does the exchange.
 */
@Service
@RequiredArgsConstructor
public class GoogleCalendarService {

    /** How long someone may stay on Google's page. */
    private static final Duration STATE_LIFETIME = Duration.ofMinutes(15);

    private final JdbcTemplate jdbc;
    private final GoogleCalendarClient google;
    private final GoogleCalendarProperties properties;
    private final GoogleTokenCipher cipher;
    private final GoogleCalendarSync sync;
    private final CurrentUserProvider currentUser;
    private final PractitionerService practitioners;
    private final AuditLog audit;

    public GoogleCalendarStatus status() {
        AuthenticatedUser me = currentUser.require();
        UUID own = practitioners.findIdByUser(me.id()).orElse(null);
        boolean choose = canChoose();
        boolean allowed = canSeeAgenda() && (own != null || choose);
        return jdbc.query("""
                SELECT a.*, p.display_name FROM google_calendar_accounts a LEFT JOIN practitioners p ON p.id = a.practitioner_id
                WHERE a.user_id = ? AND a.practice_id = ?
                """, (rs, i) -> {
            UUID practitioner = rs.getObject("practitioner_id", UUID.class);
            return new GoogleCalendarStatus(properties.isConfigured(), allowed, choose, GoogleCalendarState.valueOf(rs.getString("status")),
                    rs.getString("email"), practitioner, rs.getString("display_name"), practitioner == null,
                    rs.getBoolean("show_patient_names"), instant(rs.getTimestamp("connected_at")), instant(rs.getTimestamp("last_sync_at")),
                    (Boolean) rs.getObject("last_sync_ok"), rs.getString("last_sync_error"), sync.isRunning(me.id()));
        }, me.id(), me.practiceId()).stream().findFirst().orElseGet(() -> new GoogleCalendarStatus(properties.isConfigured(), allowed, choose,
                GoogleCalendarState.NONE, null, own, null, own == null, false, null, null, null, null, false));
    }

    /** Google's page for this person and this agenda. The answer is only accepted from the same login, for a quarter of an hour. */
    public String consentUrl(UUID practitionerId) {
        requireConfigured();
        AuthenticatedUser me = currentUser.require();
        UUID agenda = agenda(me, practitionerId);
        String payload = me.id() + "|" + (agenda == null ? "" : agenda) + "|" + Instant.now().plus(STATE_LIFETIME).getEpochSecond();
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return google.consentUrl(encoded + "." + cipher.sign(encoded));
    }

    /** Google sent the person back with a code: it becomes a token, kept encrypted, and a first sync starts. */
    public GoogleCalendarStatus link(String code, String state) {
        requireConfigured();
        AuthenticatedUser me = currentUser.require();
        UUID agenda = agenda(me, agendaOf(me, state));
        GoogleCalendarClient.Tokens tokens;
        try {
            tokens = google.exchange(code);
        } catch (GoogleException e) {
            throw e.status() == 0 ? new GoogleLinkException(Problem.UNREACHABLE, "Google could not be reached")
                    : new GoogleLinkException(Problem.REFUSED, "Google refused the link: " + e.getMessage());
        }
        if (!tokens.calendarAllowed()) {
            throw new GoogleLinkException(Problem.CALENDAR_UNTICKED, "Access to the calendar was not given on Google's page");
        }
        if (tokens.refreshToken() == null) {
            throw new GoogleLinkException(Problem.REFUSED, "Google did not allow lasting access");
        }
        String email = tokens.email() == null ? "Google" : tokens.email().toLowerCase(Locale.ROOT);
        sync.exclusively(me.id(), () -> {
            String before = jdbc.query("SELECT email FROM google_calendar_accounts WHERE user_id = ?", (rs, i) -> rs.getString(1), me.id())
                    .stream().findFirst().orElse(null);
            if (before != null && !before.equals(email)) {
                // Another mailbox: nothing that was in the old one is in this one.
                sync.forgetGoogleEvents(me.id());
                jdbc.update("DELETE FROM google_calendar_links WHERE user_id = ?", me.id());
            }
            jdbc.update("""
                    INSERT INTO google_calendar_accounts (user_id, practice_id, practitioner_id, email, status, refresh_token_enc, connected_at)
                    VALUES (?, ?, ?, ?, 'CONNECTED', ?, now())
                    ON CONFLICT (user_id) DO UPDATE SET practice_id = EXCLUDED.practice_id, practitioner_id = EXCLUDED.practitioner_id,
                        email = EXCLUDED.email, status = 'CONNECTED', refresh_token_enc = EXCLUDED.refresh_token_enc, connected_at = now(),
                        sync_token = NULL, full_read_at = NULL, last_sync_at = NULL, last_sync_ok = NULL, last_sync_error = NULL, updated_at = now()
                    """, me.id(), me.practiceId(), agenda, email, cipher.encrypt(tokens.refreshToken()));
            sync.follow(me.id(), agenda);
        });
        record(me, "GOOGLE_CALENDAR_LINKED");
        sync.start(me.id());
        return status();
    }

    public GoogleCalendarStatus changeOptions(GoogleCalendarOptions options) {
        AuthenticatedUser me = currentUser.require();
        sync.exclusively(me.id(), () -> {
            UUID before = jdbc.query("SELECT practitioner_id FROM google_calendar_accounts WHERE user_id = ? AND practice_id = ?",
                    (rs, i) -> new UUID[]{rs.getObject(1, UUID.class)}, me.id(), me.practiceId()).stream().findFirst()
                    .orElseThrow(() -> new GoogleLinkException(Problem.EXPIRED, "No Google Calendar is linked"))[0];
            UUID agenda = Objects.equals(before, options.practitionerId()) ? before : agenda(me, options.practitionerId());
            jdbc.update("UPDATE google_calendar_accounts SET practitioner_id = ?, show_patient_names = ?, updated_at = now() WHERE user_id = ?",
                    agenda, options.showPatientNames(), me.id());
            if (!Objects.equals(before, agenda)) sync.follow(me.id(), agenda);
        });
        sync.start(me.id());
        return status();
    }

    public GoogleCalendarStatus syncNow() {
        sync.start(currentUser.requireUserId());
        return status();
    }

    /**
     * Forgets the token and takes the person's Google events out of the agenda. What was already written in Google stays
     * there, as the screen says before it asks.
     */
    public GoogleCalendarStatus unlink() {
        AuthenticatedUser me = currentUser.require();
        // Patients' names are asked for again: the next link may be to another Google account.
        sync.exclusively(me.id(), () -> {
            sync.revoke(me.id());
            sync.forgetGoogleEvents(me.id());
            jdbc.update("""
                    UPDATE google_calendar_accounts SET status = 'DISCONNECTED', refresh_token_enc = NULL, sync_token = NULL, full_read_at = NULL,
                        show_patient_names = FALSE, updated_at = now() WHERE user_id = ?
                    """, me.id());
        });
        record(me, "GOOGLE_CALENDAR_UNLINKED");
        return status();
    }

    /** The agenda this person may link: their own as a practitioner; any, or the whole clinic's (null), as an administrator. */
    private UUID agenda(AuthenticatedUser me, UUID asked) {
        UUID own = practitioners.findIdByUser(me.id()).orElse(null);
        if (canSeeAgenda()) {
            if (canChoose()) return asked == null ? null : practitioners.require(me.practiceId(), asked).getId();
            if (own != null && (asked == null || asked.equals(own))) return own;
        }
        throw new GoogleLinkException(Problem.NOT_ALLOWED, "This login has no agenda of its own to link");
    }

    private UUID agendaOf(AuthenticatedUser me, String state) {
        int dot = state.indexOf('.');
        if (dot > 0 && cipher.verify(state.substring(0, dot), state.substring(dot + 1))) {
            String[] parts = new String(Base64.getUrlDecoder().decode(state.substring(0, dot)), StandardCharsets.UTF_8).split("\\|", -1);
            if (parts[0].equals(me.id().toString()) && Instant.now().getEpochSecond() <= Long.parseLong(parts[2])) {
                return parts[1].isEmpty() ? null : UUID.fromString(parts[1]);
            }
        }
        throw new GoogleLinkException(Problem.EXPIRED, "This link request is no longer valid; start again");
    }

    private boolean canSeeAgenda() {
        return currentUser.hasAuthority(Permission.AGENDA_VIEW.name());
    }

    private boolean canChoose() {
        return currentUser.hasAuthority(Permission.SETTINGS_MANAGE.name());
    }

    private void requireConfigured() {
        if (!properties.isConfigured()) throw new GoogleLinkException(Problem.NOT_CONFIGURED, "Google Calendar is not set up on this server");
    }

    private void record(AuthenticatedUser me, String action) {
        audit.record(AuditLog.Event.builder().category(AuditCategory.ADMIN).action(action).practiceId(me.practiceId()).actorId(me.id())
                .actorLabel(me.email()).targetType("google_calendar").targetId(me.id()).build());
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
