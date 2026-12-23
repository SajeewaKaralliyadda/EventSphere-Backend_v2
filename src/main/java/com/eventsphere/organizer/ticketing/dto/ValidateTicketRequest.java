package com.eventsphere.organizer.ticketing.dto;

import jakarta.validation.constraints.NotBlank;

import java.util.UUID;

/**
 * Request payload for {@code POST /api/v1/organizers/tickets/validate}.
 *
 * @param ticketId the signed QR token ({@code v1.<payload>.<hmac>})
 * @param eventId  optional gate event context; when supplied, the token's event must match
 */
public record ValidateTicketRequest(
        @NotBlank(message = "Ticket token is required")
        String ticketId,
        UUID eventId
) {
    public ValidateTicketRequest(String ticketId) {
        this(ticketId, null);
    }
}
