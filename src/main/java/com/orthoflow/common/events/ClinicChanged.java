package com.orthoflow.common.events;

import java.util.UUID;

/**
 * What {@link LiveEventPublisher} tells the open screens, as an application event for the server's own use: something of
 * this type changed in this clinic, and is committed. Listeners run in the thread that made the change, so they only
 * take note and work elsewhere.
 */
public record ClinicChanged(UUID practiceId, String type, UUID entityId) {
}
