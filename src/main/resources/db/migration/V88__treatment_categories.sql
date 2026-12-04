-- V88__treatment_categories.sql
-- The clinic's own treatment types (Restorative, Endodontics, Surgery...), which the doctors add
-- themselves. A treatment names its type in treatments.category, as before: retrocession overrides
-- and the procedures report already read that column. General/Specific (V87) stays a property of
-- the treatment, not a type.

CREATE TABLE treatment_categories (
    id          UUID         PRIMARY KEY,
    practice_id UUID         NOT NULL REFERENCES practices(id) ON DELETE CASCADE,
    name        VARCHAR(50)  NOT NULL,
    sort_order  INT          NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_treatment_categories_name ON treatment_categories (practice_id, lower(name));

-- Every type a treatment already carries becomes one of the clinic's types.
INSERT INTO treatment_categories (id, practice_id, name, sort_order)
SELECT gen_random_uuid(), practice_id, name, (row_number() OVER (PARTITION BY practice_id ORDER BY lower(name)))::int
FROM (
    SELECT DISTINCT ON (practice_id, lower(trim(category))) practice_id, left(trim(category), 50) AS name
    FROM treatments
    WHERE category IS NOT NULL AND trim(category) <> ''
    ORDER BY practice_id, lower(trim(category)), trim(category)
) existing;

-- Scaling and whitening apply to the whole mouth: General by default, also when V87 ran before
-- these treatments were added.
UPDATE treatments
SET type = 'GENERAL'
WHERE type <> 'GENERAL'
  AND (lower(code) LIKE '%detart%' OR lower(name) LIKE '%détart%' OR lower(name) LIKE '%detart%'
       OR lower(name) LIKE '%scaling%' OR lower(name) LIKE '%blanchi%' OR lower(name) LIKE '%whitening%');
