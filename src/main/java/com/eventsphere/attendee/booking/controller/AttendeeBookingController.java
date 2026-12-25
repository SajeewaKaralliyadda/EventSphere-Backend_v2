package com.eventsphere.attendee.booking.controller;

import com.eventsphere.attendee.booking.dto.AttendeeBookingRequest;
import com.eventsphere.attendee.booking.dto.AttendeeBookingResponse;
import com.eventsphere.attendee.booking.dto.BookingConfirmRequest;
import com.eventsphere.attendee.booking.dto.BookingStatusResponse;
import com.eventsphere.attendee.booking.service.AttendeeBookingService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/attendee")
public class AttendeeBookingController {

    private final AttendeeBookingService attendeeBookingService;

    public AttendeeBookingController(AttendeeBookingService attendeeBookingService) {
        this.attendeeBookingService = attendeeBookingService;
    }

    @PostMapping("/events/{eventId}/bookings")
    public ResponseEntity<AttendeeBookingResponse> createBooking(
            @PathVariable UUID eventId,
            @Valid @RequestBody AttendeeBookingRequest request,
            @AuthenticationPrincipal Jwt jwt) throws Exception {

        String userId = jwt.getSubject();
        AttendeeBookingResponse response = attendeeBookingService.initiateBooking(eventId, request, userId);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /** Status only: the booking itself is confirmed by the signed Stripe webhook (Policy 2.4). */
    @PostMapping("/bookings/confirm")
    public ResponseEntity<BookingStatusResponse> getCheckoutStatus(
            @Valid @RequestBody BookingConfirmRequest request,
            @AuthenticationPrincipal Jwt jwt) {

        return ResponseEntity.ok(attendeeBookingService.getCheckoutStatus(
                request.sessionId(), UUID.fromString(jwt.getSubject())));
    }
}
