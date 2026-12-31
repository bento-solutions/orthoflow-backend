package com.orthoflow.scheduling.application.port;

import java.util.UUID;

/** The outside calendar some events came from. */
public interface LinkedCalendar {

    /** The owner of an event that came from outside is deleting it from the agenda: it goes from their calendar too. */
    void deletedByOwner(UUID eventId);
}
