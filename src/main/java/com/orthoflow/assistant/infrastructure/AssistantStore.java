package com.orthoflow.assistant.infrastructure;

import io.swagger.v3.oas.annotations.media.Schema;
import com.orthoflow.assistant.application.AssistantProperties;
import com.orthoflow.assistant.application.Autonomy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The assistant's settings per clinic, its usage log and its conversations. Plain JDBC, so every
 * query names the clinic itself (the tenant filter only covers entities). Months are UTC.
 */
@Repository
public class AssistantStore {

    private final JdbcTemplate jdbc;
    private final AssistantProperties props;

    public AssistantStore(JdbcTemplate jdbc, AssistantProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    public record Settings(boolean enabled, BigDecimal monthlyBudgetUsd, Set<UUID> userIds, Autonomy autonomy) {
    }

    public record Usage(UUID userId, String kind, String model, int inputTokens, int cachedInputTokens,
                        int outputTokens, BigDecimal costUsd) {
    }

    /** A member of the clinic, whether they may use the assistant, and what they used this month. */
    @Schema(name = "AssistantMember")
    public record Member(UUID id, String name, String role, boolean allowed, long calls, BigDecimal costUsd) {
    }

    public Settings settings(UUID practiceId) {
        Set<UUID> users = new HashSet<>(jdbc.queryForList(
                "SELECT user_id FROM assistant_users WHERE practice_id = ?", UUID.class, practiceId));
        List<Settings> rows = jdbc.query("SELECT enabled, monthly_budget_usd, hands_free_autonomy FROM assistant_settings WHERE practice_id = ?",
                (rs, i) -> new Settings(rs.getBoolean(1), rs.getBigDecimal(2), users, Autonomy.valueOf(rs.getString(3))), practiceId);
        return rows.isEmpty() ? new Settings(false, props.getDefaultMonthlyBudgetUsd(), users, Autonomy.STANDARD) : rows.get(0);
    }

    /** People of another clinic in {@code userIds} are ignored. */
    @Transactional
    public void save(UUID practiceId, Settings settings, UUID by) {
        jdbc.update("""
                INSERT INTO assistant_settings (practice_id, enabled, monthly_budget_usd, hands_free_autonomy, updated_at, updated_by)
                VALUES (?, ?, ?, ?, NOW(), ?)
                ON CONFLICT (practice_id) DO UPDATE SET enabled = EXCLUDED.enabled,
                    monthly_budget_usd = EXCLUDED.monthly_budget_usd,
                    hands_free_autonomy = EXCLUDED.hands_free_autonomy, updated_at = NOW(), updated_by = EXCLUDED.updated_by
                """, practiceId, settings.enabled(), settings.monthlyBudgetUsd(), settings.autonomy().name(), by);
        jdbc.update("DELETE FROM assistant_users WHERE practice_id = ?", practiceId);
        for (UUID user : settings.userIds()) {
            jdbc.update("INSERT INTO assistant_users (practice_id, user_id) SELECT practice_id, id FROM users WHERE id = ? AND practice_id = ?",
                    user, practiceId);
        }
    }

    public List<Member> members(UUID practiceId) {
        return jdbc.query("""
                SELECT u.id, TRIM(CONCAT(u.first_name, ' ', u.last_name)), u.role, a.user_id IS NOT NULL,
                       COALESCE(m.calls, 0), COALESCE(m.cost, 0)
                FROM users u
                LEFT JOIN assistant_users a ON a.user_id = u.id AND a.practice_id = u.practice_id
                LEFT JOIN (SELECT user_id, COUNT(*) AS calls, SUM(cost_usd) AS cost FROM assistant_usage
                           WHERE practice_id = ? AND created_at >= ? GROUP BY user_id) m ON m.user_id = u.id
                WHERE u.practice_id = ? AND u.active
                ORDER BY 2
                """, (rs, i) -> new Member(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBoolean(4),
                rs.getLong(5), rs.getBigDecimal(6)), practiceId, monthStart(), practiceId);
    }

    public void record(UUID practiceId, Usage usage) {
        jdbc.update("""
                INSERT INTO assistant_usage (practice_id, user_id, kind, model, input_tokens, cached_input_tokens, output_tokens, cost_usd)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, practiceId, usage.userId(), usage.kind(), usage.model(), usage.inputTokens(), usage.cachedInputTokens(),
                usage.outputTokens(), usage.costUsd());
    }

    public BigDecimal spentThisMonth(UUID practiceId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(cost_usd), 0) FROM assistant_usage WHERE practice_id = ? AND created_at >= ?",
                BigDecimal.class, practiceId, monthStart());
    }

    // ── Conversations ──

    public record SavedConversation(UUID id, UUID practiceId, UUID userId, String messages, String state, Instant lastUsed) {
    }

    public void saveConversation(SavedConversation c) {
        jdbc.update("""
                INSERT INTO assistant_conversations (id, practice_id, user_id, messages, state, last_used) VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (id) DO UPDATE SET messages = EXCLUDED.messages, state = EXCLUDED.state, last_used = EXCLUDED.last_used
                """, c.id(), c.practiceId(), c.userId(), c.messages(), c.state(), Timestamp.from(c.lastUsed()));
    }

    /** Only for its own user, in the same clinic. */
    public SavedConversation loadConversation(UUID id, UUID practiceId, UUID userId) {
        List<SavedConversation> rows = jdbc.query("""
                SELECT id, practice_id, user_id, messages, state, last_used FROM assistant_conversations
                WHERE id = ? AND practice_id = ? AND user_id = ?
                """, (rs, i) -> new SavedConversation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant()), id, practiceId, userId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void deleteConversation(UUID id, UUID practiceId, UUID userId) {
        jdbc.update("DELETE FROM assistant_conversations WHERE id = ? AND practice_id = ? AND user_id = ?", id, practiceId, userId);
    }

    public void deleteConversationsIdleSince(Instant before) {
        jdbc.update("DELETE FROM assistant_conversations WHERE last_used < ?", Timestamp.from(before));
    }

    // ── Attached files ──

    public record Upload(UUID id, UUID practiceId) {
    }

    /** Files attached in the chat box before {@code before}: they were only there to be read, or were copied to where they belong. */
    public List<Upload> uploadsBefore(Instant before) {
        return jdbc.query("SELECT id, practice_id FROM files WHERE owner_type = 'ASSISTANT_UPLOAD' AND deleted_at IS NULL AND created_at < ?",
                (rs, i) -> new Upload(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)), Timestamp.from(before));
    }

    public boolean isUploadOf(UUID fileId, UUID practiceId, UUID userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM files WHERE id = ? AND practice_id = ? AND owner_type = 'ASSISTANT_UPLOAD'
                    AND owner_id = ? AND deleted_at IS NULL)
                """, Boolean.class, fileId, practiceId, userId));
    }

    public record FileText(String text, int pages, boolean cut) {
    }

    public FileText fileText(UUID fileId, UUID practiceId) {
        List<FileText> rows = jdbc.query("SELECT text, pages, cut FROM assistant_file_text WHERE file_id = ? AND practice_id = ?",
                (rs, i) -> new FileText(rs.getString(1), rs.getInt(2), rs.getBoolean(3)), fileId, practiceId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void saveFileText(UUID fileId, UUID practiceId, FileText text, String model) {
        jdbc.update("""
                INSERT INTO assistant_file_text (file_id, practice_id, text, pages, cut, model) VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (file_id) DO UPDATE SET text = EXCLUDED.text, pages = EXCLUDED.pages, cut = EXCLUDED.cut,
                    model = EXCLUDED.model, created_at = NOW()
                """, fileId, practiceId, text.text(), text.pages(), text.cut(), model);
    }

    /** Transcriptions are a short-lived cache: they must not outlive the documents they came from. */
    public void deleteFileTextsBefore(Instant before) {
        jdbc.update("DELETE FROM assistant_file_text WHERE created_at < ?", Timestamp.from(before));
    }

    private static Timestamp monthStart() {
        return Timestamp.from(YearMonth.now(ZoneOffset.UTC).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC));
    }
}
