package com.orthoflow.reminders.application.service;

import com.orthoflow.messaging.application.port.InboundMessageListener;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Intercepts replies to active 30-minute pre-visit, arrival-time, late, and reschedule-slot
 * WhatsApp prompts before the legacy day-before reminder reply parser runs.
 */
@Component
@Order(1)
@RequiredArgsConstructor
public class WhatsAppWorkflowReplyListener implements InboundMessageListener {

    private final WhatsAppAppointmentFlowService flowService;

    @Override
    public boolean onInbound(UUID practiceId, UUID patientId, String phoneDigits, String body) {
        return flowService.handleInbound(practiceId, patientId, phoneDigits, body);
    }
}
