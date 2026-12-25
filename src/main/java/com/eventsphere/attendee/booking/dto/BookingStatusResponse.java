package com.eventsphere.attendee.booking.dto;

import java.util.UUID;

public record BookingStatusResponse(
        UUID bookingId,
        String status
) {}
