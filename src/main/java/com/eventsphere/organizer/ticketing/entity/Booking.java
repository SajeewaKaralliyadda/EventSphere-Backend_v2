package com.eventsphere.organizer.ticketing.entity;

import com.eventsphere.organizer.events.entity.Event;
import jakarta.persistence.*;
import org.hibernate.annotations.SQLDelete;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.annotations.Where;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "bookings")
@SQLDelete(sql = "UPDATE bookings SET deleted_at = CURRENT_TIMESTAMP WHERE id = ?")
@SQLRestriction("deleted_at IS NULL")
public class Booking {

    @Id
    @GeneratedValue
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "event_id", nullable = false)
    private Event event;

    @Column(name = "purchaser_id")
    private UUID purchaserId;

    @Column(name = "purchaser_email", nullable = false)
    private String purchaserEmail;

    @Column(name = "total_amount", nullable = false)
    private BigDecimal totalAmount;

    @Column(nullable = false)
    private String status;

    @Column(name = "stripe_payment_intent_id")
    private String stripePaymentIntentId;

    /** Free booking issued by an organizer (Policy 2.4); cannot be changed after creation. */
    @Column(name = "complimentary", updatable = false, columnDefinition = "boolean not null default false")
    private boolean complimentary;

    /** User who issued a complimentary booking; empty for bookings made by the purchaser. */
    @Column(name = "issued_by", updatable = false)
    private UUID issuedBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "payout_status")
    private BookingPayoutStatus payoutStatus = BookingPayoutStatus.UNACCOUNTED;

    @Column(name = "payout_id")
    private UUID payoutId;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at")
    private LocalDateTime updatedAt = LocalDateTime.now();

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    @PreUpdate
    public void setUpdatedAt() {
        this.updatedAt = LocalDateTime.now();
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public Event getEvent() { return event; }
    public void setEvent(Event event) { this.event = event; }
    public UUID getPurchaserId() { return purchaserId; }
    public void setPurchaserId(UUID purchaserId) { this.purchaserId = purchaserId; }
    public String getPurchaserEmail() { return purchaserEmail; }
    public void setPurchaserEmail(String purchaserEmail) { this.purchaserEmail = purchaserEmail; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public void setTotalAmount(BigDecimal totalAmount) { this.totalAmount = totalAmount; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getStripePaymentIntentId() { return stripePaymentIntentId; }
    public void setStripePaymentIntentId(String stripePaymentIntentId) { this.stripePaymentIntentId = stripePaymentIntentId; }
    public boolean isComplimentary() { return complimentary; }
    public UUID getIssuedBy() { return issuedBy; }
    /** Marks this new booking as complimentary: always zero-value, always attributed. */
    public void markComplimentary(UUID issuerId) {
        this.complimentary = true;
        this.issuedBy = java.util.Objects.requireNonNull(issuerId, "issuerId");
        this.totalAmount = BigDecimal.ZERO;
        this.stripePaymentIntentId = null;
    }
    public BookingPayoutStatus getPayoutStatus() { return payoutStatus; }
    public void setPayoutStatus(BookingPayoutStatus payoutStatus) { this.payoutStatus = payoutStatus; }
    public UUID getPayoutId() { return payoutId; }
    public void setPayoutId(UUID payoutId) { this.payoutId = payoutId; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
    public LocalDateTime getDeletedAt() { return deletedAt; }
    public void setDeletedAt(LocalDateTime deletedAt) { this.deletedAt = deletedAt; }
}
