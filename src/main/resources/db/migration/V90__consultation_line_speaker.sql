-- The whole recording read again when the consultation ends (docs/CONSULTATION.md): its sentences sit
-- beside the ones heard live, which stay as they were heard.
--   source   LIVE: heard while recording. RETRANSCRIBED: from the finished recording.
--   speaker  DOCTOR or OTHER (patient, assistant, companion); null when nobody could tell.
-- Erased with the live lines: same table, same cascade.
ALTER TABLE consultation_transcript_lines ADD COLUMN source VARCHAR(16) NOT NULL DEFAULT 'LIVE'
    CHECK (source IN ('LIVE', 'RETRANSCRIBED'));
ALTER TABLE consultation_transcript_lines ADD COLUMN speaker VARCHAR(8) CHECK (speaker IN ('DOCTOR', 'OTHER'));
-- How long the recogniser took on the sentence; latency_ms is the whole wait, end of speech to verdict.
ALTER TABLE consultation_transcript_lines ADD COLUMN stt_ms INTEGER;

ALTER TABLE consultation_transcript_lines DROP CONSTRAINT uq_consultation_line_seq;
ALTER TABLE consultation_transcript_lines ADD CONSTRAINT uq_consultation_line_seq UNIQUE (consultation_id, source, seq);
