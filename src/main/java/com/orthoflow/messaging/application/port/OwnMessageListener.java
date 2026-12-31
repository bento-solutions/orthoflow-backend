package com.orthoflow.messaging.application.port;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Hears what the clinic writes in its WhatsApp number's chat with itself. WhatsApp says only that the
 * number's own phone, or a device linked to it, sent the message: not who held it.
 *
 * <p>Runs inside the webhook's transaction and across clinics, while the bridge waits: keep the
 * message, work on it later.
 */
public interface OwnMessageListener {

    /** @param quotedWamid the message this one answers, when WhatsApp's "reply" was used */
    record OwnMessage(String wamid, String body, String quotedWamid, String phoneDigits, OffsetDateTime sentAt) {
    }

    void onOwnMessage(UUID practiceId, OwnMessage message);
}
