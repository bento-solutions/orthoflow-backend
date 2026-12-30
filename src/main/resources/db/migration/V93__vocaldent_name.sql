-- The product is called Vocaldent. The notes of the ten assimilations (V57) are read on
-- screen and still said that their codes are OrthoFlow's own.
UPDATE ngap_acts SET notes = replace(notes, 'code interne OrthoFlow', 'code interne Vocaldent')
WHERE notes LIKE '%code interne OrthoFlow%';
