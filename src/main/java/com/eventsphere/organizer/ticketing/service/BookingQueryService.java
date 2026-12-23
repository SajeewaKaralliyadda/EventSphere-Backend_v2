package com.eventsphere.organizer.ticketing.service;

import com.eventsphere.organizer.ticketing.dto.BookingResponse;
import com.eventsphere.organizer.ticketing.dto.GuestEntryResponse;
import com.eventsphere.organizer.ticketing.entity.Booking;
import com.eventsphere.organizer.ticketing.repository.AttendeeRepository;
import com.eventsphere.organizer.ticketing.repository.BookingRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Read-only queries for bookings (CQRS query side).
 */
@Service
@Transactional(readOnly = true)
public class BookingQueryService {

    private final BookingRepository bookingRepository;
    private final AttendeeRepository attendeeRepository;

    public BookingQueryService(BookingRepository bookingRepository,
                               AttendeeRepository attendeeRepository) {
        this.bookingRepository = bookingRepository;
        this.attendeeRepository = attendeeRepository;
    }

    /**
     * Lists all bookings for a given event, most recent first.
     */
    public List<BookingResponse> listByEvent(UUID eventId) {
        return bookingRepository.findByEventIdOrderByCreatedAtDesc(eventId)
                .stream()
                .map(BookingResponse::from)
                .toList();
    }

    /**
     * Returns full booking detail including attendee list.
     */
    public BookingResponse getBookingDetail(UUID bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found: " + bookingId));
        return BookingResponse.from(booking);
    }

    /**
     * Returns the organizer guest list for a booking as minimal entries
     * (RSK-06: no attendee e-mail or QR image).
     */
    public List<GuestEntryResponse> getAttendeesForBooking(UUID bookingId) {
        bookingRepository.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found: " + bookingId));
        return attendeeRepository.findByBookingId(bookingId)
                .stream()
                .map(GuestEntryResponse::from)
                .toList();
    }
}
