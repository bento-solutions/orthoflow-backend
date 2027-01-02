package com.orthoflow.billing.application.service;

import com.orthoflow.common.tenancy.CurrentPractice;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orthoflow.billing.application.dto.*;
import com.orthoflow.billing.application.port.InvoiceAttributionGuard;
import com.orthoflow.billing.domain.model.*;
import com.orthoflow.billing.domain.repository.InvoiceRepository;
import com.orthoflow.billing.domain.repository.PaymentRepository;
import com.orthoflow.billing.infrastructure.adapter.persistence.InvoiceAuditLogJpaRepository;
import com.orthoflow.billing.infrastructure.adapter.persistence.PaymentPlanJpaRepository;
import com.orthoflow.billing.infrastructure.adapter.persistence.ReceiptJpaRepository;
import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.common.exception.ValidationException;
import com.orthoflow.patient.application.port.PatientLookup;
import com.orthoflow.team.application.service.PractitionerService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class BillingService {

    private static final Logger log = LoggerFactory.getLogger(BillingService.class);
    private static final int MONEY_SCALE = 2;

    private final InvoiceRepository invoiceRepository;
    private final PaymentRepository paymentRepository;
    private final InvoiceNumberGenerator invoiceNumberGenerator;
    private final InvoiceAuditLogJpaRepository auditLogRepository;
    private final ObjectMapper objectMapper;
    private final ReceiptJpaRepository receipts;
    private final PractitionerService practitioners;
    private final PatientLookup patientLookup;
    private final InvoiceAttributionGuard attributionGuard;
    private final CurrentPractice currentPractice;
    /** The repository, not PaymentPlanService: that one depends on receipts, which depend on this service. */
    private final PaymentPlanJpaRepository paymentPlans;
    private final com.orthoflow.billing.infrastructure.adapter.query.InvoiceRegisterQuery register;

    /**
     * Writes to billing_audit_log, which existed since the first migration
     * but had no writer (audit II.3) — every invoice mutation was
     * untraceable. Audit writes never fail the business transaction they
     * describe: a JSON-serialization hiccup on the "details" blob shouldn't
     * block a payment from being recorded.
     */
    private void audit(UUID invoiceId, String action, UUID actorId, Map<String, Object> details) {
        String json;
        try {
            json = objectMapper.writeValueAsString(details);
        } catch (Exception e) {
            log.warn("Could not serialize audit details for invoice {} action {}", invoiceId, action, e);
            json = null;
        }
        auditLogRepository.save(InvoiceAuditLog.builder()
                .invoiceId(invoiceId)
                .action(action)
                .actorId(actorId)
                .details(json)
                .build());
    }

    @Transactional
    public InvoiceResponse createInvoice(CreateInvoiceRequest request, UUID creatorId) {
        String invoiceNumber = invoiceNumberGenerator.generate(request.getRegionCode());
        UUID practiceId = currentPractice.require();

        Invoice invoice = Invoice.builder()
                .practiceId(practiceId)
                .patientId(request.getPatientId())
                .treatmentPlanId(request.getTreatmentPlanId())
                .practitionerId(resolvePractitioner(practiceId, request, creatorId))
                .invoiceNumber(invoiceNumber)
                .status(InvoiceStatus.DRAFT)
                .issueDate(LocalDate.now())
                .dueDate(defaultDueDate(request.getPayment()))
                .currency(request.getCurrency())
                .regionCode(request.getRegionCode())
                .notes(request.getNotes())
                .createdBy(creatorId)
                .build();

        // subtotal is the pre-discount sum of every line; discountAmount is
        // tracked separately so the figures the UI showed the user (subtotal,
        // discount, total) are the figures actually persisted — previously
        // the discount was baked into "subtotal" and discountAmount was
        // never set at all (audit III.8).
        BigDecimal subtotal = BigDecimal.ZERO;
        BigDecimal discountAmount = BigDecimal.ZERO;
        int position = 0;
        for (InvoiceLineRequest lineReq : request.getLines()) {
            BigDecimal grossLineTotal = lineReq.getUnitPrice().multiply(lineReq.getQuantity());
            BigDecimal lineDiscount = grossLineTotal
                    .multiply(lineReq.getDiscountPct().divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP));
            BigDecimal netLineTotal = round(grossLineTotal.subtract(lineDiscount));

            InvoiceLine line = InvoiceLine.builder()
                    .actCode(lineReq.getActCode())
                    .label(lineReq.getLabel())
                    .quantity(lineReq.getQuantity())
                    .unitPrice(lineReq.getUnitPrice())
                    .discountPct(lineReq.getDiscountPct())
                    .lineTotal(netLineTotal)
                    .sortOrder(lineReq.getSortOrder() == null ? position : lineReq.getSortOrder())
                    .build();

            invoice.addLine(line);
            position++;
            subtotal = subtotal.add(grossLineTotal);
            discountAmount = discountAmount.add(lineDiscount);
        }

        subtotal = round(subtotal);
        discountAmount = round(discountAmount);
        BigDecimal taxableAmount = subtotal.subtract(discountAmount);
        BigDecimal taxRate = getTaxRate(request.getRegionCode());
        BigDecimal taxAmount = round(taxableAmount.multiply(taxRate));

        invoice.setSubtotal(subtotal);
        invoice.setDiscountAmount(discountAmount);
        invoice.setTaxAmount(taxAmount);
        invoice.setTotal(taxableAmount.add(taxAmount));

        Invoice saved = invoiceRepository.save(invoice);
        PaymentPlan plan = planFor(saved, request.getPayment(), creatorId);
        audit(saved.getId(), "CREATED", creatorId, Map.of(
                "invoiceNumber", invoiceNumber,
                "total", saved.getTotal().toString(),
                "payment", request.getPayment() == null ? "DEFAULT" : request.getPayment().getMode().name()));
        return mapToResponse(saved, patientLookup.displayNames(practiceId, List.of(saved.getPatientId())).get(saved.getPatientId()),
                plan == null ? Optional.empty() : Optional.of(plan));
    }

    /** No terms given: 14 days, as before. Paid on receipt: no deadline. In parts: the last part's, set by planFor. */
    private static LocalDate defaultDueDate(PaymentTermsRequest payment) {
        return payment == null ? LocalDate.now().plusDays(14) : null;
    }

    /**
     * For an invoice paid in parts, the instalment plan over its total: part 1 due on the first
     * deadline, the next ones a period apart. The invoice's own deadline becomes the last part's.
     */
    private PaymentPlan planFor(Invoice invoice, PaymentTermsRequest payment, UUID actorId) {
        if (payment == null || payment.getMode() != PaymentTermsRequest.Mode.INSTALMENTS) return null;
        if (invoice.getTotal().signum() <= 0) {
            throw new ValidationException("An invoice with nothing to pay cannot be paid in instalments");
        }
        int count = payment.getInstalmentCount() == null ? 1 : payment.getInstalmentCount();
        PaymentPlan.Frequency frequency = payment.getFrequency() == null ? PaymentPlan.Frequency.MONTHLY : payment.getFrequency();
        LocalDate first = payment.getFirstDueDate() == null ? after(invoice.getIssueDate(), frequency, 1) : payment.getFirstDueDate();
        if (first.isBefore(invoice.getIssueDate())) {
            throw new ValidationException("The first deadline cannot be before the invoice date");
        }
        List<LocalDate> chosen = payment.getDueDates();
        if (chosen != null && !chosen.isEmpty()) {
            if (chosen.size() != count || chosen.stream().anyMatch(java.util.Objects::isNull)) {
                throw new ValidationException("Give one deadline for each of the " + count + " parts");
            }
            for (int k = 0; k < chosen.size(); k++) {
                if (chosen.get(k).isBefore(invoice.getIssueDate())) {
                    throw new ValidationException("A deadline cannot be before the invoice date");
                }
                if (k > 0 && chosen.get(k).isBefore(chosen.get(k - 1))) {
                    throw new ValidationException("Each deadline must be on or after the one before it");
                }
            }
            first = chosen.get(0);
        }
        // The plan's start is one period before part 1, as the plan screens read it.
        LocalDate start = after(first, frequency, -1);
        PaymentPlan plan = PaymentPlan.builder().practiceId(invoice.getPracticeId()).patientId(invoice.getPatientId())
                .invoiceId(invoice.getId()).practitionerId(invoice.getPractitionerId())
                .total(invoice.getTotal()).downPayment(BigDecimal.ZERO).instalmentCount(count).frequency(frequency)
                .startDate(start).createdBy(actorId).build();
        for (PaymentPlanService.Slot slot : PaymentPlanService.schedule(invoice.getTotal(), BigDecimal.ZERO, count, frequency, start)) {
            // Dated from the first deadline itself, so a first deadline on the 30th keeps the 30th
            // (counting from a start one month earlier would slip to the 28th after February).
            plan.getInstalments().add(PaymentPlanInstalment.builder().plan(plan).seq(slot.seq())
                    .dueDate(chosen != null && !chosen.isEmpty() ? chosen.get(slot.seq() - 1) : after(first, frequency, slot.seq() - 1))
                    .amount(slot.amount()).build());
        }
        PaymentPlan saved = paymentPlans.save(plan);
        invoice.setDueDate(saved.getInstalments().get(saved.getInstalments().size() - 1).getDueDate());
        invoiceRepository.save(invoice);
        return saved;
    }

    private static LocalDate after(LocalDate date, PaymentPlan.Frequency frequency, int periods) {
        return switch (frequency) {
            case WEEKLY -> date.plusWeeks(periods);
            case BIWEEKLY -> date.plusWeeks(2L * periods);
            case MONTHLY -> date.plusMonths(periods);
            case QUARTERLY -> date.plusMonths(3L * periods);
        };
    }

    /**
     * The practitioner asked for, else the patient's primary one, else the one
     * who is signed in (a doctor billing their own work), else none.
     */
    private UUID resolvePractitioner(UUID practiceId, CreateInvoiceRequest request, UUID creatorId) {
        if (request.getPractitionerId() != null) {
            practitioners.require(practiceId, request.getPractitionerId());
            return request.getPractitionerId();
        }
        return patientLookup.findPrimaryPractitionerId(request.getPatientId())
                .or(() -> practitioners.findIdByUser(creatorId))
                .orElse(null);
    }

    /**
     * Changes who performed an invoice's work (null clears it). Refused once a
     * validated retrocession statement counts the invoice.
     */
    @Transactional
    public InvoiceResponse assignPractitioner(UUID invoiceId, UUID practitionerId, UUID actorId) {
        Invoice invoice = invoiceRepository.findByIdForUpdate(invoiceId)
                .orElseThrow(() -> new NotFoundException("Invoice not found"));
        if (java.util.Objects.equals(invoice.getPractitionerId(), practitionerId)) {
            return mapToResponse(invoice);
        }
        if (practitionerId != null) {
            practitioners.require(invoice.getPracticeId(), practitionerId);
        }
        attributionGuard.assertReassignable(invoiceId);
        UUID previous = invoice.getPractitionerId();
        invoice.setPractitionerId(practitionerId);
        invoiceRepository.save(invoice);
        audit(invoice.getId(), "PRACTITIONER_CHANGED", actorId, Map.of(
                "from", String.valueOf(previous), "to", String.valueOf(practitionerId)));
        return mapToResponse(invoice);
    }

    /**
     * Records a payment against one invoice: the one-step path the invoice
     * screen uses. It receives the money as a {@link Receipt} and allocates all
     * of it to this invoice, so there is one ledger however a payment arrives.
     */
    @Transactional
    public void recordPayment(UUID invoiceId, RecordPaymentRequest request, UUID recorderId) {
        // Row-locked: two concurrent payments must not both read the same
        // outstanding balance and each pass the check below (audit M2).
        Invoice invoice = invoiceRepository.findByIdForUpdate(invoiceId)
                .orElseThrow(() -> new NotFoundException("Invoice not found"));

        Receipt receipt = Receipt.builder()
                .id(UUID.randomUUID())
                .practiceId(invoice.getPracticeId())
                .patientId(invoice.getPatientId())
                .amount(request.getAmount())
                .method(request.getMethod())
                .receiptDate(request.getPaymentDate())
                .practitionerId(invoice.getPractitionerId())
                .reference(request.getReference())
                .notes(request.getNotes())
                .recordedBy(recorderId)
                .build();
        allocate(invoice, request.getAmount(), receipt, request.getPaymentDate(), recorderId);

        // The receipt first: the allocation row saved with the invoice points at it.
        receipts.save(receipt);
        invoiceRepository.save(invoice);
    }

    /**
     * The single rule for applying money to an invoice, whether it comes from a
     * receipt recorded at the desk or from a patient's credit. The caller holds
     * the invoice's row lock. Nothing is saved here; on a violation nothing has
     * changed.
     */
    public Payment allocate(Invoice invoice, BigDecimal amount, Receipt receipt, LocalDate date, UUID actorId) {
        if (invoice.getStatus() == InvoiceStatus.CANCELLED) {
            throw new ConflictException("Cannot record a payment against a cancelled invoice");
        }
        if (invoice.getStatus() == InvoiceStatus.PAID) {
            throw new ConflictException("This invoice is already fully paid");
        }

        BigDecimal alreadyPaid = totalPaid(invoice);
        BigDecimal outstanding = invoice.getTotal().subtract(alreadyPaid);
        if (amount.compareTo(outstanding) > 0) {
            throw new ConflictException(
                    "Payment of " + amount + " exceeds the outstanding balance of " + outstanding);
        }

        Payment payment = Payment.builder()
                .invoice(invoice)
                .receiptId(receipt.getId())
                .amount(amount)
                .method(receipt.getMethod())
                .paymentDate(date)
                .reference(receipt.getReference())
                .notes(receipt.getNotes())
                .recordedBy(actorId)
                .build();
        invoice.addPayment(payment);
        refreshStatus(invoice);

        audit(invoice.getId(), "PAYMENT_RECORDED", actorId, Map.of(
                "amount", amount.toString(),
                "method", String.valueOf(receipt.getMethod()),
                "receiptId", String.valueOf(receipt.getId()),
                "resultingStatus", invoice.getStatus().toString()));
        return payment;
    }

    /**
     * Recomputes an invoice's status from what has been allocated to it. An
     * invoice whose payments were all reversed is owed again: it goes back to
     * SENT (issued), since an invoice that was paid had been handed out.
     */
    public void refreshStatus(Invoice invoice) {
        if (invoice.getStatus() == InvoiceStatus.CANCELLED) {
            return;
        }
        BigDecimal paid = totalPaid(invoice);
        if (paid.compareTo(invoice.getTotal()) >= 0) {
            invoice.setStatus(InvoiceStatus.PAID);
        } else if (paid.signum() > 0) {
            invoice.setStatus(InvoiceStatus.PARTIALLY_PAID);
        } else if (invoice.getStatus() == InvoiceStatus.PAID || invoice.getStatus() == InvoiceStatus.PARTIALLY_PAID) {
            invoice.setStatus(InvoiceStatus.SENT);
        }
    }

    /** Takes an allocation back (a receipt voided): the audit trail records it and the status follows. */
    public void deallocate(Invoice invoice, Payment payment, UUID actorId, String reason) {
        invoice.getPayments().remove(payment);
        refreshStatus(invoice);
        audit(invoice.getId(), "PAYMENT_REVERSED", actorId, Map.of(
                "amount", payment.getAmount().toString(),
                "receiptId", String.valueOf(payment.getReceiptId()),
                "reason", reason == null ? "" : reason,
                "resultingStatus", invoice.getStatus().toString()));
    }

    /**
     * Issues a draft: it becomes SENT ("Émise"), the invoice handed to the patient. Done by the
     * "Émettre" button, and by printing, downloading or sending a draft, so no invoice given out
     * stays a draft. An invoice already issued or paid is left as it is; a cancelled one cannot be issued.
     */
    @Transactional
    public InvoiceResponse issueInvoice(UUID invoiceId, UUID actorId) {
        Invoice invoice = invoiceRepository.findByIdForUpdate(invoiceId)
                .orElseThrow(() -> new NotFoundException("Invoice not found"));
        if (invoice.getStatus() == InvoiceStatus.CANCELLED) {
            throw new ConflictException("A cancelled invoice cannot be issued");
        }
        if (invoice.getStatus() == InvoiceStatus.DRAFT) {
            invoice.setStatus(InvoiceStatus.SENT);
            invoiceRepository.save(invoice);
            audit(invoice.getId(), "ISSUED", actorId, Map.of());
        }
        return mapToResponse(invoice);
    }

    /**
     * Voids an invoice that hasn't been paid against. There is deliberately
     * no path from PAID/PARTIALLY_PAID to CANCELLED here — reversing money
     * that has already changed hands is a refund, a different operation
     * this codebase doesn't model yet (audit II.14). Added for
     * TreatmentInvoiceService#cancelInvoice (ADR 0005 / P3 #39) to void the
     * linked invoice when a treatment session is cancelled before it's
     * been paid; not yet exposed as its own REST endpoint for a
     * user-initiated "void this invoice" action outside that flow.
     */
    @Transactional
    public void cancelInvoice(UUID invoiceId, UUID actorId) {
        Invoice invoice = invoiceRepository.findByIdForUpdate(invoiceId)
                .orElseThrow(() -> new NotFoundException("Invoice not found"));

        if (invoice.getStatus() == InvoiceStatus.CANCELLED) {
            return;
        }
        if (invoice.getStatus() == InvoiceStatus.PAID || invoice.getStatus() == InvoiceStatus.PARTIALLY_PAID) {
            throw new ConflictException(
                    "Cannot cancel an invoice with payments recorded against it; a refund is a separate, unmodeled operation");
        }

        invoice.setStatus(InvoiceStatus.CANCELLED);
        invoiceRepository.save(invoice);
        audit(invoice.getId(), "CANCELLED", actorId, Map.of());
    }

    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<InvoiceResponse> getInvoices(
            UUID patientId, org.springframework.data.domain.Pageable pageable) {
        // Many invoices share a day: without a tie-break two pages could repeat one and skip another.
        pageable = org.springframework.data.domain.PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                pageable.getSort().and(org.springframework.data.domain.Sort.by(
                        org.springframework.data.domain.Sort.Order.desc("createdAt"), org.springframework.data.domain.Sort.Order.asc("id"))));
        return withNames(patientId != null
                ? invoiceRepository.findByPatientId(patientId, pageable)
                : invoiceRepository.findAll(pageable));
    }

    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<InvoiceResponse> searchInvoices(
            String search, com.orthoflow.billing.domain.model.InvoiceMoneyState state, org.springframework.data.domain.Pageable pageable) {
        org.springframework.data.domain.Page<UUID> ids = register.search(currentPractice.require(), search, state, LocalDate.now(), pageable);
        Map<UUID, Invoice> found = invoiceRepository.findAllById(ids.getContent()).stream()
                .collect(Collectors.toMap(Invoice::getId, i -> i));
        return withNames(new org.springframework.data.domain.PageImpl<>(
                ids.getContent().stream().map(found::get).filter(java.util.Objects::nonNull).toList(), pageable, ids.getTotalElements()));
    }

    @Transactional(readOnly = true)
    public com.orthoflow.billing.application.dto.InvoiceRegisterTotals getRegisterTotals() {
        return register.totals(currentPractice.require(), LocalDate.now());
    }

    private org.springframework.data.domain.Page<InvoiceResponse> withNames(org.springframework.data.domain.Page<Invoice> invoices) {
        Map<UUID, String> names = patientLookup.displayNames(currentPractice.require(),
                invoices.getContent().stream().map(Invoice::getPatientId).toList());
        java.util.Set<UUID> withPlans = invoices.isEmpty() ? java.util.Set.of()
                : new java.util.HashSet<>(paymentPlans.invoicesWithPlans(invoices.getContent().stream().map(Invoice::getId).toList()));
        return invoices.map(invoice -> {
            InvoiceResponse response = mapToResponse(invoice, names.get(invoice.getPatientId()), null);
            if (withPlans.contains(invoice.getId())) response.setPaymentMode("INSTALMENTS");
            return response;
        });
    }

    @Transactional(readOnly = true)
    public InvoiceResponse getInvoice(UUID id) {
        return invoiceRepository.findById(id)
                .map(this::mapToResponse)
                .orElseThrow(() -> new NotFoundException("Invoice not found"));
    }

    @Transactional(readOnly = true)
    public BillingSummaryResponse getBillingSummary() {
        LocalDate periodStart = LocalDate.now().withDayOfMonth(1);
        LocalDate periodEnd = LocalDate.now().withDayOfMonth(LocalDate.now().lengthOfMonth());

        // Aggregates in the database, not findAll() + an in-memory reduce
        // over every invoice (plus its lines and payments, N+1) on every
        // dashboard load (audit M1/II.12).
        BigDecimal totalInvoiced = round(invoiceRepository.sumTotalIssuedBetween(periodStart, periodEnd));
        BigDecimal totalCollected =
                round(invoiceRepository.sumPaymentsForInvoicesIssuedBetween(periodStart, periodEnd));

        return BillingSummaryResponse.builder()
                .periodStart(periodStart)
                .periodEnd(periodEnd)
                .totalInvoiced(totalInvoiced)
                .totalCollected(totalCollected)
                .outstandingAmount(totalInvoiced.subtract(totalCollected))
                .invoiceCount((int) invoiceRepository.count())
                .byStatus(invoiceRepository.countByStatus())
                .build();
    }

    private BigDecimal totalPaid(Invoice invoice) {
        return invoice.getPayments().stream()
                .map(Payment::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal round(BigDecimal value) {
        return value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    private BigDecimal getTaxRate(String regionCode) {
        if (regionCode == null || regionCode.isBlank()) {
            return BigDecimal.ZERO;
        }
        return switch (regionCode.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "FR" -> BigDecimal.valueOf(0.20);
            case "MA" -> BigDecimal.ZERO;
            case "US" -> BigDecimal.valueOf(0.08);
            default -> BigDecimal.ZERO;
        };
    }

    private InvoiceResponse mapToResponse(Invoice invoice) {
        return mapToResponse(invoice, patientLookup.displayNames(invoice.getPracticeId(), List.of(invoice.getPatientId()))
                .get(invoice.getPatientId()), paymentPlans.findByInvoiceIdOrderByCreatedAtDesc(invoice.getId()).stream()
                .filter(p -> p.getStatus() != PaymentPlan.Status.CANCELLED).findFirst());
    }

    /** {@code plan}: null when not looked up (lists), empty when the invoice has none. */
    private InvoiceResponse mapToResponse(Invoice invoice, String patientName, Optional<PaymentPlan> plan) {
        BigDecimal amountPaid = round(totalPaid(invoice));
        BigDecimal balanceDue = invoice.getTotal() != null ? invoice.getTotal().subtract(amountPaid) : null;

        return InvoiceResponse.builder()
                .id(invoice.getId())
                .practiceId(invoice.getPracticeId())
                .patientId(invoice.getPatientId())
                .patientName(patientName)
                .practitionerId(invoice.getPractitionerId())
                .invoiceNumber(invoice.getInvoiceNumber())
                .status(invoice.getStatus())
                .issueDate(invoice.getIssueDate())
                .dueDate(invoice.getDueDate())
                .currency(invoice.getCurrency())
                .subtotal(invoice.getSubtotal())
                .discountAmount(invoice.getDiscountAmount())
                .taxAmount(invoice.getTaxAmount())
                .total(invoice.getTotal())
                .amountPaid(amountPaid)
                .balanceDue(balanceDue)
                .regionCode(invoice.getRegionCode())
                .createdAt(invoice.getCreatedAt())
                .notes(invoice.getNotes())
                .paymentMode(plan != null && plan.isPresent() ? "INSTALMENTS" : invoice.getDueDate() == null ? "IMMEDIATE" : "DUE_DATE")
                .paymentPlan(plan == null ? null : plan.map(p -> mapPlan(p, amountPaid)).orElse(null))
                .lines(invoice.getLines().stream().map(this::mapLineToResponse).collect(Collectors.toList()))
                .payments(invoice.getPayments().stream().map(this::mapPaymentToResponse).collect(Collectors.toList()))
                .build();
    }

    /**
     * The plan with each part's state. Money paid on the invoice, at the desk or against a part, is
     * counted against the parts in order, so a part reads paid once the invoice's payments cover it.
     */
    private InvoicePaymentPlanResponse mapPlan(PaymentPlan p, BigDecimal invoicePaid) {
        LocalDate today = LocalDate.now();
        BigDecimal left = invoicePaid == null ? BigDecimal.ZERO : invoicePaid;
        List<InvoicePaymentPlanResponse.Part> parts = new java.util.ArrayList<>();
        for (PaymentPlanInstalment i : p.getInstalments()) {
            if (i.getStatus() == PaymentPlanInstalment.Status.CANCELLED) {
                parts.add(new InvoicePaymentPlanResponse.Part(i.getId(), i.getSeq(), i.getDueDate(), i.getAmount(),
                        i.getPaidAmount(), i.getStatus(), false));
                continue;
            }
            BigDecimal covered = left.min(i.getAmount()).max(i.getPaidAmount());
            left = left.subtract(covered).max(BigDecimal.ZERO);
            boolean paid = covered.compareTo(i.getAmount()) >= 0;
            parts.add(new InvoicePaymentPlanResponse.Part(i.getId(), i.getSeq(), i.getDueDate(), i.getAmount(), covered,
                    paid ? PaymentPlanInstalment.Status.PAID : PaymentPlanInstalment.Status.PENDING,
                    !paid && i.getDueDate().isBefore(today)));
        }
        return new InvoicePaymentPlanResponse(p.getId(), p.getFrequency(), p.getInstalmentCount(), p.getStatus(), parts);
    }

    private InvoiceLineResponse mapLineToResponse(InvoiceLine line) {
        return InvoiceLineResponse.builder()
                .id(line.getId())
                .actCode(line.getActCode())
                .label(line.getLabel())
                .quantity(line.getQuantity())
                .unitPrice(line.getUnitPrice())
                .lineTotal(line.getLineTotal())
                .build();
    }

    private PaymentResponse mapPaymentToResponse(Payment payment) {
        return PaymentResponse.builder()
                .id(payment.getId())
                .amount(payment.getAmount())
                .method(payment.getMethod())
                .paymentDate(payment.getPaymentDate())
                .reference(payment.getReference())
                .build();
    }
}
