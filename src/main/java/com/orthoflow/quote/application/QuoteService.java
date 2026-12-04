package com.orthoflow.quote.application;

import com.orthoflow.billing.application.dto.CreateInvoiceRequest;
import com.orthoflow.billing.application.dto.InvoiceResponse;
import com.orthoflow.billing.application.service.BillingService;
import com.orthoflow.common.exception.ConflictException;
import com.orthoflow.common.exception.NotFoundException;
import com.orthoflow.common.exception.ValidationException;
import com.orthoflow.common.numbering.DocumentNumbers;
import com.orthoflow.common.security.AuthenticatedUser;
import com.orthoflow.common.security.CurrentUserProvider;
import com.orthoflow.common.tenancy.PracticeZone;
import com.orthoflow.patient.application.port.PatientLookup;
import com.orthoflow.quote.application.dto.QuoteDtos.*;
import com.orthoflow.quote.domain.model.Quote;
import com.orthoflow.quote.domain.model.QuoteLine;
import com.orthoflow.quote.domain.model.QuoteStatus;
import com.orthoflow.quote.infrastructure.QuoteJpaRepository;
import com.orthoflow.settings.application.service.PracticeProfileService;
import com.orthoflow.settings.domain.model.PracticeProfile;
import com.orthoflow.treatment.application.dto.PatientTreatmentRequest;
import com.orthoflow.treatment.application.service.PatientTreatmentService;
import com.orthoflow.treatment.domain.model.PatientTreatment;
import com.orthoflow.treatment.domain.model.PatientTreatmentStatus;
import com.orthoflow.treatment.domain.model.Treatment;
import com.orthoflow.treatment.domain.repository.TreatmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Devis: written from the treatment plan or by hand, handed to the patient, accepted line by line.
 * An accepted line becomes a planned treatment in the patient's file, and later an invoice line,
 * so the devis, the plan and the invoices tell the same story.
 */
@Service
@RequiredArgsConstructor
public class QuoteService {

    private final QuoteJpaRepository quotes;
    private final DocumentNumbers documentNumbers;
    private final PatientLookup patients;
    private final TreatmentRepository treatments;
    private final PatientTreatmentService patientTreatments;
    private final BillingService billing;
    private final PracticeProfileService profiles;
    private final PracticeZone practiceZone;
    private final CurrentUserProvider currentUser;

    @Transactional(readOnly = true)
    public List<View> list(UUID practiceId, UUID patientId) {
        AuthenticatedUser reader = currentUser.require();
        boolean seeAll = QuoteAccess.seesAll(reader);
        List<Quote> rows = patientId == null ? quotes.findVisible(reader.id(), seeAll, PageRequest.of(0, 200))
                : quotes.findVisibleByPatient(patientId, reader.id(), seeAll, PageRequest.of(0, 200));
        Map<UUID, String> names = patients.displayNames(practiceId, rows.stream().map(Quote::getPatientId).distinct().toList());
        LocalDate today = today(practiceId);
        return rows.stream().map(q -> view(q, names.get(q.getPatientId()), today, QuoteAccess.maySetPrivate(q, reader))).toList();
    }

    @Transactional(readOnly = true)
    public View get(UUID practiceId, UUID id) {
        return view(practiceId, require(id));
    }

    @Transactional
    public View create(UUID practiceId, UUID actorId, SaveRequest request) {
        if (!patients.exists(request.patientId())) {
            throw new NotFoundException("Patient not found: " + request.patientId());
        }
        PracticeProfile profile = profiles.require(practiceId);
        LocalDate today = today(practiceId);
        Quote quote = Quote.builder()
                .practiceId(practiceId)
                .patientId(request.patientId())
                .practitionerId(request.practitionerId() != null ? request.practitionerId()
                        : patients.findPrimaryPractitionerId(request.patientId()).orElse(null))
                .consultationId(request.consultationId())
                .quoteNumber(String.format("DEV-%d-%05d", today.getYear(), documentNumbers.next(practiceId, "quote")))
                .status(QuoteStatus.DRAFT)
                .issueDate(today)
                .currency(profile.getCurrency() == null ? "MAD" : profile.getCurrency())
                .regionCode(region(request.regionCode()))
                .createdBy(actorId)
                .build();
        apply(quote, request, today.plusDays(Math.max(1, profile.getQuoteValidityDays())));
        return view(practiceId, quotes.save(quote));
    }

