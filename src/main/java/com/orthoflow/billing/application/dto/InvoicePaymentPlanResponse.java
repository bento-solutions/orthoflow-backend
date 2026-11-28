package com.orthoflow.billing.application.dto;

import com.orthoflow.billing.domain.model.PaymentPlan;
import com.orthoflow.billing.domain.model.PaymentPlanInstalment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** The instalment plan an invoice is paid by: each part with its deadline and whether it is paid. */
public record InvoicePaymentPlanResponse(UUID id, PaymentPlan.Frequency frequency, int instalmentCount,
                                         PaymentPlan.Status status, List<Part> instalments) {

    @io.swagger.v3.oas.annotations.media.Schema(name = "InvoicePaymentPart")
    public record Part(UUID id, int seq, LocalDate dueDate, BigDecimal amount, BigDecimal paidAmount,
                       PaymentPlanInstalment.Status status, boolean overdue) {
    }
}
