package com.eventsphere.organizer.ticketing.controller;

import org.springframework.security.access.prepost.PreAuthorize;
import com.eventsphere.organizer.ticketing.dto.*;
import com.eventsphere.organizer.ticketing.service.BookingCommandService;
import com.eventsphere.organizer.ticketing.service.BookingQueryService;
import com.eventsphere.payments.entity.RefundRecord;
import com.eventsphere.payments.service.RefundService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * REST controller for booking lifecycle management.
 * Follows the two-step receipt flow:
 *   1. generate-receipt → QR codes generated, preview returned to organizer
 *   2. dispatch-receipt → organizer approves and triggers email dispatch
 */
@RestController
@RequestMapping("/api/v1/organizers")
public class BookingController {

    private static final Logger log = LoggerFactory.getLogger(BookingController.class);

    private final BookingCommandService commandService;
    private final BookingQueryService queryService;
    private final RefundService refundService;

    public BookingController(BookingCommandService commandService,
                             BookingQueryService queryService,
                             RefundService refundService) {
        this.commandService = commandService;
        this.queryService = queryService;
        this.refundService = refundService;
    }

    // ─── Query ────────────────────────────────────────────────────────────────

    @GetMapping("/events/{eventId}/bookings")
    @PreAuthorize("@authz.ownsEvent(#eventId)")
    public ResponseEntity<List<BookingResponse>> listBookings(
            @PathVariable UUID eventId,
            @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok(queryService.listByEvent(eventId));
    }

    @GetMapping("/bookings/{bookingId}")
    @PreAuthorize("@authz.ownsBooking(#bookingId)")
    public ResponseEntity<BookingResponse> getBooking(
            @PathVariable UUID bookingId,
            @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok(queryService.getBookingDetail(bookingId));
    }

    @GetMapping("/bookings/{bookingId}/attendees")
    @PreAuthorize("@authz.ownsBooking(#bookingId)")
    public ResponseEntity<List<GuestEntryResponse>> getBookingAttendees(
            @PathVariable UUID bookingId,
            @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok(queryService.getAttendeesForBooking(bookingId));
    }

    // ─── Commands ─────────────────────────────────────────────────────────────

    /**
     * Issues a complimentary (zero-value) booking, recorded against the signed-in organizer.
     * Paid bookings exist only through Stripe Checkout and its signed webhook (Policy 2.4).
     */
    @PostMapping("/bookings")
    @PreAuthorize("@authz.ownsEvent(#request.eventId())")
    public ResponseEntity<BookingResponse> issueComplimentaryBooking(
            @RequestBody @Valid ComplimentaryBookingRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        BookingResponse response = commandService.issueComplimentaryBooking(
                request, UUID.fromString(jwt.getSubject()));
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * Step 1 of receipt flow: Generates QR codes and returns a preview to the organizer.
     * No email is sent at this stage.
     */
    @PostMapping("/bookings/{bookingId}/generate-receipt")
    @PreAuthorize("@authz.ownsBooking(#bookingId)")
    public ResponseEntity<ReceiptPreviewResponse> generateReceiptPreview(
            @PathVariable UUID bookingId,
            @AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok(commandService.generateReceiptPreview(bookingId));
    }

    /**
     * Step 2 of receipt flow: Organizer dispatches the receipt email to the attendee.
     * Accepts an optional custom HTML body and optional file attachments.
     */
    @PostMapping("/bookings/{bookingId}/dispatch-receipt")
    @PreAuthorize("@authz.ownsBooking(#bookingId)")
    public ResponseEntity<Void> dispatchReceipt(
            @PathVariable UUID bookingId,
            @RequestParam String customHtmlBody,
            @RequestParam(required = false) MultipartFile[] attachments,
            @AuthenticationPrincipal Jwt jwt) {
        try {
            commandService.dispatchReceipt(bookingId, customHtmlBody, attachments);
            return ResponseEntity.ok().build();
        } catch (IllegalStateException e) {
            throw e; // booking not paid: 400 from GlobalExceptionHandler
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    /**
     * Issues a percentage-based Stripe refund, recorded against the signed-in user with a reason
     * (Policy 2.4 statement 5). The booking becomes REFUNDED and its tickets are soft-deleted.
     */
    @PostMapping("/bookings/{bookingId}/refund")
    @PreAuthorize("@authz.ownsBooking(#bookingId)")
    public ResponseEntity<Object> issueRefund(
            @PathVariable UUID bookingId,
            @RequestBody @Valid RefundRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        try {
            RefundRecord refund = refundService.issueRefund(bookingId, request.refundPercentage(),
                    request.reason(), UUID.fromString(jwt.getSubject()));
            return ResponseEntity.ok(new RefundResponse(refund.getStatus().name(), refund.getAmount(),
                    refund.getCurrency(), "Refund processed successfully"));
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw e; // our own rule, safe to show: 400 from GlobalExceptionHandler
        } catch (Exception e) {
            // RSK-06: the raw refund/Stripe error stays in the server log (masked); the caller
            // receives only a generic message plus a correlation ID to quote to support.
            String correlationId = UUID.randomUUID().toString();
            log.error("[{}] refund failed for booking {}", correlationId, bookingId, e);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of(
                            "error", "The refund could not be processed.",
                            "correlationId", correlationId));
        }
    }
}

