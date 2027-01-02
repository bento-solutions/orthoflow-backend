package com.orthoflow.billing.infrastructure.adapter.query;

import com.orthoflow.billing.application.dto.InvoiceRegisterTotals;
import com.orthoflow.billing.application.dto.InvoiceRegisterTotals.OverdueInvoice;
import com.orthoflow.billing.domain.model.InvoiceMoneyState;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The invoice register as a read model: search, state and totals over every invoice of the clinic.
 *
 * <p>The screen used to add up and search the page it had been sent, which was the newest 200
 * invoices, so a busy clinic read a total that left the older ones out (UX audit C1).
 */
@Component
@RequiredArgsConstructor
public class InvoiceRegisterQuery {

    /** One row per invoice with what was paid, what is owed and the state it reads as. */
    private static final String REGISTER = """
            WITH register AS (
              SELECT b.*,
                     CASE WHEN b.status = 'CANCELLED' THEN 'CANCELLED'
                          WHEN b.status = 'DRAFT' THEN 'DRAFT'
                          WHEN b.status = 'PAID' OR b.balance <= 0 THEN 'PAID'
                          WHEN b.due_date < :today THEN 'OVERDUE'
                          ELSE 'PENDING' END AS state
              FROM (
                SELECT i.id, i.status, i.invoice_number, i.issue_date, i.due_date, i.created_at,
                       COALESCE(i.total, 0) AS total, COALESCE(x.paid, 0) AS paid,
                       COALESCE(i.total, 0) - COALESCE(x.paid, 0) AS balance,
                       btrim(COALESCE(p.first_name, '') || ' ' || COALESCE(p.last_name, '')) AS patient_name,
                       btrim(COALESCE(p.last_name, '') || ' ' || COALESCE(p.first_name, '')) AS patient_name_last_first
                FROM invoices i
                LEFT JOIN patients p ON p.id = i.patient_id
                LEFT JOIN (SELECT invoice_id, sum(amount) AS paid FROM payments GROUP BY invoice_id) x ON x.invoice_id = i.id
                WHERE i.practice_id = :practice
              ) b
            )
            """;

    private final NamedParameterJdbcTemplate jdbc;

    /** The ids of one page, newest first. {@code state} and {@code search} may be null. */
    public Page<UUID> search(UUID practiceId, String search, InvoiceMoneyState state, LocalDate today, Pageable pageable) {
        MapSqlParameterSource params = params(practiceId, today);
        StringBuilder where = new StringBuilder(" WHERE TRUE");
        if (state != null) {
            where.append(" AND state = :state");
            params.addValue("state", state.name());
        }
        if (search != null && !search.isBlank()) {
            where.append("""
                     AND (lower(invoice_number) LIKE :like ESCAPE '\\'
                          OR lower(patient_name) LIKE :like ESCAPE '\\'
                          OR lower(patient_name_last_first) LIKE :like ESCAPE '\\')
                    """);
            // The user's % and _ are literal characters, not wildcards.
            params.addValue("like", "%" + search.trim().toLowerCase()
                    .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        Long total = jdbc.queryForObject(REGISTER + "SELECT count(*) FROM register" + where, params, Long.class);
        params.addValue("limit", pageable.getPageSize()).addValue("offset", pageable.getOffset());
        List<UUID> ids = jdbc.queryForList(REGISTER + "SELECT id FROM register" + where
                + " ORDER BY issue_date DESC, created_at DESC, id LIMIT :limit OFFSET :offset", params, UUID.class);
        return new PageImpl<>(ids, pageable, total == null ? 0 : total);
    }

    public InvoiceRegisterTotals totals(UUID practiceId, LocalDate today) {
        MapSqlParameterSource params = params(practiceId, today);
        Map<InvoiceMoneyState, Long> byState = new EnumMap<>(InvoiceMoneyState.class);
        for (InvoiceMoneyState state : InvoiceMoneyState.values()) {
            byState.put(state, 0L);
        }
        BigDecimal[] sums = {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
        jdbc.query(REGISTER + "SELECT state, count(*) AS n, sum(total) AS billed, sum(paid) AS paid, sum(balance) AS owed FROM register GROUP BY state",
                params, rs -> {
                    InvoiceMoneyState state = InvoiceMoneyState.valueOf(rs.getString("state"));
                    byState.put(state, rs.getLong("n"));
                    if (state == InvoiceMoneyState.DRAFT || state == InvoiceMoneyState.CANCELLED) {
                        return;
                    }
                    sums[0] = sums[0].add(rs.getBigDecimal("billed"));
                    sums[1] = sums[1].add(rs.getBigDecimal("paid"));
                    if (state == InvoiceMoneyState.PENDING) {
                        sums[2] = rs.getBigDecimal("owed");
                    } else if (state == InvoiceMoneyState.OVERDUE) {
                        sums[3] = rs.getBigDecimal("owed");
                    }
                });
        List<OverdueInvoice> largest = jdbc.query(REGISTER
                        + "SELECT id, patient_name, balance FROM register WHERE state = 'OVERDUE' ORDER BY balance DESC, due_date, id LIMIT 3",
                params, (rs, i) -> new OverdueInvoice(rs.getObject("id", UUID.class), rs.getString("patient_name"), rs.getBigDecimal("balance")));
        return new InvoiceRegisterTotals(sums[0], sums[1], sums[2], sums[3],
                byState.values().stream().mapToLong(Long::longValue).sum(), byState, largest);
    }

    private static MapSqlParameterSource params(UUID practiceId, LocalDate today) {
        return new MapSqlParameterSource("practice", practiceId).addValue("today", today);
    }
}
