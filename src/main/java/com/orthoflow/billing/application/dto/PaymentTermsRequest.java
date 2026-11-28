package com.orthoflow.billing.application.dto;

import com.orthoflow.billing.domain.model.PaymentPlan.Frequency;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDate;

/**
 * How the patient will pay the invoice, chosen when it is created.
 * IMMEDIATE: paid on receipt, so the invoice has no deadline.
 * INSTALMENTS: the total split into {@code instalmentCount} parts (1 is a single deferred payment),
 * the first due on {@code firstDueDate} and the next ones one {@code frequency} apart.
 */
@Data
public class PaymentTermsRequest {

    public enum Mode { IMMEDIATE, INSTALMENTS }

    @NotNull
    private Mode mode;

    @Min(1)
    @Max(120)
    private Integer instalmentCount;

    /** Defaults to monthly. */
    private Frequency frequency;

    /** Defaults to one period after today. */
    private LocalDate firstDueDate;

    /**
     * Each part's deadline, in order, when they were set by hand. One per part; when present they
     * replace the dates the frequency would give.
     */
    private java.util.List<LocalDate> dueDates;
}
