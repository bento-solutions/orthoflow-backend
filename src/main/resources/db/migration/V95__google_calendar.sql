-- A person links their own Google Calendar to the agenda (Account > Google Calendar). Additive.

-- One Google account per login. practitioner_id says whose agenda it follows; null is the whole clinic's.
-- refresh_token_enc is encrypted by the application (AES-GCM) and is never stored or returned in clear.
-- An account that was unlinked keeps its row without a token, so linking the same mailbox again does not
-- write the same appointments a second time.
CREATE TABLE google_calendar_accounts (
    user_id            UUID         PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    practice_id        UUID         NOT NULL REFERENCES practices (id) ON DELETE CASCADE,
    practitioner_id    UUID         REFERENCES practitioners (id) ON DELETE CASCADE,
    email              VARCHAR(255) NOT NULL,
    calendar_id        VARCHAR(255) NOT NULL DEFAULT 'primary',
    status             VARCHAR(20)  NOT NULL CHECK (status IN ('CONNECTED', 'NEEDS_RECONNECT', 'DISCONNECTED')),
    refresh_token_enc  TEXT,
    -- Off by default: Google then gets the patient's initials only.
    show_patient_names BOOLEAN      NOT NULL DEFAULT FALSE,
    sync_token         TEXT,
    full_read_at       TIMESTAMPTZ,
    connected_at       TIMESTAMPTZ,
    last_sync_at       TIMESTAMPTZ,
    last_sync_ok       BOOLEAN,
    -- A code the screen translates: UNREACHABLE, LIMIT, RECONNECT, REFUSED.
    last_sync_error    VARCHAR(20),
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_google_calendar_accounts_practice ON google_calendar_accounts (practice_id) WHERE status = 'CONNECTED';

-- Which Google event stands for which record, and what was last sent, so that a sync sends only what differs.
-- entity_id is an appointment or a calendar event; no foreign key, because the row has to outlive a deleted
-- record until its copy is taken out of Google.
CREATE TABLE google_calendar_links (
    user_id          UUID          NOT NULL REFERENCES google_calendar_accounts (user_id) ON DELETE CASCADE,
    practice_id      UUID          NOT NULL,
    -- APPOINTMENT: a visit. EVENT: an event written here. GOOGLE: an event written in Google.
    kind             VARCHAR(12)   NOT NULL CHECK (kind IN ('APPOINTMENT', 'EVENT', 'GOOGLE')),
    entity_id        UUID          NOT NULL,
    google_event_id  VARCHAR(1024) NOT NULL,
    etag             VARCHAR(120),
    -- Signature of the title, not the title: it can hold a patient's name. Null: to be sent again.
    title_sig        VARCHAR(64),
    starts_at        TIMESTAMPTZ,
    ends_at          TIMESTAMPTZ,
    -- The owner deleted this Google event from the agenda. Nothing else ever deletes an event written in Google.
    delete_requested BOOLEAN       NOT NULL DEFAULT FALSE,
    PRIMARY KEY (user_id, kind, entity_id)
);
CREATE UNIQUE INDEX uq_google_calendar_links_event ON google_calendar_links (user_id, google_event_id);
CREATE INDEX idx_google_calendar_links_entity ON google_calendar_links (entity_id);

-- Set on an event that came from this person's Google Calendar.
ALTER TABLE calendar_events ADD COLUMN google_user_id UUID REFERENCES users (id) ON DELETE CASCADE;
CREATE INDEX idx_calendar_events_google_user ON calendar_events (google_user_id) WHERE google_user_id IS NOT NULL;
