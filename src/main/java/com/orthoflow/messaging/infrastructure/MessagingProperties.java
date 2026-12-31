package com.orthoflow.messaging.infrastructure;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** {@code orthoflow.messaging.*} — every channel is off until an operator turns it on. */
@Getter
@Setter
@Component
@ConfigurationProperties("orthoflow.messaging")
public class MessagingProperties {

    /** Message text is blanked this many days after creation; the delivery record stays. */
    private int retentionDays = 90;

    private Sender sender = new Sender();
    private Email email = new Email();
    private WhatsApp whatsapp = new WhatsApp();

    @Getter
    @Setter
    public static class Sender {
        private boolean enabled = true;
        private int batchSize = 20;
        private int maxAttempts = 6;
        private long minDelayMs = 0;
        private long maxDelayMs = 0;
    }

    @Getter
    @Setter
    public static class Email {
        /** Needs spring.mail.host as well. */
        private boolean enabled = false;
        private String from = "no-reply@orthoflow.local";
    }

    /** The self-hosted Baileys bridge (the same service the CRM drives), one session per clinic. */
    @Getter
    @Setter
    public static class WhatsApp {
        private boolean enabled = false;
        private String baseUrl = "http://whatsapp-bot:3000";
        private String apiKey = "";
        /** The bridge session (a linked device) this clinic sends from. */
        private String sessionId = "orthoflow";
        /** HMAC key the bridge signs its webhook with (X-Bento-Signature). */
        private String webhookSecret = "";
        private String defaultCountryCode = "212";
        /** The clinic this bridge session belongs to (until a session-to-clinic mapping exists). */
        private java.util.UUID practiceId = com.orthoflow.common.tenancy.Practices.DEFAULT_ID;
        /**
         * Whose messages are kept. ANY: every sender, for a number of the clinic's own.
         * LANDING_PAGE: only people who reached the clinic through its landing page, for a
         * number shared with the bento CRM; anyone else's message is dropped unread.
         */
        private InboundFrom inboundFrom = InboundFrom.ANY;
        /**
         * Text the landing page's click-to-chat link puts in the first message (wa.me/...?text=...).
         * A message containing it makes its sender a landing-page contact. Blank: off.
         */
        private String landingPageMarker = "";
        private int timeoutMs = 15000;
        private Booking booking = new Booking();
    }

    /** Appointments the staff write to the clinic's own number. An administrator also has to turn it on in the app. */
    @Getter
    @Setter
    public static class Booking {
        /**
         * Allows it on a number shared with the bento CRM (inbound-from LANDING_PAGE), where whoever holds
         * that phone could book in this clinic's agenda. For a trial only.
         */
        private boolean onSharedNumber = false;
        /** Requests read a day; what comes after is not read. */
        private int dailyLimit = 60;
    }

    public enum InboundFrom { ANY, LANDING_PAGE }
}
