package com.eventsphere.organizer.ticketing.service;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Policy 2.3 statements 1, 2, 6 (RSK-03): HMAC-SHA256 QR ticket signing and constant-time verification.
 */
class TicketTokenServiceTest {

    private static final String VALID_KEY = "test-ticket-signing-key-at-least-32-bytes-long";
    private static final String OTHER_KEY = "different-ticket-signing-key-32-bytes-long-abc";

    private final TicketTokenService service = new TicketTokenService(VALID_KEY, "v1");

    @Test
    void signAndVerifyRoundTrip() {
        UUID ticketId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        Instant issuedAt = Instant.ofEpochSecond(1_760_000_000L);

        String token = service.sign(ticketId, eventId, issuedAt);
        assertThat(token).startsWith("v1.");

        TicketTokenService.VerifiedTicketToken verified = service.verify(token);
        assertThat(verified.keyVersion()).isEqualTo("v1");
        assertThat(verified.ticketId()).isEqualTo(ticketId);
        assertThat(verified.eventId()).isEqualTo(eventId);
        assertThat(verified.issuedAt()).isEqualTo(issuedAt);
    }

    @Test
    void alteredSignatureCharacterIsRejected() {
        String token = service.sign(UUID.randomUUID(), UUID.randomUUID(), Instant.now());
        char last = token.charAt(token.length() - 1);
        char flipped = (last == 'A') ? 'B' : 'A';
        String tampered = token.substring(0, token.length() - 1) + flipped;

        assertThatThrownBy(() -> service.verify(tampered))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void alteredPayloadCharacterIsRejected() {
        String token = service.sign(UUID.randomUUID(), UUID.randomUUID(), Instant.now());
        String[] parts = token.split("\\.");
        char first = parts[1].charAt(0);
        char flipped = (first == 'A') ? 'B' : 'A';
        String tampered = parts[0] + "." + flipped + parts[1].substring(1) + "." + parts[2];

        assertThatThrownBy(() -> service.verify(tampered))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unsignedPlainTextQrAndRawUuidAreRejected() {
        UUID ticketId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        UUID tierId = UUID.randomUUID();

        String legacyQr = "TICKET:" + ticketId + "|EVENT:" + eventId + "|TIER:" + tierId;
        assertThatThrownBy(() -> service.verify(legacyQr))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> service.verify(ticketId.toString()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void tokenSignedWithDifferentKeyIsRejected() {
        TicketTokenService otherService = new TicketTokenService(OTHER_KEY, "v1");
        String token = otherService.sign(UUID.randomUUID(), UUID.randomUUID(), Instant.now());

        assertThatThrownBy(() -> service.verify(token))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void keyShorterThan256BitsFailsFast() {
        assertThatThrownBy(() -> new TicketTokenService("too-short-key", "v1"))
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> new TicketTokenService("   ", "v1"))
                .isInstanceOf(IllegalStateException.class);
    }
}
