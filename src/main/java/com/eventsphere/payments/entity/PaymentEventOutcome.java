package com.eventsphere.payments.entity;

/** What EventSphere did with a verified Stripe event. Stored in the ledger next to the event. */
public enum PaymentEventOutcome {
    /** Payment reconciled; the booking moved from PENDING_PAYMENT to CONFIRMED. */
    CONFIRMED,
    /** Payment reconciled, but the booking was no longer waiting for payment. */
    ALREADY_PROCESSED,
    /** Checkout finished but the money has not arrived yet (delayed payment methods). */
    NOT_PAID,
    /** A refund issued through EventSphere, confirmed by Stripe. */
    REFUND_CONFIRMED,
    /** A refund made directly in Stripe; recorded without an EventSphere user. */
    REFUND_EXTERNAL,
    /** Event type that does not change a booking. */
    IGNORED,
    REJECTED_BOOKING_NOT_FOUND,
    REJECTED_AMOUNT_MISMATCH,
    REJECTED_CURRENCY_MISMATCH,
    REJECTED_PURCHASER_MISMATCH,
    REJECTED_SESSION_MISMATCH;

    public boolean isRejected() {
        return name().startsWith("REJECTED_");
    }
}
