package com.orthoflow.quote.domain.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.TenantId;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One act on a devis. Once the patient accepts it, it points at the planned treatment it became,
 * and once billed, at the invoice that billed it, so the devis shows what is left to invoice.
 */
@Entity
@Table(name = "quote_lines")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class QuoteLine {

    @Id
    private UUID id;

    @TenantId
    @Column(name = "practice_id", nullable = false, updatable = false)
    private UUID practiceId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "quote_id", nullable = false)
    private Quote quote;

    /** The catalogue treatment, when the line came from the catalogue. Free lines have none. */
    @Column(name = "treatment_id")
    private UUID treatmentId;

    @Column(name = "act_code")
    private String actCode;

    @Column(nullable = false)
    private String label;

    /** FDI numbers, comma separated ("11,12"); empty for the whole mouth. */
    private String teeth;

    @Column(nullable = false)
    private BigDecimal quantity;

    @Column(name = "unit_price", nullable = false)
    private BigDecimal unitPrice;

    @Column(name = "discount_pct", nullable = false)
    private BigDecimal discountPct;

    @Column(name = "line_total", nullable = false)
    private BigDecimal lineTotal;

    @Column(name = "sort_order", nullable = false)
    private Integer sortOrder;

    /** Null until the patient answers; then whether this line was accepted. */
    private Boolean accepted;

    @Column(name = "patient_treatment_id")
    private UUID patientTreatmentId;

    @Column(name = "invoice_id")
    private UUID invoiceId;

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID();
    }
}
