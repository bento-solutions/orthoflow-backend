package com.orthoflow.platform.me;

import com.orthoflow.auth.application.service.AuthService;
import com.orthoflow.auth.application.service.SessionService;
import com.orthoflow.auth.infrastructure.security.JwtService;
import com.orthoflow.common.security.AuthenticatedUser;
import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.platform.me.ClinicClock.ClinicOffset;
import com.orthoflow.team.application.service.PractitionerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The staff screens convert every time with these offsets, so they must be the zone's own. */
class ClinicClockTest {

    private static final Instant NOW = Instant.parse("2026-12-30T12:00:00Z");

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void aZoneThatNeverChangesHasOneOffset() {
        assertThat(ClinicClock.of(ZoneId.of("UTC"), NOW).offsets()).containsExactly(new ClinicOffset(null, 0));
        assertThat(ClinicClock.of(ZoneId.of("Asia/Kathmandu"), NOW).offsets()).containsExactly(new ClinicOffset(null, 345));
    }

    @Test
    void everyChangeIsListedInOrder() {
        List<ClinicOffset> paris = ClinicClock.of(ZoneId.of("Europe/Paris"), NOW).offsets();

        assertThat(paris).contains(
                new ClinicOffset(Instant.parse("2027-03-28T01:00:00Z"), 120),
                new ClinicOffset(Instant.parse("2027-10-31T01:00:00Z"), 60));
        assertThat(paris.get(0).from()).isNull();
        assertThat(paris.subList(1, paris.size())).extracting(ClinicOffset::from).isSorted().doesNotContainNull();
    }

    /** Whatever Java's rules say, the list must say the same, for past files and future appointments. */
    @Test
    void theListAgreesWithTheZoneOnEveryDay() {
        for (String id : List.of("Africa/Casablanca", "Europe/Paris", "Europe/Madrid", "Africa/Algiers", "Africa/Tunis")) {
            ZoneId zone = ZoneId.of(id);
            List<ClinicOffset> offsets = ClinicClock.of(zone, NOW).offsets();
            for (int day = -15 * 365; day < 4 * 365; day++) {
                Instant at = NOW.plusSeconds(day * 86_400L);
                int listed = offsets.stream().filter(o -> o.from() == null || !o.from().isAfter(at))
                        .reduce((a, b) -> b).orElseThrow().minutes();
                assertThat(listed * 60).as("%s at %s", id, at).isEqualTo(zone.getRules().getOffset(at).getTotalSeconds());
            }
        }
    }

    @Test
    void meCarriesTheClockOfTheSignedInPersonsClinic() {
        UUID practice = UUID.randomUUID();
        AuthenticatedUser user = new AuthenticatedUser(UUID.randomUUID(), "aicha@example.com", "DOCTOR", practice);
        CurrentUserProvider current = mock(CurrentUserProvider.class);
        when(current.require()).thenReturn(user);
        PractitionerService practitioners = mock(PractitionerService.class);
        when(practitioners.findIdByUser(user.id())).thenReturn(Optional.empty());
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("me", "", List.of()));

        MeController me = new MeController(current, practitioners, mock(SessionService.class), mock(AuthService.class),
                mock(JwtService.class), id -> ZoneId.of(id.equals(practice) ? "Asia/Kathmandu" : "UTC"));

        assertThat(me.me().clinicClock()).isEqualTo(new ClinicClock("Asia/Kathmandu", List.of(new ClinicOffset(null, 345))));
    }
}
