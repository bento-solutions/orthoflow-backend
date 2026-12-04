package com.orthoflow.quote.application.dto;

import com.orthoflow.billing.application.dto.CreateInvoiceRequest;
import com.orthoflow.quote.domain.model.QuoteStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class QuoteDtos {

    private QuoteDtos() {
    }

    /**
     * One line as written. A line from the catalogue may leave the code, the label and the price
     * out: the treatment's are used.
     */
    @Schema(name = "QuoteLineRequest")
    public record LineRequest(
            UUID treatmentId,
            /** The planned treatment this line prices, when the devis is made from the plan: accepting it then plans nothing new. */
            UUID patientTreatmentId,
            @Size(max = 32) String actCode,
            @Size(max = 255) String label,
            @Size(max = 255) String teeth,
            @DecimalMin(value = "0.01", message = "quantity must be greater than zero") BigDecimal quantity,
            @DecimalMin(value = "0.0", message = "unitPrice cannot be negative") BigDecimal unitPrice,
            @DecimalMin("0.0") @DecimalMax("100.0") BigDecimal discountPct) {
    }

    @Schema(name = "QuoteSaveRequest")
    public record SaveRequest(
            @NotNull UUID patientId,
            UUID practitionerId,
            UUID consultationId,
            @Size(max = 200) String title,
            LocalDate validUntil,
            String notes,
            @Size(min = 2, max = 2) String regionCode,
            @NotEmpty(message = "A devis must have at least one line") List<@Valid LineRequest> lines) {
    }

    /** The patient's answer: the lines they said yes to. The others are recorded as refused. */
    @Schema(name = "QuoteAcceptRequest")
    public record AcceptRequest(@NotEmpty List<UUID> lineIds, Boolean createTreatments) {
    }

    /** Hide the devis from everyone but its author and the admins, or show it again. */
    @Schema(name = "QuotePrivacyRequest")
    public record PrivacyRequest(@NotNull Boolean privateToAuthor) {
    }

    /** An invoice for some accepted lines of the devis, as the front desk checked it. */
    @Schema(name = "QuoteInvoiceRequest")
    public record InvoiceRequest(@NotEmpty List<UUID> quoteLineIds, @NotNull @Valid CreateInvoiceRequest invoice) {
    }

    @Schema(name = "QuoteLineView")
    public record LineView(
            UUID id,
            UUID treatmentId,
            String actCode,
            String label,
            String teeth,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal discountPct,
            BigDecimal lineTotal,
            int sortOrder,
            Boolean accepted,
            UUID patientTreatmentId,
            UUID invoiceId) {
    }

    @Schema(name = "QuoteView")
    public record View(
            UUID id,
            String quoteNumber,
            UUID patientId,
            String patientName,
            UUID practitionerId,
            UUID consultationId,
            String title,
            QuoteStatus status,
            /** Handed over or still a draft, past its validity date, and not answered. */
            boolean expired,
            LocalDate issueDate,
            LocalDate validUntil,
            String currency,
            String regionCode,
            BigDecimal subtotal,
            BigDecimal discountAmount,
            BigDecimal total,
            /** What the accepted lines come to. */
            BigDecimal acceptedTotal,
            /** What has been invoiced from it so far. */
            BigDecimal invoicedTotal,
            String notes,
            OffsetDateTime sentAt,
            OffsetDateTime decidedAt,
            OffsetDateTime createdAt,
            List<LineView> lines,
            /** Hidden from everyone but its author and the admins. */
            boolean privateToAuthor,
            /** Whether the reader may hide it or show it again: its author, or an admin. */
            boolean canSetPrivate) {
    }
}
