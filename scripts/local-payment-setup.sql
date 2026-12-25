-- Local test data for a Stripe test-mode payment and refund (RSK-04 / Policy 2.4).
-- FOR A LOCAL DATABASE ONLY: it refuses to run on a remote server.
--
-- Applies V4, V5 and V6, then creates one university, an approved organizer, an attendee and a
-- published event with a paid and a free ticket. Safe to run more than once.
--
-- Before running:
--   1. Start the backend once, so that Hibernate creates the tables.
--   2. Have two different Supabase accounts. The IDs are their Supabase user IDs. The accounts
--      themselves (e-mail, password) stay in Supabase and are not touched.
--
-- Usage, from the backend folder, on one line:
--   psql -U postgres -d eventsphere_db -v organizer_id=... -v organizer_email=...
--        -v attendee_id=... -v attendee_email=... -f scripts/local-payment-setup.sql

\set ON_ERROR_STOP on
\set QUIET on
SET client_min_messages = warning;

-- A missing value becomes empty and is reported by the check below.
\if :{?organizer_id}
\else
\set organizer_id ''
\endif
\if :{?organizer_email}
\else
\set organizer_email ''
\endif
\if :{?attendee_id}
\else
\set attendee_id ''
\endif
\if :{?attendee_email}
\else
\set attendee_email ''
\endif

-- psql variables are not visible inside DO blocks, so pass them on as session settings.
SELECT set_config('setup.organizer_id', lower(trim(:'organizer_id')), false)       AS s1,
       set_config('setup.organizer_email', lower(trim(:'organizer_email')), false) AS s2,
       set_config('setup.attendee_id', lower(trim(:'attendee_id')), false)         AS s3,
       set_config('setup.attendee_email', lower(trim(:'attendee_email')), false)   AS s4 \gset

-- Checks, before anything is changed ------------------------------------------------------------
DO $$
DECLARE
    uuid_format CONSTANT TEXT := '^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$';
    organizer TEXT := current_setting('setup.organizer_id');
    attendee  TEXT := current_setting('setup.attendee_id');
BEGIN
    IF inet_server_addr() IS NOT NULL
       AND NOT (inet_server_addr() <<= inet '127.0.0.0/8' OR inet_server_addr() = inet '::1') THEN
        RAISE EXCEPTION 'This script is for a local database only. Nothing was changed.';
    END IF;
    IF organizer !~ uuid_format OR attendee !~ uuid_format THEN
        RAISE EXCEPTION 'organizer_id and attendee_id must be Supabase user IDs (UUIDs). Nothing was changed.';
    END IF;
    IF organizer = attendee
       OR current_setting('setup.organizer_email') = current_setting('setup.attendee_email') THEN
        RAISE EXCEPTION 'The organizer and the attendee must be two different accounts. Nothing was changed.';
    END IF;
    IF current_setting('setup.organizer_email') !~ '^[^@ ]+@[^@ ]+$'
       OR current_setting('setup.attendee_email') !~ '^[^@ ]+@[^@ ]+$' THEN
        RAISE EXCEPTION 'organizer_email and attendee_email are required. Nothing was changed.';
    END IF;
    IF to_regclass('users') IS NULL OR to_regclass('bookings') IS NULL OR to_regclass('attendees') IS NULL THEN
        RAISE EXCEPTION 'Tables are missing. Start the backend once first. Nothing was changed.';
    END IF;
END;
$$;

-- Payment ledger, complimentary bookings, refund and payout records -------------------------------
\ir ../src/main/resources/V4__payment_events.sql
\ir ../src/main/resources/V5__complimentary_bookings.sql
\ir ../src/main/resources/V6__refund_payout_records.sql

-- Test data ---------------------------------------------------------------------------------------
BEGIN;

DO $$
DECLARE
    tenant       CONSTANT UUID := '5e700000-0000-4000-8000-000000000001';
    test_event   CONSTANT UUID := '5e700000-0000-4000-8000-000000000002';
    organizer_user UUID := current_setting('setup.organizer_id')::uuid;
    attendee_user  UUID := current_setting('setup.attendee_id')::uuid;
    organizer_row  UUID;
BEGIN
    INSERT INTO tenants (id, name, domain, active)
    VALUES (tenant, 'Payment Test University', 'payment-test.example', TRUE)
    ON CONFLICT (id) DO NOTHING;

    INSERT INTO users (id, email, full_name, role, status, tenant_id, marketing_emails_enabled)
    VALUES (organizer_user, current_setting('setup.organizer_email'), 'Test Organizer',
            'ORGANIZER', 'ACTIVE', tenant, FALSE),
           (attendee_user, current_setting('setup.attendee_email'), 'Test Attendee',
            'ATTENDEE', 'ACTIVE', NULL, FALSE)
    ON CONFLICT (id) DO UPDATE
        SET email = EXCLUDED.email, role = EXCLUDED.role, status = EXCLUDED.status, tenant_id = EXCLUDED.tenant_id;

    INSERT INTO organizer_profiles (id, user_id, club_name, approval_status)
    VALUES (gen_random_uuid(), organizer_user, 'Payment Test Club', 'APPROVED')
    ON CONFLICT (user_id) DO UPDATE SET approval_status = 'APPROVED';

    INSERT INTO attendee_profiles (id, user_id, address, is_student)
    VALUES (gen_random_uuid(), attendee_user, '1 Test Road', FALSE)
    ON CONFLICT (user_id) DO NOTHING;

    SELECT id INTO organizer_row FROM organizers
    WHERE user_id = organizer_user AND deleted_at IS NULL LIMIT 1;
    IF organizer_row IS NULL THEN
        INSERT INTO organizers (id, user_id, tenant_id, organization_name, contact_email, created_at, updated_at)
        VALUES (gen_random_uuid(), organizer_user, tenant, 'Payment Test Club',
                current_setting('setup.organizer_email'), now(), now())
        RETURNING id INTO organizer_row;
    END IF;

    INSERT INTO events (id, organizer_id, tenant_id, title, description, category, event_date, location,
                        total_capacity, status, created_at, updated_at)
    VALUES (test_event, organizer_row, tenant, 'Stripe Payment Test', 'Local test event for RSK-04.',
            'Technology', now() + INTERVAL '30 days', 'Test Hall', 100, 'PUBLISHED', now(), now())
    ON CONFLICT (id) DO UPDATE
        SET organizer_id = EXCLUDED.organizer_id, event_date = EXCLUDED.event_date,
            status = 'PUBLISHED', deleted_at = NULL;

    INSERT INTO ticket_tiers (id, event_id, name, price, capacity, created_at, updated_at)
    VALUES ('5e700000-0000-4000-8000-000000000003', test_event, 'Standard', 1500.00, 80, now(), now()),
           ('5e700000-0000-4000-8000-000000000004', test_event, 'Free', 0.00, 20, now(), now())
    ON CONFLICT (id) DO NOTHING;
END;
$$;

COMMIT;

\echo
\echo 'Setup complete. Sign in as the attendee and buy a Standard ticket (Rs. 1500) at:'
\echo '  http://localhost:3000/events/5e700000-0000-4000-8000-000000000002'
\echo 'Then sign in as the organizer and refund it at:'
\echo '  http://localhost:3000/organizer/refunds'
