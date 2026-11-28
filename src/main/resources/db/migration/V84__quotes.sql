-- Devis: the estimate a patient takes home before treatment. Numbered per clinic, valid until a
-- date, accepted line by line; an accepted line becomes a planned treatment, then an invoice line.

ALTER TABLE practices ADD COLUMN IF NOT EXISTS quote_validity_days INT NOT NULL DEFAULT 90;

CREATE TABLE quotes (
    id              UUID PRIMARY KEY,
    practice_id     UUID          NOT NULL REFERENCES practices(id) ON DELETE CASCADE,
    version         BIGINT,
    patient_id      UUID          NOT NULL REFERENCES patients(id),
    practitioner_id UUID,
    consultation_id UUID,
    quote_number    VARCHAR(32)   NOT NULL,
    title           VARCHAR(200),
    status          VARCHAR(20)   NOT NULL DEFAULT 'DRAFT',
    issue_date      DATE          NOT NULL,
    valid_until     DATE          NOT NULL,
    currency        VARCHAR(3)    NOT NULL,
    region_code     VARCHAR(2)    NOT NULL,
    subtotal        NUMERIC(12,2) NOT NULL DEFAULT 0,
    discount_amount NUMERIC(12,2) NOT NULL DEFAULT 0,
    total           NUMERIC(12,2) NOT NULL DEFAULT 0,
    notes           TEXT,
    sent_at         TIMESTAMPTZ,
    decided_at      TIMESTAMPTZ,
    created_by      UUID          NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_quotes_number UNIQUE (practice_id, quote_number),
    CONSTRAINT chk_quotes_status CHECK (status IN ('DRAFT', 'SENT', 'ACCEPTED', 'REFUSED', 'CANCELLED'))
);
CREATE INDEX idx_quotes_patient ON quotes (practice_id, patient_id, created_at DESC);

CREATE TABLE quote_lines (
    id                   UUID PRIMARY KEY,
    practice_id          UUID          NOT NULL REFERENCES practices(id) ON DELETE CASCADE,
    quote_id             UUID          NOT NULL REFERENCES quotes(id) ON DELETE CASCADE,
    treatment_id         UUID          REFERENCES treatments(id) ON DELETE SET NULL,
    act_code             VARCHAR(32),
    label                VARCHAR(255)  NOT NULL,
    teeth                VARCHAR(255),
    quantity             NUMERIC(6,2)  NOT NULL DEFAULT 1,
    unit_price           NUMERIC(12,2) NOT NULL,
    discount_pct         NUMERIC(5,2)  NOT NULL DEFAULT 0,
    line_total           NUMERIC(12,2) NOT NULL,
    sort_order           INT           NOT NULL DEFAULT 0,
    accepted             BOOLEAN,
    patient_treatment_id UUID          REFERENCES patient_treatments(id) ON DELETE SET NULL,
    invoice_id           UUID          REFERENCES invoices(id) ON DELETE SET NULL
);
CREATE INDEX idx_quote_lines_quote ON quote_lines (quote_id);
CREATE INDEX idx_quote_lines_patient_treatment ON quote_lines (patient_treatment_id) WHERE patient_treatment_id IS NOT NULL;
