package com.orthoflow.billing.application.dto;

import com.orthoflow.billing.domain.model.InvoiceMoneyState;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The money of every invoice the clinic has, not of the page being shown. Drafts and cancelled
 * invoices are counted but carry no money.
 *
 * @param billed         total of the issued invoices
 * @param collected      what was paid on them
 * @param pending        still owed, not late
 * @param overdue        still owed, past the due date
 * @param count          every invoice, drafts and cancelled ones included
 * @param byState        how many invoices are in each state; every state is present
 * @param largestOverdue the three largest late balances
 */
public record InvoiceRegisterTotals(BigDecimal billed, BigDecimal collected, BigDecimal pending, BigDecimal overdue,
                                    long count, Map<InvoiceMoneyState, Long> byState, List<OverdueInvoice> largestOverdue) {

    public record OverdueInvoice(UUID id, String patientName, BigDecimal balanceDue) {
    }
}
