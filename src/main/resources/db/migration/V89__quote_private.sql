-- A devis its author keeps to themselves: only the user who wrote it and the admins read it.
ALTER TABLE quotes ADD COLUMN is_private BOOLEAN NOT NULL DEFAULT FALSE;