    @Transactional
    public View update(UUID practiceId, UUID id, SaveRequest request) {
        Quote quote = requireForUpdate(id);
        if (!quote.isEditable()) {
            throw new ConflictException("Ce devis a déjà reçu une réponse du patient : il ne peut plus être modifié.");
        }
        if (!quote.getPatientId().equals(request.patientId())) {
            throw new ValidationException("A devis cannot move to another patient");
        }
        if (request.practitionerId() != null) quote.setPractitionerId(request.practitionerId());
        if (request.regionCode() != null) quote.setRegionCode(region(request.regionCode()));
        apply(quote, request, quote.getValidUntil());
        return view(practiceId, quotes.save(quote));
    }

    /**
     * Hides the devis from everyone but its author and the admins, or shows it again. Only its
     * author or an admin decides that; whatever its status, since nothing on the devis itself changes.
     */
    @Transactional
    public View setPrivate(UUID practiceId, UUID id, boolean isPrivate) {
        Quote quote = requireForUpdate(id);
        if (!QuoteAccess.maySetPrivate(quote, currentUser.require())) {
            throw new AccessDeniedException("Seul l'auteur du devis ou un administrateur peut le rendre privé.");
        }
        quote.setPrivateToAuthor(isPrivate);
        return view(practiceId, quote);
    }

    /** A draft nobody saw is deleted; anything handed over is cancelled instead, and kept. */
    @Transactional
    public void delete(UUID id) {
        Quote quote = requireForUpdate(id);
        if (quote.getStatus() != QuoteStatus.DRAFT) {
            throw new ConflictException("Seul un devis brouillon peut être supprimé ; annulez-le plutôt.");
        }
        quotes.delete(quote);
    }

    /** "Remis": the devis was printed, sent or handed over. A draft becomes SENT; anything else stays. */
    @Transactional
    public View issue(UUID practiceId, UUID id) {
        Quote quote = requireForUpdate(id);
        if (quote.getStatus() == QuoteStatus.CANCELLED) {
            throw new ConflictException("Un devis annulé ne peut pas être remis.");
        }
        if (quote.getStatus() == QuoteStatus.DRAFT) {
            quote.setStatus(QuoteStatus.SENT);
            quote.setSentAt(OffsetDateTime.now());
        }
        return view(practiceId, quote);
    }

    /**
     * The patient said yes to these lines. Each accepted line from the catalogue becomes a planned
     * treatment in the patient's file (unless asked not to), linked back to the devis.
     */
    @Transactional
    public View accept(UUID practiceId, UUID actorId, UUID id, AcceptRequest request) {
        Quote quote = requireForUpdate(id);
        if (!quote.isEditable()) {
            throw new ConflictException("Ce devis a déjà reçu une réponse.");
        }
        Set<UUID> chosen = new HashSet<>(request.lineIds());
        Set<UUID> known = new HashSet<>();
        quote.getLines().forEach(l -> known.add(l.getId()));
        if (!known.containsAll(chosen)) {
            throw new ValidationException("Some lines are not on this devis");
        }
        boolean createTreatments = !Boolean.FALSE.equals(request.createTreatments());
        for (QuoteLine line : quote.getLines()) {
            boolean yes = chosen.contains(line.getId());
            line.setAccepted(yes);
            if (yes && createTreatments && line.getTreatmentId() != null && line.getPatientTreatmentId() == null) {
                line.setPatientTreatmentId(plan(quote, line, actorId).getId());
            }
        }
        quote.setStatus(QuoteStatus.ACCEPTED);
        quote.setDecidedAt(OffsetDateTime.now());
        if (quote.getSentAt() == null) quote.setSentAt(quote.getDecidedAt());
        return view(practiceId, quote);
    }

    @Transactional
    public View refuse(UUID practiceId, UUID id) {
        Quote quote = requireForUpdate(id);
        if (!quote.isEditable()) {
            throw new ConflictException("Ce devis a déjà reçu une réponse.");
        }
        quote.getLines().forEach(l -> l.setAccepted(false));
        quote.setStatus(QuoteStatus.REFUSED);
        quote.setDecidedAt(OffsetDateTime.now());
        return view(practiceId, quote);
    }

