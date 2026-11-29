-- Complete WhatsApp workflow:
-- 1. Interactive appointment state machine (30-min pre-visit check, arrival check, late/reschedule flow)
-- 2. Public expiring links for printed PDF documents (Devis, Invoice, Medical Report, Treatment Plan)
-- 3. Optional attachment reference on outbox messages
-- 4. Enable payment due reminders by default alongside appointment reminders

ALTER TABLE public_links DROP CONSTRAINT IF EXISTS public_links_purpose_check;
ALTER TABLE public_links ADD CONSTRAINT public_links_purpose_check
    CHECK (purpose IN ('BOOKING', 'REGISTRATION', 'SURVEY', 'DOCUMENT'));

ALTER TABLE message_outbox
    ADD COLUMN IF NOT EXISTS attachment_file_id UUID REFERENCES files(id) ON DELETE SET NULL;

CREATE TABLE IF NOT EXISTS whatsapp_appointment_flows (
    id                  UUID PRIMARY KEY,
    practice_id         UUID        NOT NULL REFERENCES practices(id) ON DELETE CASCADE,
    appointment_id      UUID        NOT NULL REFERENCES appointments(id) ON DELETE CASCADE,
    patient_id          UUID        NOT NULL REFERENCES patients(id) ON DELETE CASCADE,
    step                VARCHAR(40) NOT NULL,
    suggested_slots_json TEXT,
    prompted_at         TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    responded_at        TIMESTAMPTZ,
    expires_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_whatsapp_flow_appointment
    ON whatsapp_appointment_flows (appointment_id);
CREATE INDEX IF NOT EXISTS idx_whatsapp_flow_patient
    ON whatsapp_appointment_flows (practice_id, patient_id, updated_at DESC);

ALTER TABLE messaging_settings ALTER COLUMN instalment_reminders SET DEFAULT TRUE;
UPDATE messaging_settings SET instalment_reminders = TRUE WHERE instalment_reminders = FALSE;
