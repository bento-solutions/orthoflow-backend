package com.orthoflow.scheduling;

import com.orthoflow.scheduling.application.dto.AppointmentResponse;
import com.orthoflow.scheduling.application.service.AppointmentService;
import com.orthoflow.testsupport.PostgresTestSupport;
import com.orthoflow.testsupport.SpringDbTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** A day of the calendar comes back in time order, whatever order its visits were booked in (UX audit C2). */
class AppointmentOrderDbTest extends SpringDbTest {

    @Autowired
    private AppointmentService appointments;

    @Test
    void aDayIsInTimeOrder() {
        JdbcTemplate jdbc = PostgresTestSupport.jdbc();
        UUID practice = PostgresTestSupport.newPractice(jdbc);
        UUID patient = PostgresTestSupport.patient(jdbc, practice, "Sara", "Benziane", null, null, null);
        for (String start : List.of("11:00", "09:00", "09:50", "11:30", "10:40", "08:30")) {
            jdbc.update("""
                    INSERT INTO appointments (id, practice_id, patient_id, date_time, duration_minutes, type, status)
                    VALUES (?, ?, ?, CAST(? AS timestamptz), 20, 'x', 'SCHEDULED')
                    """, UUID.randomUUID(), practice, patient, "2030-01-02T" + start + ":00Z");
        }
        signInTo(practice);

        List<OffsetDateTime> times = appointments.getAppointmentsInRange(
                OffsetDateTime.parse("2030-01-02T00:00:00Z"), OffsetDateTime.parse("2030-01-03T00:00:00Z"))
                .stream().map(AppointmentResponse::getDateTime).toList();

        assertThat(times).hasSize(6).isSorted();
    }
}
