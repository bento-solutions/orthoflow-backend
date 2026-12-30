-- Hands-free use of the assistant: what it may do without asking first (AssistantService.runsAlone).
-- ASK: nothing. STANDARD: the clinic's own reversible work. FULL: also documents and reminders to one patient.
ALTER TABLE assistant_settings
    ADD COLUMN hands_free_autonomy VARCHAR(10) NOT NULL DEFAULT 'STANDARD'
        CHECK (hands_free_autonomy IN ('ASK', 'STANDARD', 'FULL'));
