-- Dental cabinet Google Maps location URL for booking confirmation WhatsApp messages.
ALTER TABLE practices ADD COLUMN IF NOT EXISTS google_maps_url VARCHAR(500);
