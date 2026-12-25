package com.eventsphere.payments.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Who refunded what, when and why (Policy 2.4 statement 5, RSK-04).
 *
 * <p>The row is saved before Stripe is called, so money can never move without a record. After that
 * only the outcome and the Stripe references change; {@code V6__refund_payout_records.sql} makes the
 * database enforce this. The Stripe refund ID stays on the server (Policy 2.6).
 */
@Entity
@Table(name = "refund_records", uniqueConstraints = @UniqueConstraint(
        name = "uk_refund_records_stripe_refund_id", columnNames = "stripe_refund_id"))
public class RefundRecord {

    public enum Status { PENDING, SUCCEEDED, FAILED }

    /** Where the refund was started. Refunds made in the Stripe Dashboard have no EventSphere user. */
    public enum Source { EVENTSPHERE, STRIPE }

    @Id
    @GeneratedValue
    private UUID id;

    @Column(name = "booking_id", nullable = false, updatable = false)
    private UUID bookingId;

    @Column(nullable = false, updatable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, updatable = false, length = 10)
    private String currency;

    @Column(nullable = false, updatable = false, length = 500)
    private String reason;

    @Column(name = "issued_by", updatable = false)
    private UUID issuedBy;

    // Enums stored as text, as in PaymentEvent.
    @Column(nullable = false, updatable = false, length = 20)
    private String source;

    @Column(nullable = false, length = 20)
    private String status = Status.PENDING.name();

    @Column(name = "stripe_refund_id")
    private String stripeRefundId;

    /** The charge.refunded event in payment_events that confirmed this refund. */
    @Column(name = "stripe_event_id")
    private String stripeEventId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "completed_at")
    private Instant completedAt;

    protected RefundRecord() {
        // JPA
    }

    private RefundRecord(UUID bookingId, BigDecimal amount, String currency, String reason,
                         UUID issuedBy, Source source) {
        this.bookingId = bookingId;
        this.amount = amount;
        this.currency = currency;
        this.reason = reason;
        this.issuedBy = issuedBy;
        this.source = source.name();
    }

    public static RefundRecord issuedBy(UUID userId, UUID bookingId, BigDecimal amount,
                                        String currency, String reason) {
        return new RefundRecord(bookingId, amount, currency, reason, userId, Source.EVENTSPHERE);
    }

    public static RefundRecord madeInStripe(UUID bookingId, BigDecimal amount, String currency) {
        return new RefundRecord(bookingId, amount, currency,
                "Refund made in Stripe, outside EventSphere", null, Source.STRIPE);
    }

    public void succeed() {
        this.status = Status.SUCCEEDED.name();
        this.completedAt = Instant.now();
    }

    public void fail() {
        this.status = Status.FAILED.name();
        this.completedAt = Instant.now();
    }

    /** The references are written once; later calls keep the first value. */
    public void linkRefund(String refundId) {
        if (this.stripeRefundId == null) {
            this.stripeRefundId = refundId;
        }
    }

    public void linkEvent(String eventId) {
        if (this.stripeEventId == null) {
            this.stripeEventId = eventId;
        }
    }

    public UUID getId() { return id; }
    public UUID getBookingId() { return bookingId; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public String getReason() { return reason; }
    public UUID getIssuedBy() { return issuedBy; }
    public Source getSource() { return Source.valueOf(source); }
    public Status getStatus() { return Status.valueOf(status); }
    public String getStripeRefundId() { return stripeRefundId; }
    public String getStripeEventId() { return stripeEventId; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getCompletedAt() { return completedAt; }
}
