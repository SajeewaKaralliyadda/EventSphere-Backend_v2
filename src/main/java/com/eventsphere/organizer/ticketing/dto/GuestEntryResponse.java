package com.eventsphere.organizer.ticketing.dto;

import com.eventsphere.organizer.ticketing.entity.Attendee;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * RSK-06 (Information Disclosure) — minimal projection for the organizer guest list.
 *
 * <p>Carries only what an organizer needs to run the gate and the attendee list: name, tier
 * and check-in state. It deliberately omits the attendee e-mail and the QR image
 * ({@code qrCodeUrl}); the QR belongs to the ticket owner only (served through the attendee's
 * own ticket view), and the full {@link AttendeeResponse} stays reserved for the receipt
 * preview, where the organizer legitimately previews what will be e-mailed to the owner.
 */
public record GuestEntryResponse(
        UUID id,
        UUID ticketTierId,
        String attendeeName,
        Boolean checkInStatus,
        LocalDateTime checkInTime,
        LocalDateTime createdAt
) {
    public static GuestEntryResponse from(Attendee a) {
        return new GuestEntryResponse(
                a.getId(),
                a.getTicketTier().getId(),
                a.getAttendeeName(),
                a.getCheckInStatus(),
                a.getCheckInTime(),
                a.getCreatedAt()
        );
    }
}
