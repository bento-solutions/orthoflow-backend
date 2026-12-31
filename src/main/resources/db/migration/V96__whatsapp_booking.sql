-- Appointments the clinic's staff write to the clinic's own WhatsApp number ("Karima Bennani lundi 17h,
-- extraction"): read, answered with what was understood, and booked once somebody replies "oui". Additive.

-- Off until an administrator turns it on.
ALTER TABLE messaging_settings ADD COLUMN whatsapp_booking BOOLEAN NOT NULL DEFAULT FALSE;

-- What arrived and waits to be handled. The key makes a message the bridge delivers twice count once. The
-- text is blanked as soon as it was handled.
CREATE TABLE whatsapp_booking_inbox (
    practice_id   UUID         NOT NULL REFERENCES practices (id) ON DELETE CASCADE,
    wamid         VARCHAR(128) NOT NULL,
    kind          VARCHAR(10)  NOT NULL CHECK (kind IN ('REQUEST', 'ANSWER')),
    body          TEXT,
    quoted_wamid  VARCHAR(128),
    reply_to      VARCHAR(20)  NOT NULL,
    sent_at       TIMESTAMPTZ  NOT NULL,
    received_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    claimed_at    TIMESTAMPTZ,
    done_at       TIMESTAMPTZ,
    PRIMARY KEY (practice_id, wamid)
);
CREATE INDEX idx_whatsapp_booking_inbox_waiting ON whatsapp_booking_inbox (received_at) WHERE done_at IS NULL;

-- One appointment asked for, from the first question to the booking. Kept a few days only: the
-- appointment it became carries the original message in its notes.
CREATE TABLE whatsapp_booking_requests (
    id                  UUID         PRIMARY KEY,
    practice_id         UUID         NOT NULL REFERENCES practices (id) ON DELETE CASCADE,
    -- ASKING: a question with numbered answers was sent. PROPOSED: waits for "oui".
    status              VARCHAR(10)  NOT NULL CHECK (status IN ('ASKING', 'PROPOSED', 'BOOKED', 'CLOSED')),
    -- What "oui 2" refers to when several wait.
    number              INTEGER      NOT NULL,
    question            VARCHAR(12)  CHECK (question IN ('PATIENT', 'PRACTITIONER', 'TIME')),
    -- The answers offered, in order: ids, or moments, separated by a line feed.
    options             TEXT,
    message             TEXT         NOT NULL,
    reply_to            VARCHAR(20)  NOT NULL,
    heard_name          VARCHAR(200) NOT NULL,
    starts              TEXT         NOT NULL,
    reason              VARCHAR(200),
    patient_id          UUID         REFERENCES patients (id) ON DELETE CASCADE,
    practitioner_id     UUID         REFERENCES practitioners (id) ON DELETE CASCADE,
    appointment_type_id UUID         REFERENCES appointment_types (id) ON DELETE SET NULL,
    appointment_id      UUID         REFERENCES appointments (id) ON DELETE SET NULL,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at          TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_whatsapp_booking_requests_open ON whatsapp_booking_requests (practice_id, created_at) WHERE status IN ('ASKING', 'PROPOSED');
CREATE INDEX idx_whatsapp_booking_requests_patient ON whatsapp_booking_requests (patient_id);

-- Reading such a message is paid from the assistant's monthly budget, and nobody is signed in then.
ALTER TABLE assistant_usage ALTER COLUMN user_id DROP NOT NULL;
ALTER TABLE assistant_usage DROP CONSTRAINT assistant_usage_kind_check;
ALTER TABLE assistant_usage ADD CONSTRAINT assistant_usage_kind_check CHECK (kind IN ('ask', 'confirm', 'read', 'whatsapp'));
