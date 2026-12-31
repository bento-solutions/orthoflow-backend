package com.orthoflow.googlecalendar.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.orthoflow.common.events.ClinicChanged;
import com.orthoflow.common.events.LiveEventPublisher;
import com.orthoflow.common.tenancy.PracticeZone;
import com.orthoflow.googlecalendar.infrastructure.GoogleCalendarClient;
import com.orthoflow.googlecalendar.infrastructure.GoogleCalendarClient.GoogleException;
import com.orthoflow.googlecalendar.infrastructure.GoogleCalendarProperties;
import com.orthoflow.googlecalendar.infrastructure.GoogleTokenCipher;
import com.orthoflow.scheduling.application.port.LinkedCalendar;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Keeps an agenda and its owner's Google Calendar in step.
 *
 * <ul>
 *   <li><b>Appointments</b> go to Google and are only ever changed here: one that was moved or deleted in Google is put
 *       back. A slip of the finger on a phone must not move a patient's visit. Google gets the time and the patient's
 *       initials (their name if the person asked for it), never the type of visit or a note.</li>
 *   <li><b>Events written here</b> (a meeting, a closure) go to Google. One that is the practitioner's own follows both
 *       ways; one for the whole clinic is put back like an appointment.</li>
 *   <li><b>Events written in Google</b> come in as busy time for that practitioner, so nobody books over them. Those
 *       marked "free", declined, or without a duration do not. The whole clinic's agenda takes none in: one person's
 *       dentist appointment would close it for everyone.</li>
 * </ul>
 *
 * A sync compares what Google should have with what was last sent, instead of being told of each change: appointments
 * are written from a dozen places (booking page, reminders' replies, imports), and none can be forgotten this way.
 */
@Slf4j
@Service
public class GoogleCalendarSync implements LinkedCalendar {

    /** Older visits stay as they are in Google. */
    private static final Duration PAST = Duration.ofDays(1);
    private static final Duration AHEAD = Duration.ofDays(365);
    /** The window above moves with the days, so what has come into it is read again from time to time. */
    private static final Duration FULL_READ_EVERY = Duration.ofDays(7);
    private static final int MAX_PAGES = 80;
    /** When Google refuses this many records in a row of one sync, it is not about the records. */
    private static final int MAX_REFUSALS = 10;
    private static final long SETTLE_SECONDS = 3;
    private static final String EVENT_COLOR = "#4285f4";
    static final String BUSY = "Occupé";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final GoogleCalendarClient google;
    private final GoogleCalendarProperties properties;
    private final GoogleTokenCipher cipher;
    private final PracticeZone zones;
    private final LiveEventPublisher liveEvents;

    private final Map<UUID, Access> accessTokens = new ConcurrentHashMap<>();
    private final Map<UUID, ReentrantLock> locks = new ConcurrentHashMap<>();
    /** Asked for and not finished. */
    private final Set<UUID> running = ConcurrentHashMap.newKeySet();
    private final Set<UUID> settling = ConcurrentHashMap.newKeySet();
    private final ExecutorService runs = Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "google-calendar-timer");
        t.setDaemon(true);
        return t;
    });

    public GoogleCalendarSync(JdbcTemplate jdbc, PlatformTransactionManager transactions, GoogleCalendarClient google,
                              GoogleCalendarProperties properties, GoogleTokenCipher cipher, PracticeZone zones, LiveEventPublisher liveEvents) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.google = google;
        this.properties = properties;
        this.cipher = cipher;
        this.zones = zones;
        this.liveEvents = liveEvents;
    }

    enum Kind { APPOINTMENT, EVENT, GOOGLE }

    private record Access(String token, Instant expiresAt) {
    }

    /** {@code practitionerId} null: the whole clinic's agenda. */
    private record Account(UUID userId, UUID practiceId, UUID practitionerId, String calendarId, String refreshTokenEnc, boolean showNames,
                           String syncToken, Instant fullReadAt, ZoneId zone) {
        boolean wholeClinic() {
            return practitionerId == null;
        }
    }

    /** A record that has a copy in Google; times and title signature are those last sent or read. */
    private record Link(Kind kind, UUID entityId, String googleId, String etag, String titleSig, Instant start, Instant end,
                        boolean deleteRequested) {
    }

    /** What Google should show. {@code own}: the practitioner's own event, which may also be changed in Google. */
    private record Item(Kind kind, UUID id, String title, Instant start, Instant end, boolean own) {
    }

    private record Read(String title, Instant start, Instant end) {
    }

    // ── When ──

    public boolean isRunning(UUID userId) {
        ReentrantLock lock = locks.get(userId);
        return running.contains(userId) || (lock != null && lock.isLocked());
    }

    /** Syncs in the background; asking again while one is waiting or running changes nothing. */
    public void start(UUID userId) {
        if (!running.add(userId)) return;
        runs.execute(() -> {
            try {
                sync(userId);
            } finally {
                running.remove(userId);
            }
        });
    }

    /** An appointment or an event changed: the calendars that follow this clinic are synced once things settle. */
    @EventListener
    public void onClinicChanged(ClinicChanged change) {
        if (!properties.isConfigured() || !(change.type().equals("appointment") || change.type().equals("agenda-config"))) return;
        if (!settling.add(change.practiceId())) return;
        timer.schedule(() -> {
            settling.remove(change.practiceId());
            runs.execute(() -> connected("AND a.practice_id = ?", change.practiceId()).forEach(this::syncQuietly));
        }, SETTLE_SECONDS, TimeUnit.SECONDS);
    }

    @Scheduled(fixedDelayString = "${orthoflow.google-calendar.sync-interval-ms:300000}",
            initialDelayString = "${orthoflow.google-calendar.sync-initial-delay-ms:90000}")
    public void scheduled() {
        if (properties.isConfigured()) connected("").forEach(this::syncQuietly);
    }

    @PreDestroy
    void stop() {
        timer.shutdownNow();
        runs.shutdown();
    }

    private void syncQuietly(UUID userId) {
        try {
            sync(userId);
        } catch (RuntimeException e) {
            log.warn("Google Calendar of user {} not synced: {}", userId, e.toString());
        }
    }

    /** People who left the clinic keep nothing in step: their login is inactive. */
    private List<UUID> connected(String more, Object... args) {
        return jdbc.query("SELECT a.user_id FROM google_calendar_accounts a JOIN users u ON u.id = a.user_id AND u.active"
                + " WHERE a.status = 'CONNECTED' " + more, (rs, i) -> rs.getObject(1, UUID.class), args);
    }

    // ── For the service ──

    void exclusively(UUID userId, Runnable work) {
        ReentrantLock lock = locks.computeIfAbsent(userId, k -> new ReentrantLock());
        lock.lock();
        try {
            work.run();
        } finally {
            lock.unlock();
        }
    }

    /** The agenda followed is another one: the Google events move to its practitioner, or leave the whole clinic's. */
    void follow(UUID userId, UUID practitionerId) {
        accessTokens.remove(userId);
        if (practitionerId == null) forgetGoogleEvents(userId);
        else jdbc.update("UPDATE calendar_events SET practitioner_id = ? WHERE google_user_id = ?", practitionerId, userId);
        jdbc.update("UPDATE google_calendar_accounts SET sync_token = NULL, full_read_at = NULL WHERE user_id = ?", userId);
    }

    /** Takes this person's Google events out of the agenda. Nothing changes in Google. */
    void forgetGoogleEvents(UUID userId) {
        tx.executeWithoutResult(s -> {
            jdbc.update("DELETE FROM google_calendar_links WHERE user_id = ? AND kind = 'GOOGLE'", userId);
            jdbc.query("DELETE FROM calendar_events WHERE google_user_id = ? RETURNING practice_id", (rs, i) -> rs.getObject(1, UUID.class), userId)
                    .stream().findFirst().ifPresent(practice -> liveEvents.publish(practice, "agenda-config", null));
        });
    }

    /** Best effort: whether or not Google answers, the token is forgotten here. */
    void revoke(UUID userId) {
        accessTokens.remove(userId);
        jdbc.query("SELECT refresh_token_enc FROM google_calendar_accounts WHERE user_id = ? AND refresh_token_enc IS NOT NULL",
                (rs, i) -> rs.getString(1), userId).forEach(sealed -> {
            try {
                google.revoke(cipher.decrypt(sealed));
            } catch (RuntimeException e) {
                log.warn("Google token of user {} not revoked: {}", userId, e.getMessage());
            }
        });
    }

    @Override
    public void deletedByOwner(UUID eventId) {
        jdbc.update("UPDATE google_calendar_links SET delete_requested = TRUE WHERE kind = 'GOOGLE' AND entity_id = ?", eventId);
    }

    // ── One sync ──

    /** Reads what changed in Google, then sends what differs. Does nothing when no calendar is linked. */
    public void sync(UUID userId) {
        exclusively(userId, () -> {
            Account account = account(userId);
            if (account == null || !properties.isConfigured()) return;
            String error = null;
            try {
                if (pull(account)) liveEvents.publish(account.practiceId(), "agenda-config", null);
                if (push(account)) error = "REFUSED";
            } catch (GoogleException e) {
                if (e.status() == 401) accessTokens.remove(userId);
                error = "invalid_grant".equals(e.code()) || e.status() == 401 ? "RECONNECT" : e.limited() ? "LIMIT" : e.passing() ? "UNREACHABLE" : "REFUSED";
                log.warn("Google Calendar of user {} not synced ({} {}): {}", userId, e.status(), e.code(), e.getMessage());
            } catch (RuntimeException e) {
                error = "REFUSED";
                log.error("Google Calendar of user {} not synced", userId, e);
            }
            jdbc.update("UPDATE google_calendar_accounts SET last_sync_at = now(), last_sync_ok = ?, last_sync_error = ?, updated_at = now() WHERE user_id = ?",
                    error == null, error, userId);
        });
    }

    // ── From Google ──

    /** @return whether the agenda changed */
    private boolean pull(Account account) {
        String token = accessToken(account);
        Instant now = Instant.now();
        Instant from = now.minus(PAST);
        Instant until = now.plus(AHEAD);
        String syncToken = account.fullReadAt() == null || account.fullReadAt().isBefore(now.minus(FULL_READ_EVERY)) ? null : account.syncToken();
        Set<String> seen = new HashSet<>();
        String page = null;
        boolean changed = false;
        for (int pages = 0; pages < MAX_PAGES; pages++) {
            GoogleCalendarClient.Page result;
            try {
                result = google.list(token, account.calendarId(), syncToken, page, from, until);
            } catch (GoogleException e) {
                if (e.status() != 410 || syncToken == null) throw e;
                // Google no longer knows where we were: read everything again.
                syncToken = null;
                page = null;
                continue;
            }
            for (JsonNode item : result.items()) {
                String id = item.path("id").asText(null);
                if (id == null) continue;
                if (!"cancelled".equals(item.path("status").asText())) seen.add(id);
                try {
                    changed |= Boolean.TRUE.equals(tx.execute(s -> apply(account, id, item, from, until)));
                } catch (RuntimeException e) {
                    log.warn("Google event {} of user {} not read: {}", id, account.userId(), e.toString());
                }
            }
            page = result.nextPageToken();
            if (page == null) {
                boolean full = syncToken == null;
                if (full) changed |= dropUnseen(account, seen, from, until);
                jdbc.update("UPDATE google_calendar_accounts SET sync_token = ?, full_read_at = CASE WHEN ? THEN now() ELSE full_read_at END WHERE user_id = ?",
                        result.nextSyncToken(), full, account.userId());
                return changed;
            }
        }
        log.warn("Google Calendar of user {} is longer than {} pages; the rest was not read", account.userId(), MAX_PAGES);
        return changed;
    }

    /** One event as Google has it now. Runs in a transaction. */
    private boolean apply(Account account, String googleId, JsonNode item, Instant from, Instant until) {
        Link link = link(account, googleId);
        JsonNode ours = item.path("extendedProperties").path("private");
        boolean cancelled = "cancelled".equals(item.path("status").asText());

        if (link == null) {
            if (ours.hasNonNull("vocaldentId")) {
                adopt(account, googleId, ours, cancelled);
                return false;
            }
            Read read = cancelled || account.wholeClinic() || !isBusy(item) ? null : read(item, account);
            if (read == null || !read.end().isAfter(from) || !read.start().isBefore(until)) return false;
            UUID id = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO calendar_events (id, practice_id, title, starts_at, ends_at, practitioner_id, color, created_by, created_at, google_user_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), ?)
                    """, id, account.practiceId(), read.title(), ts(read.start()), ts(read.end()), account.practitionerId(), EVENT_COLOR,
                    account.userId(), account.userId());
            save(account, Kind.GOOGLE, id, googleId, etag(item), read.title(), read.start(), read.end());
            return true;
        }
        if (link.deleteRequested()) return false; // on its way out of Google

        if (!cancelled && link.etag() != null && link.etag().equals(etag(item))) return false; // our own change coming back
        Read read = cancelled ? null : read(item, account);
        if (read != null && isBusy(item) && same(read, link)) {
            // A note, a colour or a reminder of theirs: nothing that concerns the agenda.
            jdbc.update("UPDATE google_calendar_links SET etag = ? WHERE user_id = ? AND google_event_id = ?", etag(item), account.userId(), googleId);
            return false;
        }
        Item current = event(account, link);
        boolean follows = link.kind() == Kind.GOOGLE || (link.kind() == Kind.EVENT && current != null && current.own());
        if (!follows) {
            // The agenda is right: send it again.
            if (cancelled) unlink(account, link);
            else jdbc.update("UPDATE google_calendar_links SET title_sig = NULL, etag = ? WHERE user_id = ? AND kind = ? AND entity_id = ?",
                    etag(item), account.userId(), link.kind().name(), link.entityId());
            return false;
        }
        if (read == null || (link.kind() == Kind.GOOGLE && !isBusy(item))) {
            unlink(account, link);
            return jdbc.update("DELETE FROM calendar_events WHERE id = ? AND practice_id = ?", link.entityId(), account.practiceId()) > 0;
        }
        if (current == null || differs(current, link)) return false; // changed here too and not sent yet: that one goes out next
        jdbc.update("UPDATE calendar_events SET title = ?, starts_at = ?, ends_at = ? WHERE id = ? AND practice_id = ?",
                read.title(), ts(read.start()), ts(read.end()), link.entityId(), account.practiceId());
        save(account, link.kind(), link.entityId(), googleId, etag(item), read.title(), read.start(), read.end());
        return true;
    }

    /** An event this server created and whose answer was lost on the way back: it is linked instead of written twice. */
    private void adopt(Account account, String googleId, JsonNode ours, boolean cancelled) {
        if (cancelled || !account.userId().toString().equals(ours.path("vocaldentUser").asText())) return;
        try {
            Kind kind = Kind.valueOf(ours.path("vocaldentKind").asText());
            if (kind == Kind.GOOGLE) return;
            jdbc.update("""
                    INSERT INTO google_calendar_links (user_id, practice_id, kind, entity_id, google_event_id) VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """, account.userId(), account.practiceId(), kind.name(), UUID.fromString(ours.path("vocaldentId").asText()), googleId);
        } catch (IllegalArgumentException ignored) {
            // A copy made by hand, or not ours after all.
        }
    }

    /** After a full read: Google events in the agenda that Google no longer has. */
    private boolean dropUnseen(Account account, Set<String> seen, Instant from, Instant until) {
        boolean changed = false;
        for (Link link : links(account, "AND kind = 'GOOGLE' AND NOT delete_requested AND ends_at > ? AND starts_at < ?", ts(from), ts(until))) {
            if (seen.contains(link.googleId())) continue;
            changed |= Boolean.TRUE.equals(tx.execute(s -> {
                unlink(account, link);
                return jdbc.update("DELETE FROM calendar_events WHERE id = ? AND google_user_id = ?", link.entityId(), account.userId()) > 0;
            }));
        }
        return changed;
    }

    /** Whether the event takes the person's time: not marked "free", not declined, not a birthday or a place of work. */
    private static boolean isBusy(JsonNode item) {
        String type = item.path("eventType").asText("default");
        if (type.equals("workingLocation") || type.equals("birthday") || "transparent".equals(item.path("transparency").asText())) return false;
        for (JsonNode a : item.path("attendees")) {
            if (a.path("self").asBoolean(false) && "declined".equals(a.path("responseStatus").asText())) return false;
        }
        return true;
    }

    private static Read read(JsonNode item, Account account) {
        try {
            Instant start = moment(item.path("start"), account.zone());
            Instant end = moment(item.path("end"), account.zone());
            if (start == null || end == null || !start.isBefore(end)) return null;
            String title = item.path("summary").asText("").strip();
            return new Read(title.isEmpty() ? BUSY : title.length() > 200 ? title.substring(0, 200) : title, start, end);
        } catch (DateTimeException e) {
            return null;
        }
    }

    /** A whole day in Google has no clock: it is the clinic's day. */
    private static Instant moment(JsonNode at, ZoneId zone) {
        if (at.hasNonNull("date")) return LocalDate.parse(at.get("date").asText()).atStartOfDay(zone).toInstant();
        return at.hasNonNull("dateTime") ? OffsetDateTime.parse(at.get("dateTime").asText()).toInstant() : null;
    }

    // ── To Google ──

    /** @return whether Google refused a record */
    private boolean push(Account account) {
        int refused = 0;
        ReentrantLock lock = locks.get(account.userId());
        List<Item> items = wanted(account);
        Map<String, Link> links = new LinkedHashMap<>();
        for (Link link : links(account, "")) links.put(link.kind() + ":" + link.entityId(), link);

        for (Item item : items) {
            Link link = links.get(item.kind() + ":" + item.id());
            if (link != null && !differs(item, link)) continue;
            if (refused >= MAX_REFUSALS) return true;
            // Someone is unlinking or changing the options, or a newer change is waiting: the rest is sent after that.
            if (lock != null && lock.hasQueuedThreads()) return refused > 0;
            if (!send(account, item, link)) refused++;
        }
        for (Link link : leaving(account)) {
            if (!takeOut(account, link)) refused++;
        }
        return refused > 0;
    }

    /** What this agenda should show in Google from yesterday on. */
    private List<Item> wanted(Account account) {
        Timestamp from = ts(Instant.now().minus(PAST));
        List<Item> items = new ArrayList<>(jdbc.query("""
                SELECT a.id, a.date_time, a.duration_minutes, p.first_name, p.last_name
                FROM appointments a JOIN patients p ON p.id = a.patient_id
                WHERE a.practice_id = ? AND (?::uuid IS NULL OR a.practitioner_id = ?) AND a.status NOT IN ('CANCELLED', 'NO_SHOW')
                  AND a.date_time >= ? ORDER BY a.date_time
                """, (rs, i) -> {
            Instant start = rs.getTimestamp("date_time").toInstant();
            return new Item(Kind.APPOINTMENT, rs.getObject("id", UUID.class), visitTitle(account, rs.getString("first_name"), rs.getString("last_name")),
                    start, start.plus(Duration.ofMinutes(rs.getInt("duration_minutes"))), false);
        }, account.practiceId(), account.practitionerId(), account.practitionerId(), from));
        items.addAll(jdbc.query("""
                SELECT e.id, e.title, e.starts_at, e.ends_at, e.practitioner_id, e.google_user_id FROM calendar_events e
                WHERE e.practice_id = ? AND e.ends_at >= ?
                  AND (e.google_user_id = ?
                       OR (e.google_user_id IS NULL AND (?::uuid IS NULL OR e.practitioner_id = ? OR (e.practitioner_id IS NULL AND e.chair_id IS NULL))))
                ORDER BY e.starts_at
                """, (rs, i) -> item(rs, account), account.practiceId(), from, account.userId(), account.practitionerId(), account.practitionerId()));
        return items;
    }

    private static Item item(ResultSet rs, Account account) throws SQLException {
        boolean fromGoogle = rs.getObject("google_user_id") != null;
        return new Item(fromGoogle ? Kind.GOOGLE : Kind.EVENT, rs.getObject("id", UUID.class), rs.getString("title"),
                rs.getTimestamp("starts_at").toInstant(), rs.getTimestamp("ends_at").toInstant(),
                fromGoogle || (!account.wholeClinic() && account.practitionerId().equals(rs.getObject("practitioner_id", UUID.class))));
    }

    /** The calendar event a link stands for; null for an appointment, or when it is gone. */
    private Item event(Account account, Link link) {
        return link.kind() == Kind.APPOINTMENT ? null : jdbc.query("""
                SELECT id, title, starts_at, ends_at, practitioner_id, google_user_id FROM calendar_events WHERE id = ? AND practice_id = ?
                """, (rs, i) -> item(rs, account), link.entityId(), account.practiceId()).stream().findFirst().orElse(null);
    }

    static String visitTitle(boolean showNames, String firstName, String lastName) {
        String first = firstName == null ? "" : firstName.strip();
        String last = lastName == null ? "" : lastName.strip();
        String who = showNames ? (first + " " + last).strip() : (initial(first) + " " + initial(last)).strip();
        return who.isEmpty() ? "Patient" : "Patient : " + who;
    }

    private static String visitTitle(Account account, String firstName, String lastName) {
        return visitTitle(account.showNames(), firstName, lastName);
    }

    private static String initial(String name) {
        return name.isEmpty() ? "" : new String(Character.toChars(Character.toUpperCase(name.codePointAt(0)))) + ".";
    }

    /** Records whose copy no longer belongs in this calendar: gone, cancelled, or another practitioner's now. */
    private List<Link> leaving(Account account) {
        List<Link> out = new ArrayList<>(links(account, """
                AND kind = 'APPOINTMENT' AND NOT EXISTS (SELECT 1 FROM appointments a WHERE a.id = entity_id AND a.practice_id = google_calendar_links.practice_id
                    AND a.status NOT IN ('CANCELLED', 'NO_SHOW') AND (?::uuid IS NULL OR a.practitioner_id = ?))
                """, account.practitionerId(), account.practitionerId()));
        out.addAll(links(account, """
                AND kind = 'EVENT' AND NOT EXISTS (SELECT 1 FROM calendar_events e WHERE e.id = entity_id AND e.practice_id = google_calendar_links.practice_id
                    AND (?::uuid IS NULL OR e.practitioner_id = ? OR (e.practitioner_id IS NULL AND e.chair_id IS NULL)))
                """, account.practitionerId(), account.practitionerId()));
        out.addAll(links(account, "AND kind = 'GOOGLE' AND delete_requested"));
        // Removed some other way (the clinic's data was reset): it is not ours to delete from the person's calendar.
        jdbc.update("""
                DELETE FROM google_calendar_links l WHERE l.user_id = ? AND l.kind = 'GOOGLE' AND NOT l.delete_requested
                  AND NOT EXISTS (SELECT 1 FROM calendar_events e WHERE e.id = l.entity_id)
                """, account.userId());
        return out;
    }

    /** @return false when Google refused it for good; a passing trouble is thrown, and ends this sync */
    private boolean send(Account account, Item item, Link link) {
        String token = accessToken(account);
        try {
            JsonNode saved;
            if (link == null) {
                saved = google.insert(token, account.calendarId(), body(account, item, null));
            } else {
                try {
                    saved = google.patch(token, account.calendarId(), link.googleId(), body(account, item, link));
                } catch (GoogleException e) {
                    if (!e.gone()) throw e;
                    unlink(account, link);
                    if (item.own()) {
                        // Deleted in Google meanwhile, and the next read would have said so.
                        if (jdbc.update("DELETE FROM calendar_events WHERE id = ? AND practice_id = ?", item.id(), account.practiceId()) > 0) {
                            liveEvents.publish(account.practiceId(), "agenda-config", null);
                        }
                        return true;
                    }
                    saved = google.insert(token, account.calendarId(), body(account, item, null));
                }
            }
            save(account, item.kind(), item.id(), saved.path("id").asText(link == null ? null : link.googleId()), etag(saved), item.title(), item.start(), item.end());
            return true;
        } catch (GoogleException e) {
            if (e.passing()) throw e;
            log.warn("{} {} refused by Google for user {} ({}): {}", item.kind(), item.id(), account.userId(), e.status(), e.getMessage());
            if (item.kind() == Kind.GOOGLE) return restore(account, link, token);
            return false;
        }
    }

    /** Someone else's meeting cannot be moved from the person's own calendar: the agenda goes back to what Google says. */
    private boolean restore(Account account, Link link, String token) {
        JsonNode item = google.get(token, account.calendarId(), link.googleId());
        Read read = read(item, account);
        if (read == null) return false;
        tx.executeWithoutResult(s -> {
            jdbc.update("UPDATE calendar_events SET title = ?, starts_at = ?, ends_at = ? WHERE id = ? AND practice_id = ?",
                    read.title(), ts(read.start()), ts(read.end()), link.entityId(), account.practiceId());
            save(account, Kind.GOOGLE, link.entityId(), link.googleId(), etag(item), read.title(), read.start(), read.end());
        });
        liveEvents.publish(account.practiceId(), "agenda-config", null);
        return true;
    }

    private boolean takeOut(Account account, Link link) {
        try {
            google.delete(accessToken(account), account.calendarId(), link.googleId());
        } catch (GoogleException e) {
            if (e.passing()) throw e;
            if (!e.gone()) {
                log.warn("{} {} not taken out of Google for user {} ({}): {}", link.kind(), link.entityId(), account.userId(), e.status(), e.getMessage());
                return false;
            }
        }
        unlink(account, link);
        return true;
    }

    /** The event in Google's shape. For one written in Google, only what was changed here, so nothing of theirs is lost. */
    private Map<String, Object> body(Account account, Item item, Link link) {
        Map<String, Object> body = new LinkedHashMap<>();
        boolean theirs = item.kind() == Kind.GOOGLE;
        if (!theirs || !cipher.sign(item.title()).equals(link.titleSig())) body.put("summary", item.title());
        if (!theirs || !item.start().equals(link.start()) || !item.end().equals(link.end())) {
            boolean days = isMidnight(item.start(), account.zone()) && isMidnight(item.end(), account.zone());
            body.put("start", moment(item.start(), account.zone(), days, link != null));
            body.put("end", moment(item.end(), account.zone(), days, link != null));
        }
        if (theirs) return body;
        // In a calendar shared with others, they see "busy" and not the patient.
        if (item.kind() == Kind.APPOINTMENT) body.put("visibility", "private");
        if (link == null) {
            body.put("description", "Vocaldent : " + properties.getFrontendUrl() + "/schedule");
            body.put("reminders", Map.of("useDefault", false));
            body.put("extendedProperties", Map.of("private", Map.of("vocaldentKind", item.kind().name(), "vocaldentId", item.id().toString(),
                    "vocaldentUser", account.userId().toString())));
        }
        return body;
    }

    private static Map<String, Object> moment(Instant at, ZoneId zone, boolean day, boolean change) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (day) {
            out.put("date", at.atZone(zone).toLocalDate().toString());
        } else {
            out.put("dateTime", at.toString());
            out.put("timeZone", zone.getId());
        }
        // Google refuses an event that has both, and a change keeps what it does not mention.
        if (change) out.put(day ? "dateTime" : "date", null);
        return out;
    }

    private static boolean isMidnight(Instant at, ZoneId zone) {
        return at.atZone(zone).toLocalTime().equals(LocalTime.MIDNIGHT);
    }

    private boolean same(Read read, Link link) {
        return cipher.sign(read.title()).equals(link.titleSig()) && read.start().equals(link.start()) && read.end().equals(link.end());
    }

    private boolean differs(Item item, Link link) {
        return !cipher.sign(item.title()).equals(link.titleSig()) || !item.start().equals(link.start()) || !item.end().equals(link.end());
    }

    // ── Token and rows ──

    private String accessToken(Account account) {
        Access cached = accessTokens.get(account.userId());
        if (cached != null && cached.expiresAt().isAfter(Instant.now().plusSeconds(60))) return cached.token();
        try {
            GoogleCalendarClient.Tokens tokens = google.refresh(cipher.decrypt(account.refreshTokenEnc()));
            accessTokens.put(account.userId(), new Access(tokens.accessToken(), Instant.now().plusSeconds(tokens.expiresIn())));
            return tokens.accessToken();
        } catch (GoogleException e) {
            if ("invalid_grant".equals(e.code())) {
                // Taken back in the Google account, or the password changed: only the person can give it again.
                jdbc.update("UPDATE google_calendar_accounts SET status = 'NEEDS_RECONNECT', updated_at = now() WHERE user_id = ?", account.userId());
                accessTokens.remove(account.userId());
            }
            throw e;
        }
    }

    private Account account(UUID userId) {
        record Row(UUID practice, UUID practitioner, String calendar, String token, boolean names, String sync, Instant full) {
        }
        return jdbc.query("""
                SELECT a.* FROM google_calendar_accounts a JOIN users u ON u.id = a.user_id AND u.active
                WHERE a.user_id = ? AND a.status = 'CONNECTED' AND a.refresh_token_enc IS NOT NULL
                """, (rs, i) -> new Row(rs.getObject("practice_id", UUID.class), rs.getObject("practitioner_id", UUID.class),
                rs.getString("calendar_id"), rs.getString("refresh_token_enc"), rs.getBoolean("show_patient_names"), rs.getString("sync_token"),
                rs.getTimestamp("full_read_at") == null ? null : rs.getTimestamp("full_read_at").toInstant()), userId).stream().findFirst()
                .map(r -> new Account(userId, r.practice(), r.practitioner(), r.calendar(), r.token(), r.names(), r.sync(), r.full(), zones.of(r.practice())))
                .orElse(null);
    }

    private List<Link> links(Account account, String more, Object... args) {
        List<Object> all = new ArrayList<>();
        all.add(account.userId());
        all.addAll(java.util.Arrays.asList(args));
        return jdbc.query("SELECT * FROM google_calendar_links WHERE user_id = ? " + more, (rs, i) -> new Link(Kind.valueOf(rs.getString("kind")),
                rs.getObject("entity_id", UUID.class), rs.getString("google_event_id"), rs.getString("etag"), rs.getString("title_sig"),
                rs.getTimestamp("starts_at") == null ? null : rs.getTimestamp("starts_at").toInstant(),
                rs.getTimestamp("ends_at") == null ? null : rs.getTimestamp("ends_at").toInstant(),
                rs.getBoolean("delete_requested")), all.toArray());
    }

    private Link link(Account account, String googleId) {
        return links(account, "AND google_event_id = ?", googleId).stream().findFirst().orElse(null);
    }

    private void save(Account account, Kind kind, UUID entityId, String googleId, String etag, String title, Instant start, Instant end) {
        jdbc.update("""
                INSERT INTO google_calendar_links (user_id, practice_id, kind, entity_id, google_event_id, etag, title_sig, starts_at, ends_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, kind, entity_id) DO UPDATE SET google_event_id = EXCLUDED.google_event_id, etag = EXCLUDED.etag,
                    title_sig = EXCLUDED.title_sig, starts_at = EXCLUDED.starts_at, ends_at = EXCLUDED.ends_at
                """, account.userId(), account.practiceId(), kind.name(), entityId, Objects.requireNonNull(googleId), etag, cipher.sign(title), ts(start), ts(end));
    }

    private void unlink(Account account, Link link) {
        jdbc.update("DELETE FROM google_calendar_links WHERE user_id = ? AND kind = ? AND entity_id = ?", account.userId(), link.kind().name(), link.entityId());
    }

    private static String etag(JsonNode item) {
        return item.path("etag").asText(null);
    }

    private static Timestamp ts(Instant at) {
        return Timestamp.from(at);
    }
}
