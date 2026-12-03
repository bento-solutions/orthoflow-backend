package com.orthoflow.reporting.application.service;

import com.orthoflow.common.exception.ValidationException;
import com.orthoflow.common.tenancy.PracticeZone;
import com.orthoflow.reporting.application.dto.AnalyticsDtos.*;
import com.orthoflow.reporting.infrastructure.ReportingQuery;
import com.orthoflow.reporting.infrastructure.ReportingQuery.ChairRow;
import com.orthoflow.reporting.infrastructure.ReportingQuery.VisitCounts;
import com.orthoflow.scheduling.application.port.OpeningHoursProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The dashboard's chair utilization and clinical KPI figures over a period. */
@Service
@RequiredArgsConstructor
public class PracticeKpiService {

    private static final int MAX_DAYS = 366;

    private final ReportingQuery query;
    private final PracticeZone practiceZone;
    private final OpeningHoursProvider openingHours;

    @Transactional(readOnly = true)
    public ChairUtilization chairUtilization(UUID practiceId, LocalDate from, LocalDate to) {
        checkRange(from, to);
        ZoneId zone = practiceZone.of(practiceId);
        long open = openMinutes(practiceId, from, to);
        Map<UUID, Long> booked = query.bookedMinutesByChair(practiceId, start(from, zone), end(to, zone));
        List<ChairRow> chairs = query.activeChairs(practiceId);
        List<ChairLoad> loads = chairs.stream()
                .map(c -> new ChairLoad(c.id(), c.name(), booked.getOrDefault(c.id(), 0L), open, percent(booked.getOrDefault(c.id(), 0L), open)))
                .toList();
        long onChairs = loads.stream().mapToLong(ChairLoad::bookedMinutes).sum();
        return new ChairUtilization(from, to, open, onChairs, booked.getOrDefault(null, 0L), percent(onChairs, open * chairs.size()), loads);
    }

    @Transactional(readOnly = true)
    public ClinicalKpis clinicalKpis(UUID practiceId, LocalDate from, LocalDate to) {
        checkRange(from, to);
        ZoneId zone = practiceZone.of(practiceId);
        OffsetDateTime start = start(from, zone);
        OffsetDateTime end = end(to, zone);
        long[] quotes = query.quoteDecisions(practiceId, start, end);
        VisitCounts v = query.visitCounts(practiceId, start, end, OffsetDateTime.now(zone));
        return new ClinicalKpis(from, to,
                quotes[0], quotes[1], percent(quotes[1], quotes[0]),
                v.booked(), v.confirmed(), percent(v.confirmed(), v.booked()),
                v.past(), v.noShows(), percent(v.past() - v.noShows(), v.past()),
                v.completed(), percent(v.completed(), v.past()));
    }

    /** Minutes the clinic is open over the period, one chair's worth: each open day's hours less its break. */
    long openMinutes(UUID practiceId, LocalDate from, LocalDate to) {
        long[] perWeekday = new long[8];
        for (int d = 1; d <= 7; d++) {
            perWeekday[d] = openingHours.forWeekday(practiceId, d).map(PracticeKpiService::minutes).orElse(0L);
        }
        long total = 0;
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            total += perWeekday[day.getDayOfWeek().getValue()];
        }
        return total;
    }

    private static long minutes(OpeningHoursProvider.Day d) {
        long open = Duration.between(d.open(), d.close()).toMinutes();
        if (d.breakStart() != null && d.breakEnd() != null) {
            open -= Duration.between(d.breakStart(), d.breakEnd()).toMinutes();
        }
        return Math.max(open, 0);
    }

    static Integer percent(long part, long whole) {
        return whole > 0 ? (int) Math.round(part * 100.0 / whole) : null;
    }

    private static OffsetDateTime start(LocalDate day, ZoneId zone) {
        return day.atStartOfDay(zone).toOffsetDateTime();
    }

    private static OffsetDateTime end(LocalDate day, ZoneId zone) {
        return day.plusDays(1).atStartOfDay(zone).toOffsetDateTime();
    }

    private static void checkRange(LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            throw new ValidationException("Give a period: from must not be after to");
        }
        if (ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
            throw new ValidationException("A period is limited to one year");
        }
    }
}
