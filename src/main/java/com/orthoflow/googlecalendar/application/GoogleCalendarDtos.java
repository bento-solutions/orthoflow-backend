package com.orthoflow.googlecalendar.application;

import jakarta.validation.constraints.NotBlank;

import java.time.Instant;
import java.util.UUID;

public final class GoogleCalendarDtos {

    private GoogleCalendarDtos() {
    }

    public enum GoogleCalendarState { NONE, CONNECTED, NEEDS_RECONNECT, DISCONNECTED }

    /**
     * The signed-in person's Google Calendar.
     *
     * @param configured       whether this server can link calendars at all
     * @param allowed          whether this person has an agenda to link: a practitioner's login, or an administrator
     * @param canChooseAgenda  an administrator picks a practitioner or the whole clinic
     * @param practitionerId   whose agenda is followed; null with {@code wholeClinic}
     * @param lastSyncError    UNREACHABLE, LIMIT, RECONNECT or REFUSED
     */
    public record GoogleCalendarStatus(boolean configured, boolean allowed, boolean canChooseAgenda, GoogleCalendarState state,
                                       String email, UUID practitionerId, String practitionerName, boolean wholeClinic,
                                       boolean showPatientNames, Instant connectedAt, Instant lastSyncAt, Boolean lastSyncOk,
                                       String lastSyncError, boolean syncing) {
    }

    public record GoogleCalendarConsent(String url) {
    }

    public record GoogleCalendarCallback(@NotBlank String code, @NotBlank String state) {
    }

    /** What an administrator chose, and whether patients are named. {@code practitionerId} null means the whole clinic. */
    public record GoogleCalendarOptions(boolean showPatientNames, UUID practitionerId) {
    }
}
