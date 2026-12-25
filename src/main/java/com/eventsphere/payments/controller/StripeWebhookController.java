package com.eventsphere.payments.controller;

import com.eventsphere.payments.service.StripeSignatureVerifier;
import com.eventsphere.payments.service.StripeWebhookService;
import com.stripe.exception.EventDataObjectDeserializationException;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.model.Event;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Receives payment events from Stripe (Policy 2.4, RSK-04). Stripe has no user token, so the route
 * is public in SecurityConfig and the signature is the authentication.
 */
@RestController
public class StripeWebhookController {

    public static final String PATH = "/api/v1/stripe/webhook";
    static final int MAX_PAYLOAD_BYTES = 512 * 1024;

    private static final Logger log = LoggerFactory.getLogger(StripeWebhookController.class);

    private final StripeSignatureVerifier signatureVerifier;
    private final StripeWebhookService webhookService;

    public StripeWebhookController(StripeSignatureVerifier signatureVerifier,
                                   StripeWebhookService webhookService) {
        this.signatureVerifier = signatureVerifier;
        this.webhookService = webhookService;
    }

    /** 200 = recorded or already recorded, 400 = not signed by Stripe, 5xx = Stripe should retry. */
    @PostMapping(PATH)
    public ResponseEntity<Void> receive(
            HttpServletRequest request,
            @RequestHeader(name = "Stripe-Signature", required = false) String signature)
            throws IOException, EventDataObjectDeserializationException {

        // Anyone can call this route, so never buffer an unlimited body.
        byte[] body = request.getInputStream().readNBytes(MAX_PAYLOAD_BYTES + 1);
        if (body.length > MAX_PAYLOAD_BYTES) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
        }
        String payload = new String(body, StandardCharsets.UTF_8);

        Event event;
        try {
            event = signatureVerifier.verify(payload, signature);
        } catch (SignatureVerificationException ex) {
            log.warn("Rejected a Stripe webhook call with a missing, invalid or expired signature");
            return ResponseEntity.badRequest().build();
        }

        try {
            webhookService.process(event, payload);
        } catch (DataIntegrityViolationException ex) {
            // The same event arrived twice at once and the other copy won; this one was rolled back.
            if (!webhookService.isRecorded(event.getId())) {
                throw ex;
            }
            log.info("Stripe event {} was recorded by a parallel delivery", event.getId());
        }
        return ResponseEntity.ok().build();
    }
}
