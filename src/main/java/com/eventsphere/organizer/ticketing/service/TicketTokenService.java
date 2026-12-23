package com.eventsphere.organizer.ticketing.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Policy 2.3 (RSK-03): signs and verifies QR ticket payloads with HMAC-SHA256.
 *
 * <p>Token format: {@code <keyVersion>.<base64url(ticketId|eventId|issuedAtEpochSeconds)>.<base64url(hmac)>}
 *
 * <p>Unsigned plain-text QR codes (raw UUIDs or {@code TICKET:...}) are rejected before any
 * database lookup, and signatures are compared in constant time with {@link MessageDigest#isEqual}.
 */
@Service
public class TicketTokenService {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final int MIN_KEY_BYTES = 32; // 256 bits (Policy 2.3 statement 6)

    private final byte[] signingKeyBytes;
    private final String keyVersion;

    public TicketTokenService(
            @Value("${eventsphere.ticket.signing-key}") String signingKey,
            @Value("${eventsphere.ticket.key-version:v1}") String keyVersion) {
        if (signingKey == null || signingKey.isBlank()) {
            throw new IllegalStateException(
                    "TICKET_SIGNING_KEY is required and must not be blank (Policy 2.3)");
        }
        byte[] raw = signingKey.getBytes(StandardCharsets.UTF_8);
        if (raw.length < MIN_KEY_BYTES) {
            throw new IllegalStateException(
                    "TICKET_SIGNING_KEY must be at least 256 bits (32 bytes) (Policy 2.3)");
        }
        this.signingKeyBytes = raw.clone();
        this.keyVersion = (keyVersion == null || keyVersion.isBlank()) ? "v1" : keyVersion.trim();
    }

    /**
     * Generates a signed QR payload for the given ticket.
     */
    public String sign(UUID ticketId, UUID eventId, Instant issuedAt) {
        if (ticketId == null || eventId == null || issuedAt == null) {
            throw new IllegalArgumentException("ticketId, eventId, and issuedAt are required");
        }
        String rawPayload = ticketId + "|" + eventId + "|" + issuedAt.getEpochSecond();
        String encodedPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(rawPayload.getBytes(StandardCharsets.UTF_8));
        String signingInput = keyVersion + "." + encodedPayload;
        byte[] mac = computeHmac(signingInput);
        String encodedMac = Base64.getUrlEncoder().withoutPadding().encodeToString(mac);
        return signingInput + "." + encodedMac;
    }

    /**
     * Verifies a signed QR token in constant time before any database lookup.
     *
     * @throws IllegalArgumentException if the token is missing, unsigned, malformed, uses an
     *                                  unknown key version, or has an invalid signature.
     */
    public VerifiedTicketToken verify(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("Invalid ticket token.");
        }
        String trimmed = token.trim();
        String[] parts = trimmed.split("\\.");
        if (parts.length != 3) {
            throw new IllegalArgumentException("Invalid or unsigned ticket token.");
        }

        String version = parts[0];
        String encodedPayload = parts[1];
        String encodedSig = parts[2];

        if (!keyVersion.equals(version)) {
            throw new IllegalArgumentException("Unsupported ticket key version.");
        }

        byte[] providedSig;
        try {
            providedSig = Base64.getUrlDecoder().decode(encodedSig);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid ticket signature encoding.");
        }

        byte[] expectedSig = computeHmac(version + "." + encodedPayload);
        if (!MessageDigest.isEqual(expectedSig, providedSig)) {
            throw new IllegalArgumentException("Invalid ticket signature.");
        }

        String decodedPayload;
        try {
            decodedPayload = new String(Base64.getUrlDecoder().decode(encodedPayload), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid ticket payload encoding.");
        }

        String[] fields = decodedPayload.split("\\|");
        if (fields.length != 3) {
            throw new IllegalArgumentException("Malformed ticket payload.");
        }

        try {
            UUID ticketId = UUID.fromString(fields[0]);
            UUID eventId = UUID.fromString(fields[1]);
            Instant issuedAt = Instant.ofEpochSecond(Long.parseLong(fields[2]));
            return new VerifiedTicketToken(version, ticketId, eventId, issuedAt);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Malformed ticket payload fields.");
        }
    }

    private byte[] computeHmac(String data) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(signingKeyBytes, HMAC_ALGORITHM));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Unable to compute ticket HMAC-SHA256", e);
        }
    }

    public record VerifiedTicketToken(
            String keyVersion,
            UUID ticketId,
            UUID eventId,
            Instant issuedAt
    ) {}
}
