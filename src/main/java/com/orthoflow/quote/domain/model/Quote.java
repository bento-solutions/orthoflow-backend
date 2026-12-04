package com.orthoflow.quote.domain.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.TenantId;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A devis: the treatments proposed to a patient, priced, numbered, valid until a date. */
@Entity
@Table(name = "quotes")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Quote {

    @Id
    private UUID id;

    @Version
    @Column(name = "version")
    private Long version;

    @TenantId
    @Column(name = "practice_id", nullable = false, updatable = false)
    private UUID practiceId;

    @Column(name = "patient_id", nullable = false, updatable = false)
    private UUID patientId;

    @Column(name = "practitioner_id")
    private UUID practitionerId;

    /** The voice consultation whose proposed plan this devis was made from, if any. */
    @Column(name = "consultation_id")
    private UUID consultationId;

    @Column(name = "quote_number", nullable = false, updatable = false)
    private String quoteNumber;

    private String title;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private QuoteStatus status;

    @Column(name = "issue_date", nullable = false)
    private LocalDate issueDate;

    @Column(name = "valid_until", nullable = false)
    private LocalDate validUntil;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "region_code", nullable = false, length = 2)
    private String regionCode;

    @Column(nullable = false)
    private BigDecimal subtotal;

    @Column(name = "discount_amount", nullable = false)
    private BigDecimal discountAmount;

    @Column(nullable = false)
    private BigDecimal total;

    @Column(columnDefinition = "TEXT")
    private String notes;

    @Column(name = "sent_at")
    private OffsetDateTime sentAt;

    /** When the patient accepted or refused it. */
    @Column(name = "decided_at")
    private OffsetDateTime decidedAt;

    /** Kept to its author: only the user who wrote it and the admins read it. */
    @Column(name = "is_private", nullable = false)
    private boolean privateToAuthor;

    @Column(name = "created_by", nullable = false, updatable = false)
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @OneToMany(mappedBy = "quote", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("sortOrder ASC")
    @Builder.Default
    private List<QuoteLine> lines = new ArrayList<>();

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        if (createdAt == null) createdAt = now;
        updatedAt = now;
        if (status == null) status = QuoteStatus.DRAFT;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = OffsetDateTime.now();
    }

    public void addLine(QuoteLine line) {
        lines.add(line);
        line.setQuote(this);
    }

    /** Handed over (or still a draft) and past its validity date, with no answer from the patient. */
    public boolean isExpired(LocalDate today) {
        return (status == QuoteStatus.DRAFT || status == QuoteStatus.SENT) && validUntil != null && validUntil.isBefore(today);
    }

    /** The lines and the dates can still change: nothing has been decided on it yet. */
    public boolean isEditable() {
        return status == QuoteStatus.DRAFT || status == QuoteStatus.SENT;
    }
}
