package com.eventsphere.payments;

import com.stripe.net.Webhook;

import java.time.Instant;
import java.util.UUID;

/** Builds Stripe webhook bodies and signatures for the tests. */
final class StripeTestEvents {

    /** Random for every run, so no key-like constant is committed. */
    static final String WEBHOOK_SECRET = "test-" + UUID.randomUUID();

    private StripeTestEvents() {
    }

    static String signature(String payload, String secret, Instant signedAt) throws Exception {
        long timestamp = signedAt.getEpochSecond();
        return "t=" + timestamp + ",v1="
                + Webhook.Util.computeHmacSha256(secret, timestamp + "." + payload);
    }

    /** A paid checkout for Rs. 1500.00 unless a field is changed. */
    static final class Checkout {
        String eventId = "evt_" + UUID.randomUUID();
        String type = "checkout.session.completed";
        String apiVersion = "2023-10-16";
        String sessionId = "cs_test_" + UUID.randomUUID();
        String bookingRef;
        String purchaserId;
        String paymentStatus = "paid";
        String currency = "lkr";
        long amount = 150_000;

        Checkout(UUID bookingId, UUID purchaserId) {
            this.bookingRef = String.valueOf(bookingId);
            this.purchaserId = String.valueOf(purchaserId);
        }

        String json() {
            return """
                    {"id":"%s","object":"event","api_version":"%s","created":1766600000,"type":"%s",
                     "data":{"object":{"id":"%s","object":"checkout.session","client_reference_id":"%s",
                     "payment_intent":"pi_test_1","payment_status":"%s","currency":"%s","amount_total":%d,
                     "metadata":{"purchaser_id":"%s"}}}}
                    """.formatted(eventId, apiVersion, type, sessionId, bookingRef,
                    paymentStatus, currency, amount, purchaserId);
        }
    }
}
