package com.orthoflow.inventory.infrastructure.adapter.query;

import com.orthoflow.inventory.application.dto.StockMovementResponse.SourcePatient;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Whose treatment a stock movement came from. The movement keeps a reference ("PT-5DD482AC") that
 * means nothing to the person reading the history, so the name is looked up when the list is read:
 * nothing about a patient is copied into the stock ledger.
 */
@Component
@RequiredArgsConstructor
public class StockMovementPatientQuery {

    private final NamedParameterJdbcTemplate jdbc;

    /** By patient treatment id. A treatment that no longer exists is simply absent. */
    public Map<UUID, SourcePatient> byTreatment(UUID practiceId, Collection<UUID> patientTreatmentIds) {
        Map<UUID, SourcePatient> found = new HashMap<>();
        if (patientTreatmentIds.isEmpty()) {
            return found;
        }
        jdbc.query("""
                SELECT t.id, p.id AS patient_id, btrim(COALESCE(p.first_name, '') || ' ' || COALESCE(p.last_name, '')) AS name
                FROM patient_treatments t JOIN patients p ON p.id = t.patient_id
                WHERE p.practice_id = :practice AND p.deleted_at IS NULL AND t.id IN (:ids)
                """, new MapSqlParameterSource("practice", practiceId).addValue("ids", patientTreatmentIds),
                rs -> {
                    found.put(rs.getObject("id", UUID.class), new SourcePatient(rs.getObject("patient_id", UUID.class), rs.getString("name")));
                });
        return found;
    }
}
