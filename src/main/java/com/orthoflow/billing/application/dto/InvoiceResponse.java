package com.orthoflow.billing.application.dto;

import com.orthoflow.billing.domain.model.InvoiceStatus;
import lombok.Builder;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Data
@Builder
public class InvoiceResponse {
    private UUID id;
    private UUID practiceId;
    private UUID patientId;
    /** Whose invoice it is, as the list and the printed invoice show it (the frontend no longer joins it against a partial patient list). */
    private String patientName;
    private UUID practitionerId;
    private String invoiceNumber;
    private InvoiceStatus status;
    private LocalDate issueDate;
    private LocalDate dueDate;
    private String currency;
    private BigDecimal subtotal;
    private BigDecimal discountAmount;
    private BigDecimal taxAmount;
    private BigDecimal total;
    private BigDecimal amountPaid;
    private BigDecimal balanceDue;
    private String regionCode;
    private OffsetDateTime createdAt;
    /** Free text entered when the invoice was created. */
    private String notes;
    /** IMMEDIATE (no deadline), INSTALMENTS (see paymentPlan) or DUE_DATE (one deadline, dueDate). */
    private String paymentMode;
    /** The instalment plan, when the invoice is paid in parts. Only on a single invoice, not in lists. */
    private InvoicePaymentPlanResponse paymentPlan;
    private List<InvoiceLineResponse> lines;
    private List<PaymentResponse> payments;
}
