package com.eventsphere.payments.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.util.UUID;

/**
 * Append-only ledger of signature-verified Stripe events (Policy 2.4, RSK-04).
 *
 * <p>There are no setters and Hibernate never issues an UPDATE for it. The database enforces the
 * same rule with a trigger: see {@code V4__payment_events.sql}. It holds no names, e-mails or card
 * data; the payload itself is kept only as a SHA-256 hash.
 */
@Entity
@Immutable
@Table(name = "payment_events", uniqueConstraints = @UniqueConstraint(
        name = "uk_payment_events_stripe_event_id", columnNames = "stripe_event_id"))
public class PaymentEvent {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(name = "stripe_event_id", nullable = false, updatable = false)
    private String stripeEventId;

    @Column(name = "event_type", nullable = false, updatable = false, length = 100)
    private String eventType;

    /** Booking reference as claimed by the event; not a foreign key, so rejected claims are kept too. */
    @Column(name = "booking_id", updatable = false)
    private UUID bookingId;

    @Column(name = "checkout_session_id", updatable = false)
    private String checkoutSessionId;

    @Column(name = "payment_intent_id", updatable = false)
    private String paymentIntentId;

    @Column(name = "payment_status", updatable = false, length = 50)
    private String paymentStatus;

    /** Amount in the smallest currency unit, exactly as Stripe reported it. */
    @Column(name = "amount_minor", updatable = false)
    private Long amountMinor;

    @Column(name = "currency", updatable = false, length = 10)
    private String currency;

    @Column(name = "payload_sha256", nullable = false, updatable = false, length = 64)
    private String payloadSha256;

    // Stored as text: Hibernate would add a CHECK constraint for an enum that ddl-auto never extends.
    @Column(name = "outcome", nullable = false, updatable = false, length = 50)
    private String outcome;

    @Column(name = "stripe_created_at", updatable = false)
    private Instant stripeCreatedAt;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    protected PaymentEvent() {
        // JPA
    }

    public PaymentEvent(String stripeEventId, String eventType, Instant stripeCreatedAt,
                        String payloadSha256, PaymentEventOutcome outcome, PaymentDetails details) {
        this.stripeEventId = stripeEventId;
        this.eventType = eventType;
        this.stripeCreatedAt = stripeCreatedAt;
        this.payloadSha256 = payloadSha256;
        this.outcome = outcome.name();
        this.receivedAt = Instant.now();
        if (details != null) {
            this.bookingId = details.bookingId();
            this.checkoutSessionId = details.checkoutSessionId();
            this.paymentIntentId = details.paymentIntentId();
            this.paymentStatus = details.paymentStatus();
            this.amountMinor = details.amountMinor();
            this.currency = details.currency();
        }
    }

    /** Payment facts copied from a Checkout Session; absent for other event types. */
    public record PaymentDetails(UUID bookingId, String checkoutSessionId, String paymentIntentId,
                                 String paymentStatus, Long amountMinor, String currency) {
    }

    public UUID getId() { return id; }
    public String getStripeEventId() { return stripeEventId; }
    public String getEventType() { return eventType; }
    public UUID getBookingId() { return bookingId; }
    public String getCheckoutSessionId() { return checkoutSessionId; }
    public String getPaymentIntentId() { return paymentIntentId; }
    public String getPaymentStatus() { return paymentStatus; }
    public Long getAmountMinor() { return amountMinor; }
    public String getCurrency() { return currency; }
    public String getPayloadSha256() { return payloadSha256; }
    public PaymentEventOutcome getOutcome() { return PaymentEventOutcome.valueOf(outcome); }
    public Instant getStripeCreatedAt() { return stripeCreatedAt; }
    public Instant getReceivedAt() { return receivedAt; }
}
