package com.orthoflow.billing.presentation.controller;

import com.orthoflow.billing.application.service.DevisPdfService;
import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.export.application.dto.ExportFormat;
import com.orthoflow.export.application.service.ExportService;
import com.orthoflow.messaging.application.service.DocumentWhatsAppService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/** Prints a patient's quote (Devis) PDF and automatically sends it via WhatsApp. */
@RestController
@RequestMapping("/patients/{patientId}/devis")
@RequiredArgsConstructor
public class PatientDevisController {

    private final DevisPdfService devisPdf;
    private final ExportService exportService;
    private final DocumentWhatsAppService documentWhatsApp;
    private final CurrentUserProvider currentUser;

    @GetMapping("/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable UUID patientId,
                                      @RequestParam(defaultValue = "fr") String lang,
                                      @RequestParam(defaultValue = "true") boolean sendWhatsApp) {
        UUID practiceId = currentUser.requirePracticeId();
        UUID actorId = currentUser.requireUserId();
        var rendered = devisPdf.render(practiceId, patientId, lang);
        if (sendWhatsApp) {
            documentWhatsApp.sendPrintedDocument(
                    practiceId,
                    patientId,
                    DocumentWhatsAppService.DocumentKind.DEVIS,
                    rendered.number(),
                    rendered.bytes(),
                    "devis-" + rendered.number() + ".pdf",
                    lang,
                    actorId);
        }
        return exportService.download(rendered.bytes(), ExportFormat.PDF, "devis-" + rendered.number());
    }
}
