package com.orthoflow.messaging.application.service;

import com.orthoflow.common.tenancy.PracticeZone;
import com.orthoflow.messaging.application.dto.OutgoingMessage;
import com.orthoflow.messaging.domain.model.MessageChannel;
import com.orthoflow.messaging.domain.model.MessagePurpose;
import com.orthoflow.messaging.domain.model.OutboxMessage;
import com.orthoflow.patient.application.port.PatientLookup;
import com.orthoflow.patient.application.port.PatientSummary;
import com.orthoflow.publicapi.application.service.PublicLinkService;
import com.orthoflow.publicapi.domain.model.PublicLinkPurpose;
import com.orthoflow.storage.application.service.FileService;
import com.orthoflow.storage.domain.model.FileOwnerType;
import com.orthoflow.storage.domain.model.StoredFile;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Automatically queues a WhatsApp message with a secure expiring download link
 * whenever a patient's Devis, Invoice, Medical Report, or Treatment Plan is printed.
 */
@Service
@RequiredArgsConstructor
public class DocumentWhatsAppService {

    public enum DocumentKind {
        DEVIS,
        INVOICE,
        MEDICAL_REPORT,
        TREATMENT_PLAN
    }

    private static final Duration DOCUMENT_LINK_TTL = Duration.ofDays(14);

    private final PatientLookup patientLookup;
    private final ConsentService consent;
    private final FileService fileService;
    private final PublicLinkService publicLinks;
    private final MessageService messages;
    private final PracticeZone practiceZone;

    @Value("${app.frontend-url:http://localhost:4200}")
    private String frontendUrl;

    @Transactional
    public void sendPrintedDocument(UUID practiceId, UUID patientId, DocumentKind kind, String documentName,
                                    byte[] pdfBytes, String fileName, String requestedLang, UUID actorId) {
        if (patientId == null || pdfBytes == null || pdfBytes.length == 0) {
            return;
        }
        PatientSummary patient = patientLookup.findSummary(patientId).orElse(null);
        if (patient == null) {
            return;
        }
        String lang = resolveLanguage(requestedLang, patient.preferredLanguage());
        String dedupeKey = dedupeKey(practiceId, kind, patientId, sha12(pdfBytes));
        if (messages.alreadyQueued(dedupeKey)) {
            return;
        }
        if (!canSendWhatsApp(patient)) {
            enqueueLogOnly(practiceId, patientId, kind, documentName, lang, dedupeKey, null, actorId);
            return;
        }
        StoredFile stored = fileService.storeGenerated(
                practiceId, FileOwnerType.PATIENT_DOCUMENT, patientId, fileName, "application/pdf", pdfBytes, actorId);
        issueAndEnqueue(practiceId, patientId, kind, documentName, stored.getId(), lang, dedupeKey, actorId);
    }

    @Transactional
    public void sendExistingFile(UUID practiceId, UUID patientId, DocumentKind kind, String documentName,
                                 UUID fileId, byte[] pdfBytes, String requestedLang, UUID actorId) {
        if (patientId == null || fileId == null) {
            return;
        }
        PatientSummary patient = patientLookup.findSummary(patientId).orElse(null);
        if (patient == null) {
            return;
        }
        String lang = resolveLanguage(requestedLang, patient.preferredLanguage());
        String hash = pdfBytes != null && pdfBytes.length > 0 ? sha12(pdfBytes) : fileId.toString().substring(0, 12);
        String dedupeKey = dedupeKey(practiceId, kind, patientId, hash);
        if (messages.alreadyQueued(dedupeKey)) {
            return;
        }
        if (!canSendWhatsApp(patient)) {
            enqueueLogOnly(practiceId, patientId, kind, documentName, lang, dedupeKey, fileId, actorId);
            return;
        }
        issueAndEnqueue(practiceId, patientId, kind, documentName, fileId, lang, dedupeKey, actorId);
    }

