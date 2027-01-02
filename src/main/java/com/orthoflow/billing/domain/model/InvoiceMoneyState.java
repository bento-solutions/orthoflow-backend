package com.orthoflow.billing.domain.model;

/**
 * How an invoice reads to the person chasing the money: {@link InvoiceStatus} has no "overdue",
 * which depends on the day. Every invoice is in exactly one of these.
 */
public enum InvoiceMoneyState {
    PAID,
    PENDING,
    OVERDUE,
    DRAFT,
    CANCELLED
}
