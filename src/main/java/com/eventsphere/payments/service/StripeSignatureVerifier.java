package com.eventsphere.payments.service;

import com.stripe.exception.SignatureVerificationException;
import com.stripe.model.Event;
import com.stripe.net.Webhook;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Accepts a webhook body only if Stripe signed it within the last five minutes (Policy 2.4). */
@Component
public class StripeSignatureVerifier {

    static final long TOLERANCE_SECONDS = 300;

    private final String webhookSecret;

    public StripeSignatureVerifier(@Value("${stripe.webhook.secret}") String webhookSecret) {
        if (webhookSecret == null || webhookSecret.isBlank()) {
            throw new IllegalStateException("STRIPE_WEBHOOK_SECRET must be set");
        }
        this.webhookSecret = webhookSecret.trim();
    }

    public Event verify(String payload, String signatureHeader) throws SignatureVerificationException {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new SignatureVerificationException("Missing Stripe-Signature header", null);
        }
        // constructEvent parses the JSON before it checks the signature, so check the signature
        // first: unauthenticated input must never reach the parser.
        Webhook.Signature.verifyHeader(payload, signatureHeader, webhookSecret, TOLERANCE_SECONDS);
        return Webhook.constructEvent(payload, signatureHeader, webhookSecret, TOLERANCE_SECONDS);
    }
}
