-- V87__treatment_type.sql
-- Add treatment types: GENERAL (applies to all teeth, e.g. detartrage) vs SPECIFIC (applies to specific teeth)

ALTER TABLE treatments ADD COLUMN IF NOT EXISTS type VARCHAR(20) NOT NULL DEFAULT 'SPECIFIC';

-- Backfill general treatments (e.g. detartrage, blanchiment) to GENERAL
UPDATE treatments
SET type = 'GENERAL'
WHERE lower(code) LIKE '%detart%'
   OR lower(name) LIKE '%détart%'
   OR lower(name) LIKE '%detart%'
   OR lower(name) LIKE '%blanchi%';
