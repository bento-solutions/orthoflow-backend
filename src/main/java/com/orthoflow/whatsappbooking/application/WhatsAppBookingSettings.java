package com.orthoflow.whatsappbooking.application;

import com.orthoflow.assistant.application.AssistantModel;
import com.orthoflow.assistant.application.AssistantProperties;
import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.messaging.application.port.WhatsAppProvider;
import com.orthoflow.messaging.infrastructure.MessagingProperties;
import com.orthoflow.messaging.infrastructure.MessagingProperties.InboundFrom;
import com.orthoflow.whatsappbooking.infrastructure.WhatsAppBookingStore;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.UUID;

/** Whether appointments written to the clinic's own WhatsApp number are taken, and why they cannot be when they cannot. */
@Service
@RequiredArgsConstructor
public class WhatsAppBookingSettings {

    public enum Unavailable {
        /** No WhatsApp number is linked for this clinic. */
        NO_WHATSAPP,
        /** The number is shared with the bento CRM: people outside the clinic hold it. */
        SHARED_NUMBER,
        /** No AI service is set up, or it may not receive patient data. */
        NO_AI
    }

    /** @param aiProvider the vendor the message is sent to, for the person who turns it on */
    @Schema(name = "WhatsAppBookingSettings")
    public record View(boolean enabled, Unavailable unavailable, String aiProvider) {
    }

    private final WhatsAppBookingStore store;
    private final MessagingProperties messaging;
    private final WhatsAppProvider whatsApp;
    private final AssistantModel model;
    private final AssistantProperties assistant;

    public View get(UUID practiceId) {
        return new View(store.enabled(practiceId), unavailable(practiceId), assistant.getProvider());
    }

    public View put(UUID practiceId, boolean enabled) {
        Unavailable why = unavailable(practiceId);
        if (enabled && why != null) {
            throw new ConflictException("Booking over WhatsApp is not available for this clinic: " + why);
        }
        store.enable(practiceId, enabled);
        return get(practiceId);
    }

    public boolean active(UUID practiceId) {
        return unavailable(practiceId) == null && store.enabled(practiceId);
    }

    private Unavailable unavailable(UUID practiceId) {
        MessagingProperties.WhatsApp w = messaging.getWhatsapp();
        if (!whatsApp.enabled() || !practiceId.equals(w.getPracticeId())) return Unavailable.NO_WHATSAPP;
        if (w.getInboundFrom() == InboundFrom.LANDING_PAGE && !w.getBooking().isOnSharedNumber()) return Unavailable.SHARED_NUMBER;
        return model.configured() ? null : Unavailable.NO_AI;
    }
}
