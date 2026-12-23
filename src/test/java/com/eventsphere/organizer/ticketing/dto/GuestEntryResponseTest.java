package com.eventsphere.organizer.ticketing.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * RSK-06 verification — the organizer guest-list projection must never carry attendee PII
 * (e-mail) or the QR image. This guards against a field being re-added by accident.
 */
class GuestEntryResponseTest {

    @Test
    void exposesNoEmailOrQrField() {
        var componentNames = Arrays.stream(GuestEntryResponse.class.getRecordComponents())
                .map(RecordComponent::getName)
                .map(String::toLowerCase)
                .toList();

        assertThat(componentNames)
                .noneMatch(name -> name.contains("email"))
                .noneMatch(name -> name.contains("qr"));
        // Still carries what the organizer needs to run the gate.
        assertThat(componentNames).contains("attendeename", "checkinstatus", "tickettierid");
    }
}
