package com.orthoflow.messaging.application.service;

import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.messaging.application.dto.OutgoingMessage;
import com.orthoflow.messaging.application.port.WhatsAppProvider;
import com.orthoflow.messaging.application.service.DocumentWhatsAppService.DocumentKind;
import com.orthoflow.messaging.domain.model.MessageChannel;
import com.orthoflow.messaging.domain.model.MessagePurpose;
import com.orthoflow.messaging.domain.model.OutboxMessage;
import com.orthoflow.patient.application.port.PatientLookup;
import com.orthoflow.patient.application.port.PatientSummary;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * WhatsApp messages someone asked for, to one patient, now. Unlike the automatic ones, which skip a
 * patient who cannot be reached, these refuse and say why: the person who asked must not believe a
 * document left when it did not.
 */
@Service
@RequiredArgsConstructor
public class PatientWhatsAppService {

    private final PatientLookup patients;
    private final ConsentService consent;
    private final WhatsAppProvider whatsApp;
    private final MessageService messages;
    private final DocumentWhatsAppService documents;

    /** Queued: it leaves within seconds, and the message log says whether it arrived. */
    public record PatientMessageQueued(UUID messageId, UUID patientId, String patientName, String phone, String status) {
    }

    @Transactional
    public PatientMessageQueued sendDocument(UUID practiceId, UUID patientId, DocumentKind kind, String name, byte[] pdf,
                                             String fileName, String lang, UUID actorId) {
        PatientSummary patient = requireReachable(patientId);
        return queued(patient, documents.sendNow(practiceId, patient, kind, name, pdf, fileName, lang, actorId));
    }

    @Transactional
    public PatientMessageQueued sendText(UUID practiceId, UUID patientId, String text, UUID actorId) {
        PatientSummary patient = requireReachable(patientId);
        return queued(patient, messages.enqueue(OutgoingMessage.builder()
                .practiceId(practiceId).channel(MessageChannel.WHATSAPP).purpose(MessagePurpose.GENERIC)
                .patientId(patientId).language(patient.preferredLanguage()).body(text.strip())
                .relatedType("PATIENT").relatedId(patientId).createdBy(actorId).build()).orElseThrow());
    }

    /** The patient, or why WhatsApp cannot reach them. */
    @Transactional(readOnly = true)
    public PatientSummary requireReachable(UUID patientId) {
        PatientSummary patient = patients.findSummary(patientId).orElseThrow(() -> new NotFoundException("Patient not found"));
        if (!whatsApp.enabled()) {
            throw new ConflictException("WhatsApp is not connected on this server: nothing was sent");
        }
        if (patient.phone() == null || patient.phone().isBlank()) {
            throw new ConflictException(patient.fullName() + " has no phone number on file: nothing was sent");
        }
        if (!consent.isOptedIn(patientId, MessageChannel.WHATSAPP)) {
            throw new ConflictException(patient.fullName() + " has not agreed to receive WhatsApp messages: nothing was sent. "
                    + "Record their agreement first if they gave it");
        }
        return patient;
    }

    private static PatientMessageQueued queued(PatientSummary patient, OutboxMessage m) {
        return new PatientMessageQueued(m.getId(), patient.id(), patient.fullName(), m.getRecipient(), m.getStatus().name());
    }
}
