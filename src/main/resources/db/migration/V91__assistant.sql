-- The chat assistant: whether a clinic uses it, who may, its monthly budget, what each model
-- call cost, its conversations, and what a model read from a picture or a scanned document.
CREATE TABLE assistant_settings (
    practice_id        UUID          PRIMARY KEY REFERENCES practices(id) ON DELETE CASCADE,
    enabled            BOOLEAN       NOT NULL DEFAULT FALSE,
    monthly_budget_usd NUMERIC(10,2) NOT NULL CHECK (monthly_budget_usd >= 0),
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_by         UUID
);

CREATE TABLE assistant_users (
    practice_id UUID NOT NULL REFERENCES practices(id) ON DELETE CASCADE,
    user_id     UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    PRIMARY KEY (practice_id, user_id)
);

-- Kept after the conversation is gone: the month's spending is counted from it. No content.
CREATE TABLE assistant_usage (
    id                  BIGINT        GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    practice_id         UUID          NOT NULL REFERENCES practices(id) ON DELETE CASCADE,
    user_id             UUID          NOT NULL,
    created_at          TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    kind                VARCHAR(10)   NOT NULL CHECK (kind IN ('ask', 'confirm', 'read')),
    model               VARCHAR(80)   NOT NULL,
    input_tokens        INTEGER       NOT NULL DEFAULT 0,
    cached_input_tokens INTEGER       NOT NULL DEFAULT 0,
    output_tokens       INTEGER       NOT NULL DEFAULT 0,
    cost_usd            NUMERIC(12,6) NOT NULL DEFAULT 0
);
CREATE INDEX idx_assistant_usage_month ON assistant_usage (practice_id, created_at);

-- A conversation holds patient data (what the tools returned), so it is deleted once idle
-- (orthoflow.assistant.conversation-minutes). Text, not JSONB: the bytes sent to the model must
-- not change, or its cache of them is lost.
CREATE TABLE assistant_conversations (
    id          UUID        PRIMARY KEY,
    practice_id UUID        NOT NULL REFERENCES practices(id) ON DELETE CASCADE,
    user_id     UUID        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    messages    TEXT        NOT NULL,
    state       TEXT        NOT NULL,
    last_used   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_assistant_conversations_last_used ON assistant_conversations (last_used);

-- What a model transcribed from a picture or a scan, so a file is read (and paid for) once.
CREATE TABLE assistant_file_text (
    file_id     UUID        PRIMARY KEY REFERENCES files(id) ON DELETE CASCADE,
    practice_id UUID        NOT NULL REFERENCES practices(id) ON DELETE CASCADE,
    text        TEXT        NOT NULL,
    pages       INTEGER     NOT NULL DEFAULT 0,
    cut         BOOLEAN     NOT NULL DEFAULT FALSE,
    model       VARCHAR(80) NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
