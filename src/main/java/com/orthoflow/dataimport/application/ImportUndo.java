package com.orthoflow.dataimport.application;

import com.orthoflow.dataimport.application.Draft.Record;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Takes an import back, and only that: a record someone has changed since, or that anything else now points at
 * (an invoice, a visit booked by hand, a consultation), is left as it is and counted.
 *
 * <p>What points at a record is read from the database's own foreign keys, so a table added later is
 * looked at without anyone remembering to list it here.
 */
@Component
@RequiredArgsConstructor
class ImportUndo {

    record Outcome(int removed, int kept) {
    }

    /** Visits before their patients, items before their suppliers. */
    private static final List<Record> ORDER = List.of(Record.APPOINTMENT, Record.PATIENT, Record.TREATMENT, Record.STOCK_ITEM, Record.SUPPLIER);

    /** Rows an import writes along with a record: they do not count as someone's use of it. */
    private static final Map<String, String> OWN = Map.of(
            "patient_phones", "TRUE",
            "patient_allergies", "c.source = '" + PatientImporter.SOURCE + "'",
            "patient_medical_history", "c.source = '" + PatientImporter.SOURCE + "'",
            "clinical_notes", "c.source = '" + PatientImporter.SOURCE + "'",
            "stock_movements", "c.source_reference = 'OPENING_STOCK'");

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    static String table(Record type) {
        return switch (type) {
            case PATIENT -> "patients";
            case APPOINTMENT -> "appointments";
            case TREATMENT -> "treatments";
            case STOCK_ITEM -> "stock_items";
            case SUPPLIER -> "suppliers";
        };
    }

    /** Runs in the caller's transaction. */
    Outcome undo(UUID importId, UUID practiceId) {
        int removed = 0;
        for (Record type : ORDER) removed += remove(type, importId, practiceId);
        removed += jdbc.update("""
                UPDATE treatments t SET base_price = r.previous_value::numeric, updated_at = now(), version = t.version + 1
                FROM data_import_record r
                WHERE r.import_id = ? AND r.entity_type = 'TREATMENT' AND NOT r.created AND t.id = r.entity_id AND t.practice_id = ?
                  AND t.updated_at = r.record_stamp""", importId, practiceId);
        Integer all = jdbc.queryForObject("SELECT count(*) FROM data_import_record WHERE import_id = ?", Integer.class, importId);
        return new Outcome(removed, all - removed);
    }

    private int remove(Record type, UUID importId, UUID practiceId) {
        String table = table(type);
        StringBuilder sql = new StringBuilder("SELECT t.id FROM " + table + " t JOIN data_import_record r ON r.entity_id = t.id"
                + " WHERE r.import_id = ? AND r.entity_type = ? AND r.created AND t.practice_id = ? AND t.updated_at = r.record_stamp");
        // Table and column names come from the catalogue, quoted by it.
        jdbc.query("""
                SELECT c.conrelid::regclass::text, quote_ident(a.attname), k.relname
                FROM pg_constraint c JOIN pg_class k ON k.oid = c.conrelid JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1]
                WHERE c.contype = 'f' AND c.confrelid = ?::regclass AND array_length(c.conkey, 1) = 1""", rs -> {
            sql.append(" AND NOT EXISTS (SELECT 1 FROM ").append(rs.getString(1)).append(" c WHERE c.").append(rs.getString(2)).append(" = t.id AND NOT coalesce(")
                    .append(OWN.getOrDefault(rs.getString(3), "FALSE")).append(", FALSE))");
        }, table);
        List<UUID> ids = jdbc.queryForList(sql + " FOR UPDATE OF t", UUID.class, importId, type.name(), practiceId);
        int removed = 0;
        for (int from = 0; from < ids.size(); from += 500) {
            Map<String, Object> some = Map.of("ids", ids.subList(from, Math.min(ids.size(), from + 500)));
            if (type == Record.STOCK_ITEM) named.update("DELETE FROM stock_movements WHERE stock_item_id IN (:ids) AND source_reference = 'OPENING_STOCK'", some);
            removed += named.update("DELETE FROM " + table + " WHERE id IN (:ids)", some);
        }
        return removed;
    }
}
