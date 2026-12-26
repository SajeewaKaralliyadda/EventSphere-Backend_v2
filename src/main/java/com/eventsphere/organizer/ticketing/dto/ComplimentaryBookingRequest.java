package com.eventsphere.organizer.ticketing.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

/**
 * Request body for a complimentary booking issued by an organizer. It has no price, payment ID or
 * purchaser ID on purpose: those facts are never taken from the client (Policy 2.4).
 */
public record ComplimentaryBookingRequest(

        @NotNull(message = "eventId is required")
        UUID eventId,

        @NotBlank(message = "purchaserEmail is required")
        @Email(message = "purchaserEmail must be valid")
        String purchaserEmail,

        @NotEmpty(message = "At least one attendee is required")
        @Valid
        List<AttendeeInput> attendees
) {}
