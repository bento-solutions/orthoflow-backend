package com.orthoflow.platform.me;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.ArrayList;
import java.util.List;

/**
 * The clinic's clock as this server knows it: how far it is from UTC, and since when. The staff
 * screens read and write appointment times with it instead of the computer's own time-zone rules,
 * which may be out of date (Morocco went back to GMT for good on 2026-09-20) or another country's.
 *
 * @param offsets oldest first; the first one has no {@code from} and covers everything before the second
 */
public record ClinicClock(String timeZone, List<ClinicOffset> offsets) {

    /** Imported files go back years, and appointments are booked months ahead. */
    private static final Duration PAST = Duration.ofDays(20 * 365);
    private static final Duration AHEAD = Duration.ofDays(5 * 365);

    /** From this moment on (null: always until the next one), the clinic is this many minutes ahead of UTC. */
    public record ClinicOffset(Instant from, int minutes) {
    }

    public static ClinicClock of(ZoneId zone, Instant now) {
        ZoneRules rules = zone.getRules();
        Instant start = now.minus(PAST);
        Instant end = now.plus(AHEAD);
        List<ClinicOffset> offsets = new ArrayList<>();
        offsets.add(new ClinicOffset(null, rules.getOffset(start).getTotalSeconds() / 60));
        for (ZoneOffsetTransition next = rules.nextTransition(start);
             next != null && next.getInstant().isBefore(end);
             next = rules.nextTransition(next.getInstant())) {
            offsets.add(new ClinicOffset(next.getInstant(), next.getOffsetAfter().getTotalSeconds() / 60));
        }
        return new ClinicClock(zone.getId(), List.copyOf(offsets));
    }
}