    /** Withdrawn by the clinic. A devis that has been invoiced from stays: its invoices point at it. */
    @Transactional
    public View cancel(UUID practiceId, UUID id) {
        Quote quote = requireForUpdate(id);
        if (quote.getLines().stream().anyMatch(l -> l.getInvoiceId() != null)) {
            throw new ConflictException("Ce devis a déjà été facturé : il ne peut plus être annulé.");
        }
        quote.setStatus(QuoteStatus.CANCELLED);
        return view(practiceId, quote);
    }

    /**
     * A draft invoice for accepted lines not yet invoiced, with the lines as the front desk checked
     * them on the invoice form. The lines of the devis then point at it.
     */
    @Transactional
    public InvoiceResponse invoice(UUID actorId, UUID id, InvoiceRequest request) {
        Quote quote = requireForUpdate(id);
        if (quote.getStatus() != QuoteStatus.ACCEPTED) {
            throw new ConflictException("Seul un devis accepté peut être facturé.");
        }
        if (!quote.getPatientId().equals(request.invoice().getPatientId())) {
            throw new ValidationException("The invoice must be for the patient of the devis");
        }
        Map<UUID, QuoteLine> byId = new HashMap<>();
        quote.getLines().forEach(l -> byId.put(l.getId(), l));
        List<QuoteLine> billed = new ArrayList<>();
        for (UUID lineId : new LinkedHashSet<>(request.quoteLineIds())) {
            QuoteLine line = byId.get(lineId);
            if (line == null) throw new ValidationException("Some lines are not on this devis");
            if (!Boolean.TRUE.equals(line.getAccepted())) throw new ConflictException("Une ligne non acceptée ne peut pas être facturée.");
            if (line.getInvoiceId() != null) throw new ConflictException("Une ligne de ce devis est déjà facturée.");
            billed.add(line);
        }
        CreateInvoiceRequest invoice = request.invoice();
        if (invoice.getPractitionerId() == null) invoice.setPractitionerId(quote.getPractitionerId());
        if (invoice.getNotes() == null || invoice.getNotes().isBlank()) invoice.setNotes("Devis N° " + quote.getQuoteNumber());
        InvoiceResponse created = billing.createInvoice(invoice, actorId);
        billed.forEach(l -> l.setInvoiceId(created.getId()));
        return created;
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private PatientTreatment plan(Quote quote, QuoteLine line, UUID actorId) {
        PatientTreatmentRequest r = new PatientTreatmentRequest();
        r.setTreatmentId(line.getTreatmentId());
        r.setTeeth(line.getTeeth() == null ? "" : line.getTeeth());
        r.setStatus(PatientTreatmentStatus.PLANNED);
        r.setPractitionerId(quote.getPractitionerId());
        r.setNotes("Devis N° " + quote.getQuoteNumber());
        r.setConsumables(List.of());
        return patientTreatments.createPatientTreatment(quote.getPatientId(), r, actorId);
    }

    private void apply(Quote quote, SaveRequest request, LocalDate defaultValidUntil) {
        quote.setTitle(blankToNull(request.title()));
        quote.setNotes(blankToNull(request.notes()));
        if (request.consultationId() != null) quote.setConsultationId(request.consultationId());
        LocalDate validUntil = request.validUntil() != null ? request.validUntil() : defaultValidUntil;
        if (validUntil.isBefore(quote.getIssueDate())) {
            throw new ValidationException("The validity date cannot be before the devis date");
        }
        quote.setValidUntil(validUntil);

        // Lines already accepted or billed never exist here: only an undecided devis is edited.
        quote.getLines().clear();
        BigDecimal subtotal = BigDecimal.ZERO;
        BigDecimal discount = BigDecimal.ZERO;
        int order = 0;
        for (LineRequest r : request.lines()) {
            Treatment t = r.treatmentId() == null ? null : treatments.findById(r.treatmentId())
                    .orElseThrow(() -> new NotFoundException("Treatment not found: " + r.treatmentId()));
            String label = firstNonBlank(r.label(), t == null ? null : t.getName());
            if (label == null) throw new ValidationException("Each line needs a description");
            BigDecimal unit = r.unitPrice() != null ? r.unitPrice() : t != null && t.getBasePrice() != null ? t.getBasePrice() : null;
            if (unit == null) throw new ValidationException("Each line needs a price: " + label);
            BigDecimal qty = r.quantity() == null ? BigDecimal.ONE : r.quantity();
            BigDecimal pct = r.discountPct() == null ? BigDecimal.ZERO : r.discountPct();
            UUID planned = r.patientTreatmentId();
            if (planned != null) {
                PatientTreatment pt = patientTreatments.getTreatmentById(planned)
                        .orElseThrow(() -> new NotFoundException("Patient treatment not found: " + planned));
                if (!pt.getPatientId().equals(quote.getPatientId())) {
                    throw new ValidationException("A devis line can only price this patient's own treatments");
                }
            }
            BigDecimal gross = unit.multiply(qty);
            BigDecimal lineDiscount = gross.multiply(pct).divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP);
            quote.addLine(QuoteLine.builder()
                    .practiceId(quote.getPracticeId())
                    .treatmentId(r.treatmentId())
                    .patientTreatmentId(planned)
                    .actCode(clip(firstNonBlank(r.actCode(), t == null ? null : firstNonBlank(t.getActCode(), t.getCode())), 32))
                    .label(clip(label.trim(), 255))
                    .teeth(blankToNull(r.teeth()))
                    .quantity(qty)
                    .unitPrice(unit)
                    .discountPct(pct)
                    .lineTotal(round(gross.subtract(lineDiscount)))
                    .sortOrder(order++)
                    .build());
            subtotal = subtotal.add(gross);
            discount = discount.add(lineDiscount);
        }
        quote.setSubtotal(round(subtotal));
        quote.setDiscountAmount(round(discount));
        quote.setTotal(round(subtotal).subtract(round(discount)));
    }

