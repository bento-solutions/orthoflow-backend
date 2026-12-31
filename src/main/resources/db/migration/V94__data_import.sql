-- Lists brought in from files (Settings > Import): what was added, so an import can be undone.
-- The file itself is never kept: it holds patients' details and has served once it is read.
CREATE TABLE data_import (
    id             UUID         PRIMARY KEY,
    practice_id    UUID         NOT NULL REFERENCES practices (id) ON DELETE CASCADE,
    kind           VARCHAR(20)  NOT NULL,
    file_name      VARCHAR(255) NOT NULL,
    status         VARCHAR(12)  NOT NULL CHECK (status IN ('RUNNING', 'DONE', 'INTERRUPTED', 'UNDONE')),
    total          INTEGER      NOT NULL,
    created        INTEGER      NOT NULL DEFAULT 0,
    updated        INTEGER      NOT NULL DEFAULT 0,
    existing       INTEGER      NOT NULL DEFAULT 0,
    left_out       INTEGER      NOT NULL DEFAULT 0,
    failed         INTEGER      NOT NULL DEFAULT 0,
    failed_lines   INTEGER[]    NOT NULL DEFAULT '{}',
    started_by     UUID         NOT NULL,
    started_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    heartbeat_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    finished_at    TIMESTAMPTZ,
    undone_by      UUID,
    undone_at      TIMESTAMPTZ,
    undone_removed INTEGER,
    undone_kept    INTEGER
);
CREATE INDEX idx_data_import_practice ON data_import (practice_id, started_at DESC);
-- Two people importing the same list at once would each add it.
CREATE UNIQUE INDEX uq_data_import_running ON data_import (practice_id) WHERE status = 'RUNNING';

-- Every record an import wrote. record_stamp is the record's updated_at right after: when it has moved,
-- someone has worked on the record since, and undoing the import leaves it alone.
CREATE TABLE data_import_record (
    import_id      UUID         NOT NULL REFERENCES data_import (id) ON DELETE CASCADE,
    practice_id    UUID         NOT NULL,
    entity_type    VARCHAR(20)  NOT NULL,
    entity_id      UUID         NOT NULL,
    line           INTEGER      NOT NULL,
    created        BOOLEAN      NOT NULL,
    previous_value TEXT,
    record_stamp   TIMESTAMPTZ,
    PRIMARY KEY (import_id, entity_type, entity_id)
);

-- Importing is on by default for the roles that add patients by hand; a clinic that chose its own rights keeps
-- the same rule.
INSERT INTO role_permissions (practice_id, role, permission)
SELECT practice_id, role, 'DATA_IMPORT' FROM role_permissions WHERE permission = 'PATIENT_WRITE'
ON CONFLICT DO NOTHING;
