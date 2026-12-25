-- V4: RSK-04 / Policy 2.4 - append-only ledger of verified Stripe events
-- Run manually against the database (project uses ddl-auto:update for JPA entities).
-- Hibernate can create the table, but NOT the protection below, so this script is always needed.
-- Safe to run more than once, before or after the application has created the table.

CREATE TABLE IF NOT EXISTS payment_events (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    stripe_event_id     VARCHAR(255) NOT NULL,
    event_type          VARCHAR(100) NOT NULL,
    booking_id          UUID,          -- as claimed by the event; no foreign key, rejected claims are kept
    checkout_session_id VARCHAR(255),
    payment_intent_id   VARCHAR(255),
    payment_status      VARCHAR(50),
    amount_minor        BIGINT,        -- smallest currency unit, as reported by Stripe
    currency            VARCHAR(10),
    payload_sha256      VARCHAR(64) NOT NULL,
    outcome             VARCHAR(50) NOT NULL,
    stripe_created_at   TIMESTAMP WITH TIME ZONE,
    received_at         TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_payment_events_stripe_event_id UNIQUE (stripe_event_id)
);

CREATE INDEX IF NOT EXISTS idx_payment_events_booking_id ON payment_events (booking_id);
CREATE INDEX IF NOT EXISTS idx_payment_events_checkout_session_id ON payment_events (checkout_session_id);

-- The application connects as the table owner, and an owner keeps its rights after a REVOKE.
-- A trigger stops the owner as well.
CREATE OR REPLACE FUNCTION payment_events_append_only() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'payment_events is append-only: % is not allowed', TG_OP
        USING ERRCODE = 'insufficient_privilege';
END;
$$;

DROP TRIGGER IF EXISTS trg_payment_events_append_only ON payment_events;
CREATE TRIGGER trg_payment_events_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON payment_events
    FOR EACH STATEMENT EXECUTE FUNCTION payment_events_append_only();

REVOKE ALL ON payment_events FROM PUBLIC;

-- Supabase exposes the public schema over its REST API through these roles; keep the ledger out of it.
DO $$
DECLARE
    api_role TEXT;
BEGIN
    FOREACH api_role IN ARRAY ARRAY['anon', 'authenticated'] LOOP
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = api_role) THEN
            EXECUTE format('REVOKE ALL ON payment_events FROM %I', api_role);
        END IF;
    END LOOP;
END;
$$;