    /**
     * Sent because someone asked for it: again if they ask again, even when printing already sent it
     * today. The caller has checked that the patient can be reached ({@link PatientWhatsAppService}).
     */
    @Transactional
    OutboxMessage sendNow(UUID practiceId, PatientSummary patient, DocumentKind kind, String documentName,
                          byte[] pdfBytes, String fileName, String requestedLang, UUID actorId) {
        StoredFile stored = fileService.storeGenerated(
                practiceId, FileOwnerType.PATIENT_DOCUMENT, patient.id(), fileName, "application/pdf", pdfBytes, actorId);
        return issueAndEnqueue(practiceId, patient.id(), kind, documentName, stored.getId(),
                resolveLanguage(requestedLang, patient.preferredLanguage()), null, actorId).orElseThrow();
    }

    private Optional<OutboxMessage> issueAndEnqueue(UUID practiceId, UUID patientId, DocumentKind kind, String documentName,
                                 UUID fileId, String lang, String dedupeKey, UUID actorId) {
        var issued = publicLinks.issue(practiceId, PublicLinkPurpose.DOCUMENT, "STORED_FILE", fileId, DOCUMENT_LINK_TTL, null, actorId);
        String link = frontendUrl + "/public/document/" + issued.token();
        return messages.enqueue(OutgoingMessage.builder()
                .practiceId(practiceId)
                .channel(MessageChannel.WHATSAPP)
                .purpose(MessagePurpose.PATIENT_DOCUMENT)
                .patientId(patientId)
                .language(lang)
                .variables(Map.of(
                        "documentType", label(kind, lang),
                        "documentName", documentName == null ? "" : documentName,
                        "link", link))
                .relatedType(kind.name())
                .relatedId(fileId)
                .attachmentFileId(fileId)
                .dedupeKey(dedupeKey)
                .createdBy(actorId)
                .build());
    }

    private void enqueueLogOnly(UUID practiceId, UUID patientId, DocumentKind kind, String documentName,
                                String lang, String dedupeKey, UUID fileId, UUID actorId) {
        messages.enqueue(OutgoingMessage.builder()
                .practiceId(practiceId)
                .channel(MessageChannel.WHATSAPP)
                .purpose(MessagePurpose.PATIENT_DOCUMENT)
                .patientId(patientId)
                .language(lang)
                .variables(Map.of(
                        "documentType", label(kind, lang),
                        "documentName", documentName == null ? "" : documentName,
                        "link", ""))
                .relatedType(kind.name())
                .relatedId(fileId)
                .attachmentFileId(fileId)
                .dedupeKey(dedupeKey)
                .createdBy(actorId)
                .build());
    }

    private boolean canSendWhatsApp(PatientSummary patient) {
        return patient.phone() != null && !patient.phone().isBlank()
                && consent.isOptedIn(patient.id(), MessageChannel.WHATSAPP);
    }

    private String dedupeKey(UUID practiceId, DocumentKind kind, UUID patientId, String contentHash) {
        LocalDate day = LocalDate.now(practiceZone.of(practiceId));
        return "doc:" + kind.name() + ":" + patientId + ":" + contentHash + ":" + day;
    }

    private static String resolveLanguage(String requestedLang, String patientLang) {
        if (requestedLang != null && List.of("fr", "en", "ar").contains(requestedLang)) {
            return requestedLang;
        }
        if (patientLang != null && List.of("fr", "en", "ar").contains(patientLang)) {
            return patientLang;
        }
        return "fr";
    }

    private static String label(DocumentKind kind, String lang) {
        return switch (kind) {
            case DEVIS -> switch (lang) {
                case "ar" -> "البيان التقديري";
                case "en" -> "quote";
                default -> "devis";
            };
            case INVOICE -> switch (lang) {
                case "ar" -> "الفاتورة";
                case "en" -> "invoice";
                default -> "facture";
            };
            case MEDICAL_REPORT -> switch (lang) {
                case "ar" -> "التقرير الطبي";
                case "en" -> "medical report";
                default -> "compte rendu médical";
            };
            case TREATMENT_PLAN -> switch (lang) {
                case "ar" -> "خطة العلاج";
                case "en" -> "treatment plan";
                default -> "plan de traitement";
            };
        };
    }

    private static String sha12(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
