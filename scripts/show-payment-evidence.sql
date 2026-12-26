-- Shows the RSK-04 / Policy 2.4 evidence for the latest bookings. Read-only.
-- Usage: psql -U postgres -d eventsphere_db -f scripts/show-payment-evidence.sql

\echo 'Bookings'
SELECT id, total_amount, status, complimentary, issued_by, created_at
FROM bookings ORDER BY created_at DESC LIMIT 5;

\echo 'Stripe events (payment_events)'
SELECT received_at, event_type, outcome, amount_minor, currency, booking_id, left(payload_sha256, 12) AS payload_hash
FROM payment_events ORDER BY received_at DESC LIMIT 10;

\echo 'Refunds (refund_records)'
SELECT r.created_at, r.booking_id, r.amount, r.status, r.source, u.full_name AS issued_by, r.reason,
       r.stripe_refund_id IS NOT NULL AS has_stripe_id, r.stripe_event_id IS NOT NULL AS confirmed_by_webhook
FROM refund_records r LEFT JOIN users u ON u.id = r.issued_by
ORDER BY r.created_at DESC LIMIT 5;

\echo 'Tickets'
SELECT id, booking_id, status, deleted_at IS NOT NULL AS soft_deleted
FROM attendees ORDER BY created_at DESC LIMIT 5;
