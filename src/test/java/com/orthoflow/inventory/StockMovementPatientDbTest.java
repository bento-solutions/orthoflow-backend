package com.orthoflow.inventory;

import com.orthoflow.inventory.application.dto.StockMovementResponse.SourcePatient;
import com.orthoflow.inventory.infrastructure.adapter.query.StockMovementPatientQuery;
import com.orthoflow.testsupport.PostgresTestSupport;
import com.orthoflow.testsupport.SpringDbTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The stock history names the patient a treatment was for, and only to that patient's own clinic. */
class StockMovementPatientDbTest extends SpringDbTest {

    @Autowired
    private StockMovementPatientQuery query;

    @Test
    void aTreatmentMovementNamesItsPatientWithinTheClinic() {
        JdbcTemplate jdbc = PostgresTestSupport.jdbc();
        UUID practice = PostgresTestSupport.newPractice(jdbc);
        UUID patient = PostgresTestSupport.patient(jdbc, practice, "Sara", "Benziane", null, null, null);
        UUID treatment = UUID.randomUUID();
        jdbc.update("INSERT INTO treatments (id, name, code, base_price, practice_id) VALUES (?, ?, ?, 300, ?)",
                treatment, "Composite " + treatment, "T-" + treatment.toString().substring(0, 8), practice);
        UUID done = UUID.randomUUID();
        jdbc.update("INSERT INTO patient_treatments (id, patient_id, treatment_id, teeth, practice_id) VALUES (?, ?, ?, '11', ?)", done, patient, treatment, practice);

        assertThat(query.byTreatment(practice, List.of(done, UUID.randomUUID()))).containsOnlyKeys(done)
                .containsEntry(done, new SourcePatient(patient, "Sara Benziane"));
        assertThat(query.byTreatment(PostgresTestSupport.newPractice(jdbc), List.of(done))).isEmpty();
        assertThat(query.byTreatment(practice, List.of())).isEmpty();
    }
}
