package com.eventsphere.organizer.ticketing.service;

import com.eventsphere.identity.repository.UserRepository;
import com.eventsphere.organizer.events.entity.Event;
import com.eventsphere.organizer.team.entity.Organizer;
import com.eventsphere.organizer.team.repository.TeamMemberRepository;
import com.eventsphere.organizer.ticketing.dto.ValidateTicketRequest;
import com.eventsphere.organizer.ticketing.dto.ValidateTicketResponse;
import com.eventsphere.organizer.ticketing.entity.Attendee;
import com.eventsphere.organizer.ticketing.entity.Booking;
import com.eventsphere.organizer.ticketing.entity.TicketTier;
import com.eventsphere.organizer.ticketing.repository.AttendeeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Policy 2.3 (RSK-03): cryptographic ticket verification, team scoping, status allow-list,
 * atomic one-time admission (20 concurrent scans), and minimal response disclosure.
 */
class TicketValidationServiceTest {

    private static final String SIGNING_KEY = "test-ticket-signing-key-at-least-32-bytes-long";

    private AttendeeRepository attendeeRepository;
    private TeamMemberRepository teamMemberRepository;
    private UserRepository userRepository;
    private TicketTokenService tokenService;
    private TicketValidationService validationService;

    private UUID organizerUserId;
    private UUID eventId;
    private UUID bookingId;
    private UUID ticketId;
    private Attendee attendee;
    private Booking booking;

    @BeforeEach
    void setUp() {
        attendeeRepository = mock(AttendeeRepository.class);
        teamMemberRepository = mock(TeamMemberRepository.class);
        userRepository = mock(UserRepository.class);
        tokenService = new TicketTokenService(SIGNING_KEY, "v1");
        validationService = new TicketValidationService(
                attendeeRepository, teamMemberRepository, userRepository, tokenService);

        organizerUserId = UUID.randomUUID();
        eventId = UUID.randomUUID();
        bookingId = UUID.randomUUID();
        ticketId = UUID.randomUUID();

        Organizer organizer = new Organizer(organizerUserId, UUID.randomUUID(), "Uni Club", "club@uni.edu");
        organizer.setId(UUID.randomUUID());

        Event event = new Event();
        event.setId(eventId);
        event.setOrganizer(organizer);

        booking = new Booking();
        booking.setId(bookingId);
        booking.setEvent(event);
        booking.setStatus("CONFIRMED");

        TicketTier tier = new TicketTier();
        tier.setId(UUID.randomUUID());
        tier.setName("VIP");

        attendee = new Attendee();
        attendee.setId(ticketId);
        attendee.setBooking(booking);
        attendee.setTicketTier(tier);
        attendee.setAttendeeName("Nimal Perera");
        attendee.setAttendeeEmail("nimal@example.com");
        attendee.setCheckInStatus(false);

        when(attendeeRepository.findById(ticketId)).thenReturn(Optional.of(attendee));
        when(attendeeRepository.findByBookingId(bookingId)).thenReturn(List.of(attendee));
        when(teamMemberRepository.findByOrganizerIdAndUserId(any(), any())).thenReturn(Optional.empty());
    }

    @Test
    void admitsConfirmedTicketAndRecordsScannerIdentity() {
        String token = tokenService.sign(ticketId, eventId, Instant.now());
        when(attendeeRepository.atomicCheckIn(eq(ticketId), any(LocalDateTime.class), eq(organizerUserId)))
                .thenReturn(1);

        ValidateTicketResponse response = validationService.validateAndCheckIn(
                new ValidateTicketRequest(token, eventId), organizerUserId.toString());

        assertThat(response.attendeeName()).isEqualTo("Nimal Perera");
        assertThat(response.ticketTierName()).isEqualTo("VIP");
        assertThat(response.message()).isEqualTo("Valid Ticket");
        verify(attendeeRepository).atomicCheckIn(eq(ticketId), any(LocalDateTime.class), eq(organizerUserId));
    }

    @Test
    void admitsReceiptDispatchedTicket() {
        booking.setStatus("RECEIPT_DISPATCHED");
        String token = tokenService.sign(ticketId, eventId, Instant.now());
        when(attendeeRepository.atomicCheckIn(eq(ticketId), any(LocalDateTime.class), eq(organizerUserId)))
                .thenReturn(1);

        ValidateTicketResponse response = validationService.validateAndCheckIn(
                new ValidateTicketRequest(token), organizerUserId.toString());

        assertThat(response.attendeeName()).isEqualTo("Nimal Perera");
    }

    @Test
    void rejectsRefundedBooking() {
        booking.setStatus("REFUNDED");
        String token = tokenService.sign(ticketId, eventId, Instant.now());

        assertThatThrownBy(() -> validationService.validateAndCheckIn(
                new ValidateTicketRequest(token), organizerUserId.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not eligible");
    }

    @Test
    void rejectsTamperedOrUnsignedTokenBeforeDatabaseLookup() {
        String legacy = "TICKET:" + ticketId + "|EVENT:" + eventId + "|TIER:" + UUID.randomUUID();

        assertThatThrownBy(() -> validationService.validateAndCheckIn(
                new ValidateTicketRequest(legacy), organizerUserId.toString()))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(attendeeRepository);
    }

    @Test
    void rejectsWrongEventContext() {
        String token = tokenService.sign(ticketId, eventId, Instant.now());
        UUID otherEventId = UUID.randomUUID();

        assertThatThrownBy(() -> validationService.validateAndCheckIn(
                new ValidateTicketRequest(token, otherEventId), organizerUserId.toString()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not valid for this event");

        verifyNoInteractions(attendeeRepository);
    }

    @Test
    void rejectsUnauthorizedScannerFromAnotherTeam() {
        UUID intruderId = UUID.randomUUID();
        when(userRepository.findById(intruderId)).thenReturn(Optional.empty());
        String token = tokenService.sign(ticketId, eventId, Instant.now());

        assertThatThrownBy(() -> validationService.validateAndCheckIn(
                new ValidateTicketRequest(token), intruderId.toString()))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("not authorized");
    }

    @Test
    void twentyConcurrentScansProduceExactlyOneAdmission() throws Exception {
        String token = tokenService.sign(ticketId, eventId, Instant.now());
        AtomicBoolean alreadyUsed = new AtomicBoolean(false);
        when(attendeeRepository.atomicCheckIn(eq(ticketId), any(LocalDateTime.class), eq(organizerUserId)))
                .thenAnswer(inv -> alreadyUsed.compareAndSet(false, true) ? 1 : 0);

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger admitted = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();

        try {
            var futures = java.util.stream.IntStream.range(0, threads)
                    .mapToObj(i -> pool.submit(() -> {
                        ready.countDown();
                        try {
                            start.await();
                            validationService.validateAndCheckIn(
                                    new ValidateTicketRequest(token, eventId), organizerUserId.toString());
                            admitted.incrementAndGet();
                        } catch (IllegalArgumentException e) {
                            rejected.incrementAndGet();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }))
                    .toList();

            ready.await();
            start.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(admitted.get()).isEqualTo(1);
        assertThat(rejected.get()).isEqualTo(threads - 1);
    }

    @Test
    void validateTicketResponseExposesNoEmailOrQrCode() {
        var componentNames = java.util.Arrays.stream(ValidateTicketResponse.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toList();
        assertThat(componentNames).containsExactly("attendeeName", "ticketTierName", "checkInTime", "message");
    }
}
