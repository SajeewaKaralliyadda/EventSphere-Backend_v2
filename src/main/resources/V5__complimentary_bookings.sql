-- V5: RSK-04 / Policy 2.4 - organizer-issued bookings are zero-value, flagged and attributed
-- Run manually against the database (project uses ddl-auto:update for JPA entities).
-- Hibernate can add the columns, but NOT the constraint below, so this script is always needed.
-- Safe to run more than once.

ALTER TABLE bookings ADD COLUMN IF NOT EXISTS complimentary BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE bookings ADD COLUMN IF NOT EXISTS issued_by UUID; -- the organizer or co-organizer who issued it

ALTER TABLE bookings DROP CONSTRAINT IF EXISTS ck_bookings_complimentary;
ALTER TABLE bookings ADD CONSTRAINT ck_bookings_complimentary
    CHECK (NOT complimentary
           OR (total_amount = 0 AND issued_by IS NOT NULL AND stripe_payment_intent_id IS NULL));
