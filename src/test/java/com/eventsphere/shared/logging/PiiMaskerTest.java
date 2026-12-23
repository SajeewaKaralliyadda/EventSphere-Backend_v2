package com.eventsphere.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * RSK-06 verification — the masker removes PII and secrets from log text while leaving
 * ordinary content intact.
 */
class PiiMaskerTest {

    @Test
    void masksEmailKeepingFirstCharAndDomain() {
        assertThat(PiiMasker.mask("Handling event for email: nimal.perera@uom.lk"))
                .isEqualTo("Handling event for email: n***@uom.lk")
                .doesNotContain("nimal.perera@uom.lk");
    }

    @Test
    void masksJwt() {
        String jwt = "eyJhbGciOiJFUzI1NiJ9.eyJzdWIiOiIxMjMifQ.c2lnbmF0dXJlX2hlcmU";
        assertThat(PiiMasker.mask("Authorization: Bearer " + jwt))
                .isEqualTo("Authorization: Bearer ***JWT***")
                .doesNotContain(jwt);
    }

    @Test
    void masksStripeIdentifiersKeepingPrefix() {
        assertThat(PiiMasker.mask("confirmed pi_3PqR8s2eZvKYlo2C0abcDEFG"))
                .isEqualTo("confirmed pi_***");
        assertThat(PiiMasker.mask("session cs_test_a1B2c3D4e5F6g7"))
                .startsWith("session cs_***");
    }

    @Test
    void masksInternationalPhoneNumbers() {
        assertThat(PiiMasker.mask("called +94 77 123 4567 about refund"))
                .isEqualTo("called ***PHONE*** about refund");
    }

    @Test
    void leavesOrdinaryTextAndTimestampsUnchanged() {
        String line = "Saved booking 2026-12-23 10:00:00 status=CONFIRMED amount=1500.00";
        assertThat(PiiMasker.mask(line)).isEqualTo(line);
    }

    @Test
    void nullAndEmptyAreSafe() {
        assertThat(PiiMasker.mask(null)).isNull();
        assertThat(PiiMasker.mask("")).isEmpty();
    }
}
