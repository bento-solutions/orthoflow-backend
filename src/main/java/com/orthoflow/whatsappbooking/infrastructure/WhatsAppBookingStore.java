package com.orthoflow.whatsappbooking.infrastructure;

import com.orthoflow.messaging.application.port.OwnMessageListener.OwnMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The staff's messages waiting to be handled, and the appointments they asked for. Plain JDBC: every query names the clinic itself. */
@Repository
@RequiredArgsConstructor
public class WhatsAppBookingStore {

    /** What a message sent about a request points at, so that quoting it says which request is meant. */
    public static final String RELATED_TYPE = "WHATSAPP_BOOKING";

    private final JdbcTemplate jdbc;

    public enum Status { ASKING, PROPOSED, BOOKED, CLOSED }

    public enum Question { PATIENT, PRACTITIONER, TIME }

    public record Incoming(UUID practiceId, String wamid, boolean answer, String body, String quotedWamid, String replyTo, OffsetDateTime sentAt) {
    }

    /** @param starts the moments it may mean; one once it is settled */
    public record Request(UUID id, UUID practiceId, Status status, int number, Question question, List<String> options, String message,
                          String replyTo, String heardName, List<OffsetDateTime> starts, String reason, UUID patientId, UUID practitionerId,
                          UUID appointmentTypeId, OffsetDateTime expiresAt) {

        public Request asking(Question q, List<String> answers) {
            return with(Status.ASKING, q, answers, starts, patientId, practitionerId);
        }

        public Request status(Status next) {
            return with(next, null, List.of(), starts, patientId, practitionerId);
        }

        public Request patient(UUID id) {
            return with(status, question, options, starts, id, practitionerId);
        }

        public Request practitioner(UUID id) {
            return with(status, question, options, starts, patientId, id);
        }

        public Request at(OffsetDateTime start) {
            return with(status, question, options, List.of(start), patientId, practitionerId);
        }

        private Request with(Status st, Question q, List<String> opts, List<OffsetDateTime> s, UUID patient, UUID practitioner) {
            return new Request(id, practiceId, st, number, q, opts, message, replyTo, heardName, s, reason, patient, practitioner,
                    appointmentTypeId, expiresAt);
        }
    }

    // ── Setting ──

    public boolean enabled(UUID practiceId) {
        return !jdbc.queryForList("SELECT 1 FROM messaging_settings WHERE practice_id = ? AND whatsapp_booking", Integer.class, practiceId).isEmpty();
    }

    @Transactional
    public void enable(UUID practiceId, boolean on) {
        jdbc.update("""
                INSERT INTO messaging_settings (practice_id, whatsapp_booking) VALUES (?, ?)
                ON CONFLICT (practice_id) DO UPDATE SET whatsapp_booking = EXCLUDED.whatsapp_booking, updated_at = now()
                """, practiceId, on);
    }

    // ── Messages ──

    /** False when the message is known already. */
    public boolean keep(UUID practiceId, OwnMessage m, boolean answer) {
        return jdbc.update("""
                INSERT INTO whatsapp_booking_inbox (practice_id, wamid, kind, body, quoted_wamid, reply_to, sent_at)
                VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                """, practiceId, m.wamid(), answer ? "ANSWER" : "REQUEST", m.body(), m.quotedWamid(), m.phoneDigits(), m.sentAt()) == 1;
    }

    /**
     * The next message to handle, oldest first, taken by this caller alone. One whose handling was cut
     * short (a restart) is offered again after {@code retryMinutes}.
     */
    @Transactional
    public Optional<Incoming> claim(int retryMinutes) {
        return jdbc.query("""
                UPDATE whatsapp_booking_inbox SET claimed_at = now() WHERE (practice_id, wamid) = (
                    SELECT practice_id, wamid FROM whatsapp_booking_inbox
                    WHERE done_at IS NULL AND (claimed_at IS NULL OR claimed_at < now() - make_interval(mins => ?))
                    ORDER BY received_at, sent_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING practice_id, wamid, kind, body, quoted_wamid, reply_to, sent_at
                """, (rs, i) -> new Incoming(rs.getObject(1, UUID.class), rs.getString(2), "ANSWER".equals(rs.getString(3)), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getObject(7, OffsetDateTime.class)), retryMinutes).stream().findFirst();
    }

    /** Handled: only the key stays, so that a second delivery is recognised. False when it was already handled. */
    public boolean done(Incoming m) {
        return jdbc.update("UPDATE whatsapp_booking_inbox SET done_at = now(), body = NULL WHERE practice_id = ? AND wamid = ? AND done_at IS NULL",
                m.practiceId(), m.wamid()) == 1;
    }

    public int requestsSince(UUID practiceId, OffsetDateTime since) {
        return jdbc.queryForObject("SELECT count(*) FROM whatsapp_booking_inbox WHERE practice_id = ? AND kind = 'REQUEST' AND received_at >= ?",
                Integer.class, practiceId, since);
    }

    // ── Requests ──

    private static final String COLUMNS = "id, practice_id, status, number, question, options, message, reply_to, heard_name, starts, reason, "
            + "patient_id, practitioner_id, appointment_type_id, expires_at";

