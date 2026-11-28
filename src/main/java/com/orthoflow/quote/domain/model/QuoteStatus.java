package com.orthoflow.quote.domain.model;

/**
 * Where a devis stands. "Expired" is not stored: a devis handed over and past its validity date
 * reads as expired ({@link Quote#isExpired}) without a job rewriting rows at midnight.
 */
public enum QuoteStatus {
    /** Being written; not yet given to the patient. */
    DRAFT,
    /** Handed over ("Remis"), printed or sent: waiting for the patient's answer. */
    SENT,
    /** The patient said yes to some or all of the lines. */
    ACCEPTED,
    /** The patient said no. */
    REFUSED,
    /** Withdrawn by the clinic. */
    CANCELLED
}
