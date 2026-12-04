package com.orthoflow.quote.presentation;

import com.orthoflow.billing.application.dto.InvoiceResponse;
import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.export.application.dto.ExportFormat;
import com.orthoflow.export.application.service.ExportService;
import com.orthoflow.messaging.application.service.DocumentWhatsAppService;
import com.orthoflow.quote.application.QuotePdfService;
import com.orthoflow.quote.application.QuoteService;
import com.orthoflow.quote.application.dto.QuoteDtos.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/** Devis: written, handed over, accepted or refused, then invoiced. */
@RestController
@RequestMapping("/quotes")
@RequiredArgsConstructor
public class QuoteController {

    private final QuoteService service;
    private final QuotePdfService pdf;
    private final ExportService exports;
    private final CurrentUserProvider currentUser;
    private final DocumentWhatsAppService documentWhatsApp;

    @GetMapping
    public List<View> list(@RequestParam(required = false) UUID patientId) {
        return service.list(currentUser.requirePracticeId(), patientId);
    }

    @GetMapping("/{id}")
    public View get(@PathVariable UUID id) {
        return service.get(currentUser.requirePracticeId(), id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public View create(@Valid @RequestBody SaveRequest request) {
        return service.create(currentUser.requirePracticeId(), currentUser.requireUserId(), request);
    }

    @PutMapping("/{id}")
    public View update(@PathVariable UUID id, @Valid @RequestBody SaveRequest request) {
        return service.update(currentUser.requirePracticeId(), id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        service.delete(id);
    }

    /** The printed devis, in {@code lang} (fr, en, ar); sends the PDF link to the patient on WhatsApp when requested. */
    @GetMapping("/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable UUID id,
                                      @RequestParam(defaultValue = "fr") String lang,
                                      @RequestParam(defaultValue = "true") boolean sendWhatsApp) {
        var rendered = pdf.render(id, lang);
        String filename = "devis-" + (rendered.number() == null ? id : rendered.number());
        if (sendWhatsApp && rendered.practiceId() != null && rendered.patientId() != null) {
            documentWhatsApp.sendPrintedDocument(
                    rendered.practiceId(),
                    rendered.patientId(),
                    DocumentWhatsAppService.DocumentKind.DEVIS,
                    rendered.number() != null ? rendered.number() : "Devis",
                    rendered.bytes(),
                    filename + ".pdf",
                    lang,
                    currentUser.requireUserId());
        }
        return exports.download(rendered.bytes(), ExportFormat.PDF, filename);
    }

    /** Private on or off: hidden from everyone but its author and the admins. */
    @PutMapping("/{id}/privacy")
    public View privacy(@PathVariable UUID id, @Valid @RequestBody PrivacyRequest request) {
        return service.setPrivate(currentUser.requirePracticeId(), id, request.privateToAuthor());
    }

    /** "Remis": handed over, printed or sent. */
    @PostMapping("/{id}/issue")
    public View issue(@PathVariable UUID id) {
        return service.issue(currentUser.requirePracticeId(), id);
    }

    @PostMapping("/{id}/accept")
    public View accept(@PathVariable UUID id, @Valid @RequestBody AcceptRequest request) {
        return service.accept(currentUser.requirePracticeId(), currentUser.requireUserId(), id, request);
    }

    @PostMapping("/{id}/refuse")
    public View refuse(@PathVariable UUID id) {
        return service.refuse(currentUser.requirePracticeId(), id);
    }

    @PostMapping("/{id}/cancel")
    public View cancel(@PathVariable UUID id) {
        return service.cancel(currentUser.requirePracticeId(), id);
    }

    /** A draft invoice for accepted lines, as checked on the invoice form. */
    @PostMapping("/{id}/invoice")
    @ResponseStatus(HttpStatus.CREATED)
    public InvoiceResponse invoice(@PathVariable UUID id, @Valid @RequestBody InvoiceRequest request) {
        return service.invoice(currentUser.requireUserId(), id, request);
    }
}