    private static final RowMapper<Request> REQUEST = (rs, i) -> new Request(rs.getObject("id", UUID.class), rs.getObject("practice_id", UUID.class),
            Status.valueOf(rs.getString("status")), rs.getInt("number"),
            rs.getString("question") == null ? null : Question.valueOf(rs.getString("question")), lines(rs.getString("options")),
            rs.getString("message"), rs.getString("reply_to"), rs.getString("heard_name"),
            lines(rs.getString("starts")).stream().map(OffsetDateTime::parse).toList(), rs.getString("reason"),
            rs.getObject("patient_id", UUID.class), rs.getObject("practitioner_id", UUID.class),
            rs.getObject("appointment_type_id", UUID.class), rs.getObject("expires_at", OffsetDateTime.class));

    /** Those that still wait for an answer, in the order of their numbers. */
    public List<Request> open(UUID practiceId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM whatsapp_booking_requests WHERE practice_id = ? AND status IN ('ASKING', 'PROPOSED') "
                + "AND expires_at > now() ORDER BY number", REQUEST, practiceId);
    }

    /** Still waiting, and held until the end of the transaction so that two answers cannot both act on it. */
    public Optional<Request> lockOpen(UUID practiceId, UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM whatsapp_booking_requests WHERE practice_id = ? AND id = ? "
                + "AND status IN ('ASKING', 'PROPOSED') AND expires_at > now() FOR UPDATE", REQUEST, practiceId, id).stream().findFirst();
    }

    /** Whether the newest request ran out of time without an answer. */
    public boolean lastExpired(UUID practiceId) {
        return jdbc.queryForList("SELECT status IN ('ASKING', 'PROPOSED') AND expires_at <= now() FROM whatsapp_booking_requests "
                + "WHERE practice_id = ? ORDER BY created_at DESC LIMIT 1", Boolean.class, practiceId).stream().findFirst().orElse(false);
    }

    /** Whether an answer could be about something: a request was made since. */
    public boolean anySince(UUID practiceId, OffsetDateTime since) {
        return !jdbc.queryForList("""
                SELECT 1 WHERE EXISTS (SELECT 1 FROM whatsapp_booking_requests WHERE practice_id = ? AND created_at >= ?)
                    OR EXISTS (SELECT 1 FROM whatsapp_booking_inbox WHERE practice_id = ? AND kind = 'REQUEST' AND done_at IS NULL)
                """, Integer.class, practiceId, since, practiceId).isEmpty();
    }

    /** Whether the last thing written about the request had left for the phone by then: what nobody could read yet cannot be agreed to. */
    public boolean toldBy(Request r, OffsetDateTime when) {
        return jdbc.queryForList("SELECT sent_at IS NOT NULL AND sent_at <= ? FROM message_outbox WHERE practice_id = ? AND related_type = ? "
                + "AND related_id = ? ORDER BY created_at DESC LIMIT 1", Boolean.class, when, r.practiceId(), RELATED_TYPE, r.id())
                .stream().findFirst().orElse(false);
    }

    /** The request a message of ours was about. */
    public Optional<UUID> quoted(UUID practiceId, String wamid) {
        return wamid == null ? Optional.empty() : jdbc.queryForList("SELECT related_id FROM message_outbox WHERE practice_id = ? "
                + "AND provider_message_id = ? AND related_type = '" + RELATED_TYPE + "' AND related_id IS NOT NULL", UUID.class, practiceId, wamid).stream().findFirst();
    }

    public void insert(Request r) {
        jdbc.update("INSERT INTO whatsapp_booking_requests (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                r.id(), r.practiceId(), r.status().name(), r.number(), r.question() == null ? null : r.question().name(), String.join("\n", r.options()),
                r.message(), r.replyTo(), r.heardName(), starts(r), r.reason(), r.patientId(), r.practitionerId(), r.appointmentTypeId(), r.expiresAt());
    }

    public void update(Request r, OffsetDateTime expiresAt) {
        jdbc.update("""
                UPDATE whatsapp_booking_requests SET status = ?, question = ?, options = ?, starts = ?, patient_id = ?, practitioner_id = ?, expires_at = ?
                WHERE id = ? AND practice_id = ?
                """, r.status().name(), r.question() == null ? null : r.question().name(), String.join("\n", r.options()), starts(r),
                r.patientId(), r.practitionerId(), expiresAt, r.id(), r.practiceId());
    }

    public void booked(Request r, UUID appointmentId) {
        jdbc.update("UPDATE whatsapp_booking_requests SET status = 'BOOKED', appointment_id = ? WHERE id = ? AND practice_id = ?",
                appointmentId, r.id(), r.practiceId());
    }

    /** Requests, their messages and what was answered: they name patients, and the appointment keeps what matters. */
    @Transactional
    public void deleteBefore(OffsetDateTime before) {
        jdbc.update("DELETE FROM message_outbox WHERE related_type = ? AND created_at < ?", RELATED_TYPE, before);
        jdbc.update("DELETE FROM whatsapp_booking_requests WHERE created_at < ?", before);
        jdbc.update("DELETE FROM whatsapp_booking_inbox WHERE received_at < ?", before);
    }

    private static String starts(Request r) {
        return String.join("\n", r.starts().stream().map(OffsetDateTime::toString).toList());
    }

    private static List<String> lines(String s) {
        return s == null || s.isEmpty() ? List.of() : new ArrayList<>(Arrays.asList(s.split("\n")));
    }
}
