package com.orthoflow.billing.presentation.controller;

import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.billing.application.dto.CreateInvoiceRequest;
import com.orthoflow.billing.application.dto.InvoiceResponse;
import com.orthoflow.billing.application.service.BillingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/invoices")
@RequiredArgsConstructor
public class InvoiceController {

    private final BillingService billingService;
    private final CurrentUserProvider currentUserProvider;
    private final com.orthoflow.billing.application.service.InvoicePdfService invoicePdf;
    private final com.orthoflow.export.application.service.ExportService exportService;
    private final com.orthoflow.messaging.application.service.DocumentWhatsAppService documentWhatsApp;
    private final com.orthoflow.messaging.application.service.PatientWhatsAppService whatsApp;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public InvoiceResponse createInvoice(@Valid @RequestBody CreateInvoiceRequest request) {
        return billingService.createInvoice(request, currentUserProvider.requireUserId());
    }

    /**
     * One page of invoices, newest first. {@code q} searches the number and the patient's name, and
     * {@code state} keeps one money state; both look at every invoice, not at the page.
     */
    @GetMapping
    public Page<InvoiceResponse> getInvoices(
            @RequestParam(required = false) UUID patientId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) com.orthoflow.billing.domain.model.InvoiceMoneyState state,
            @PageableDefault(size = 200, sort = "issueDate", direction = Sort.Direction.DESC) Pageable pageable) {
        if (patientId == null && (state != null || (q != null && !q.isBlank()))) {
            return billingService.searchInvoices(q, state, pageable);
        }
        return billingService.getInvoices(patientId, pageable);
    }

    /** What the clinic billed, collected and is still owed, over every invoice it has. */
    @GetMapping("/totals")
    public com.orthoflow.billing.application.dto.InvoiceRegisterTotals totals() {
        return billingService.getRegisterTotals();
    }

    @GetMapping("/{id}")
    public InvoiceResponse getInvoice(@PathVariable UUID id) {
        return billingService.getInvoice(id);
    }

    /** Sends an issued invoice to its patient on WhatsApp. {@code lang}: the patient's own when left out. */
    @PostMapping("/{id}/send-whatsapp")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public com.orthoflow.messaging.application.service.PatientWhatsAppService.PatientMessageQueued sendWhatsApp(
            @PathVariable UUID id, @RequestParam(required = false) String lang) {
        InvoiceResponse invoice = billingService.getInvoice(id);
        if (invoice.getStatus() == com.orthoflow.billing.domain.model.InvoiceStatus.DRAFT
                || invoice.getStatus() == com.orthoflow.billing.domain.model.InvoiceStatus.CANCELLED) {
            throw new com.orthoflow.common.exception.ConflictException(invoice.getStatus() == com.orthoflow.billing.domain.model.InvoiceStatus.DRAFT
                    ? "This invoice is still a draft: it has to be issued first. Nothing was sent" : "This invoice is cancelled. Nothing was sent");
        }
        String language = lang != null ? lang : whatsApp.requireReachable(invoice.getPatientId()).preferredLanguage();
        var rendered = invoicePdf.render(id, language);
        return whatsApp.sendDocument(currentUserProvider.requirePracticeId(), rendered.patientId(),
                com.orthoflow.messaging.application.service.DocumentWhatsAppService.DocumentKind.INVOICE, rendered.number(),
                rendered.bytes(), "facture-" + rendered.number() + ".pdf", language, currentUserProvider.requireUserId());
    }

    /** The printed invoice, with the clinic's letterhead, in {@code lang} (fr, en, ar). */
    @GetMapping("/{id}/pdf")
    public org.springframework.http.ResponseEntity<byte[]> pdf(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "fr") String lang,
            @RequestParam(defaultValue = "true") boolean sendWhatsApp) {
        var rendered = invoicePdf.render(id, lang);
        String name = "facture-" + (rendered.number() == null ? id : rendered.number());
        if (sendWhatsApp) {
            documentWhatsApp.sendPrintedDocument(
                    currentUserProvider.requirePracticeId(),
                    rendered.patientId(),
                    com.orthoflow.messaging.application.service.DocumentWhatsAppService.DocumentKind.INVOICE,
                    rendered.number(),
                    rendered.bytes(),
                    name + ".pdf",
                    lang,
                    currentUserProvider.requireUserId());
        }
        return exportService.download(rendered.bytes(), com.orthoflow.export.application.dto.ExportFormat.PDF, name);
    }

    /** Issues a draft ("Émettre"): DRAFT becomes SENT. Already issued or paid: unchanged. */
    @PostMapping("/{id}/issue")
    public InvoiceResponse issue(@PathVariable UUID id) {
        return billingService.issueInvoice(id, currentUserProvider.requireUserId());
    }

    /** Body {"practitionerId": "..."}; null clears the attribution. */
    @PutMapping("/{id}/practitioner")
    public InvoiceResponse assignPractitioner(@PathVariable UUID id, @RequestBody AssignPractitioner body) {
        return billingService.assignPractitioner(id, body.practitionerId(), currentUserProvider.requireUserId());
    }

    public record AssignPractitioner(UUID practitionerId) {
    }

    @GetMapping("/summary")
    public com.orthoflow.billing.application.dto.BillingSummaryResponse getBillingSummary() {
        return billingService.getBillingSummary();
    }
}
