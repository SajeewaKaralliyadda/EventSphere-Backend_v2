package com.eventsphere.organizer.ticketing.dto;

import com.eventsphere.organizer.ticketing.entity.Booking;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Read-only projection of a Booking entity (without attendees — use ReceiptPreviewResponse for full detail).
 *
 * <p>RSK-06 note: this projection is only ever returned to the event's own organizer (guarded by
 * {@code @authz.ownsEvent}/{@code ownsBooking}). {@code purchaserEmail} is retained as accepted
 * disclosure to the event owner, who needs it to run the guest list and refunds. {@code
 * stripePaymentIntentId} is retained because the organizer UI uses it to gate the refund action;
 * a follow-up should replace it with a boolean {@code refundable} flag so the raw Stripe id never
 * leaves the server (requires a coordinated frontend change — out of scope for the backend-only PR).
 */
public record BookingResponse(
        UUID id,
        UUID eventId,
        String eventTitle,
        UUID purchaserId,
        String purchaserEmail,
        BigDecimal totalAmount,
        String status,
        String stripePaymentIntentId,
        boolean complimentary,
        UUID issuedBy,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public static BookingResponse from(Booking b) {
        return new BookingResponse(
                b.getId(),
                b.getEvent().getId(),
                b.getEvent().getTitle(),
                b.getPurchaserId(),
                b.getPurchaserEmail(),
                b.getTotalAmount(),
                b.getStatus(),
                b.getStripePaymentIntentId(),
                b.isComplimentary(),
                b.getIssuedBy(),
                b.getCreatedAt(),
                b.getUpdatedAt()
        );
    }
}
