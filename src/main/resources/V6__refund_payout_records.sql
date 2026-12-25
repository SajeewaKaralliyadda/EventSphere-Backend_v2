-- V6: RSK-04 / Policy 2.4 statement 5 - attributable refunds and payouts, soft delete only
-- Run manually against the database (project uses ddl-auto:update for JPA entities).
-- Hibernate can create the table and columns, but NOT the triggers and constraints below, so this
-- script is always needed. Start the application once first: it creates the payout tables.
-- Safe to run more than once.

-- Refund records -----------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS refund_records (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    booking_id       UUID NOT NULL,
    amount           NUMERIC(12, 2) NOT NULL,
    currency         VARCHAR(10) NOT NULL,
    reason           VARCHAR(500) NOT NULL,
    issued_by        UUID,                  -- empty only for refunds made directly in Stripe
    source           VARCHAR(20) NOT NULL,  -- EVENTSPHERE, STRIPE
    status           VARCHAR(20) NOT NULL,  -- PENDING, SUCCEEDED, FAILED
    stripe_refund_id VARCHAR(255),
    stripe_event_id  VARCHAR(255),
    created_at       TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at     TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uk_refund_records_stripe_refund_id UNIQUE (stripe_refund_id)
);

CREATE INDEX IF NOT EXISTS idx_refund_records_booking_id ON refund_records (booking_id);

ALTER TABLE refund_records DROP CONSTRAINT IF EXISTS ck_refund_records_attributed;
ALTER TABLE refund_records ADD CONSTRAINT ck_refund_records_attributed
    CHECK (amount > 0 AND btrim(reason) <> '' AND (issued_by IS NOT NULL OR source = 'STRIPE'));

-- Who, why and how much never change; the outcome and Stripe references are written once.
CREATE OR REPLACE FUNCTION refund_records_protect() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP <> 'UPDATE' THEN
        RAISE EXCEPTION 'refund_records: % is not allowed', TG_OP USING ERRCODE = 'insufficient_privilege';
    END IF;
    IF (NEW.id, NEW.booking_id, NEW.amount, NEW.currency, NEW.reason, NEW.issued_by, NEW.source, NEW.created_at)
       IS DISTINCT FROM
       (OLD.id, OLD.booking_id, OLD.amount, OLD.currency, OLD.reason, OLD.issued_by, OLD.source, OLD.created_at)
       OR (OLD.status <> 'PENDING' AND NEW.status <> OLD.status)
       OR (OLD.completed_at IS NOT NULL AND NEW.completed_at IS DISTINCT FROM OLD.completed_at)
       OR (OLD.stripe_refund_id IS NOT NULL AND NEW.stripe_refund_id IS DISTINCT FROM OLD.stripe_refund_id)
       OR (OLD.stripe_event_id IS NOT NULL AND NEW.stripe_event_id IS DISTINCT FROM OLD.stripe_event_id) THEN
        RAISE EXCEPTION 'refund_records: recorded facts cannot be changed' USING ERRCODE = 'insufficient_privilege';
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_refund_records_update ON refund_records;
CREATE TRIGGER trg_refund_records_update BEFORE UPDATE ON refund_records
    FOR EACH ROW EXECUTE FUNCTION refund_records_protect();
DROP TRIGGER IF EXISTS trg_refund_records_delete ON refund_records;
CREATE TRIGGER trg_refund_records_delete BEFORE DELETE OR TRUNCATE ON refund_records
    FOR EACH STATEMENT EXECUTE FUNCTION refund_records_protect();

REVOKE ALL ON refund_records FROM PUBLIC;

-- Keep the table out of the Supabase REST API, as in V4.
DO $$
DECLARE
    api_role TEXT;
BEGIN
    FOREACH api_role IN ARRAY ARRAY['anon', 'authenticated'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = api_role) THEN
            EXECUTE format('REVOKE ALL ON refund_records FROM %I', api_role);
        END IF;
    END LOOP;
END;
$$;

-- Tickets: refunded rows are kept, soft-deleted and marked ------------------------------------------
ALTER TABLE attendees ADD COLUMN IF NOT EXISTS status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE';

UPDATE attendees a SET status = 'REFUNDED'
FROM bookings b
WHERE a.booking_id = b.id AND b.status = 'REFUNDED' AND a.deleted_at IS NOT NULL AND a.status = 'ACTIVE';

-- Payouts -------------------------------------------------------------------------------------------
ALTER TABLE IF EXISTS payouts ADD COLUMN IF NOT EXISTS paid_by UUID;
ALTER TABLE IF EXISTS payouts ADD COLUMN IF NOT EXISTS paid_at TIMESTAMP WITHOUT TIME ZONE;
ALTER TABLE IF EXISTS payouts ADD COLUMN IF NOT EXISTS payment_reason VARCHAR(500);

ALTER TABLE IF EXISTS organizer_payouts ADD COLUMN IF NOT EXISTS paid_by UUID;
ALTER TABLE IF EXISTS organizer_payouts ADD COLUMN IF NOT EXISTS transaction_ref VARCHAR(128);
ALTER TABLE IF EXISTS organizer_payouts ADD COLUMN IF NOT EXISTS payment_reason VARCHAR(500);

-- NOT VALID: payouts paid before this change have no actor, and that must stay visible rather than be
-- filled in. The rule applies to every row written from now on.
ALTER TABLE IF EXISTS payouts DROP CONSTRAINT IF EXISTS ck_payouts_paid_attributed;
ALTER TABLE IF EXISTS payouts ADD CONSTRAINT ck_payouts_paid_attributed
    CHECK (status <> 'PAID' OR (paid_by IS NOT NULL AND paid_at IS NOT NULL
           AND transaction_ref IS NOT NULL AND payment_reason IS NOT NULL)) NOT VALID;

ALTER TABLE IF EXISTS organizer_payouts DROP CONSTRAINT IF EXISTS ck_organizer_payouts_paid_attributed;
ALTER TABLE IF EXISTS organizer_payouts ADD CONSTRAINT ck_organizer_payouts_paid_attributed
    CHECK (status <> 'PAID' OR (paid_by IS NOT NULL AND paid_at IS NOT NULL
           AND transaction_ref IS NOT NULL AND payment_reason IS NOT NULL)) NOT VALID;