    /** A private devis does not exist for those who may not read it: the same 404 as an unknown one. */
    private Quote require(UUID id) {
        return quotes.findById(id).filter(q -> QuoteAccess.mayRead(q, currentUser.require()))
                .orElseThrow(() -> new NotFoundException("Devis introuvable"));
    }

    private Quote requireForUpdate(UUID id) {
        return quotes.findByIdForUpdate(id).filter(q -> QuoteAccess.mayRead(q, currentUser.require()))
                .orElseThrow(() -> new NotFoundException("Devis introuvable"));
    }

    private View view(UUID practiceId, Quote q) {
        String name = patients.displayNames(practiceId, List.of(q.getPatientId())).get(q.getPatientId());
        return view(q, name, today(practiceId), QuoteAccess.maySetPrivate(q, currentUser.require()));
    }

    static View view(Quote q, String patientName, LocalDate today, boolean canSetPrivate) {
        BigDecimal accepted = BigDecimal.ZERO;
        BigDecimal invoiced = BigDecimal.ZERO;
        List<LineView> lines = new ArrayList<>();
        for (QuoteLine l : q.getLines()) {
            if (Boolean.TRUE.equals(l.getAccepted())) accepted = accepted.add(l.getLineTotal());
            if (l.getInvoiceId() != null) invoiced = invoiced.add(l.getLineTotal());
            lines.add(new LineView(l.getId(), l.getTreatmentId(), l.getActCode(), l.getLabel(), l.getTeeth(), l.getQuantity(),
                    l.getUnitPrice(), l.getDiscountPct(), l.getLineTotal(), l.getSortOrder() == null ? 0 : l.getSortOrder(),
                    l.getAccepted(), l.getPatientTreatmentId(), l.getInvoiceId()));
        }
        lines.sort(Comparator.comparingInt(LineView::sortOrder));
        return new View(q.getId(), q.getQuoteNumber(), q.getPatientId(), patientName, q.getPractitionerId(), q.getConsultationId(),
                q.getTitle(), q.getStatus(), q.isExpired(today), q.getIssueDate(), q.getValidUntil(), q.getCurrency(), q.getRegionCode(),
                q.getSubtotal(), q.getDiscountAmount(), q.getTotal(), accepted, invoiced, q.getNotes(), q.getSentAt(), q.getDecidedAt(),
                q.getCreatedAt(), lines, q.isPrivateToAuthor(), canSetPrivate);
    }

    private LocalDate today(UUID practiceId) {
        return LocalDate.now(practiceZone.of(practiceId));
    }

    private static String region(String code) {
        return code == null || code.isBlank() ? "MA" : code.trim().toUpperCase(Locale.ROOT);
    }

    private static BigDecimal round(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a.trim() : b != null && !b.isBlank() ? b.trim() : null;
    }

    private static String clip(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
