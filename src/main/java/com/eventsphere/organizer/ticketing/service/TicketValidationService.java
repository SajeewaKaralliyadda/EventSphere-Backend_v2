package com.eventsphere.organizer.ticketing.service;

import com.eventsphere.identity.entity.Role;
import com.eventsphere.identity.entity.User;
import com.eventsphere.identity.repository.UserRepository;
import com.eventsphere.organizer.team.entity.Organizer;
import com.eventsphere.organizer.team.repository.TeamMemberRepository;
import com.eventsphere.organizer.ticketing.dto.ValidateTicketRequest;
import com.eventsphere.organizer.ticketing.dto.ValidateTicketResponse;
import com.eventsphere.organizer.ticketing.entity.Attendee;
import com.eventsphere.organizer.ticketing.repository.AttendeeRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Policy 2.3 (RSK-03): single, team-scoped, cryptographically verified ticket admission path.
 */
@Service
@Transactional
public class TicketValidationService {

    private static final Logger log = LoggerFactory.getLogger(TicketValidationService.class);

    /** Policy 2.3 statement 5: admission allow-list (CONFIRMED or RECEIPT_DISPATCHED only). */
    private static final Set<String> ADMISSIBLE_STATUSES = Set.of("CONFIRMED", "RECEIPT_DISPATCHED");

    /** Policy 2.3 incident response: flag repeated failures for the same ticket to the organizer. */
    private static final int REPEATED_FAILURE_THRESHOLD = 3;
    private static final int MAX_TRACKED_TICKETS = 10_000;

    private final AttendeeRepository attendeeRepository;
    private final TeamMemberRepository teamMemberRepository;
    private final UserRepository userRepository;
    private final TicketTokenService ticketTokenService;
    private final ConcurrentHashMap<UUID, AtomicInteger> failureCounts = new ConcurrentHashMap<>();

    public TicketValidationService(AttendeeRepository attendeeRepository,
                                   TeamMemberRepository teamMemberRepository,
                                   UserRepository userRepository,
                                   TicketTokenService ticketTokenService) {
        this.attendeeRepository = attendeeRepository;
        this.teamMemberRepository = teamMemberRepository;
        this.userRepository = userRepository;
        this.ticketTokenService = ticketTokenService;
    }

    public ValidateTicketResponse validateAndCheckIn(ValidateTicketRequest request, String currentUserIdStr) {
        UUID currentUserId = UUID.fromString(currentUserIdStr);

        // 1. Policy 2.3 statements 1-2: verify HMAC-SHA256 in constant time BEFORE any DB lookup.
        TicketTokenService.VerifiedTicketToken verified;
        try {
            verified = ticketTokenService.verify(request.ticketId());
        } catch (IllegalArgumentException ex) {
            recordRejectedScan(null, request.eventId(), currentUserId, "INVALID_SIGNATURE");
            throw new IllegalArgumentException("Invalid or tampered ticket QR code.");
        }

        // 2. Context check against the scanner's selected event (if supplied).
        if (request.eventId() != null && !request.eventId().equals(verified.eventId())) {
            recordRejectedScan(verified.ticketId(), request.eventId(), currentUserId, "WRONG_EVENT");
            throw new IllegalArgumentException("Ticket is not valid for this event.");
        }

        // 3. Load attendee by verified ticket UUID.
        Attendee attendee = attendeeRepository.findById(verified.ticketId())
                .orElseThrow(() -> {
                    recordRejectedScan(verified.ticketId(), verified.eventId(), currentUserId, "TICKET_NOT_FOUND");
                    return new IllegalArgumentException("Ticket not found.");
                });

        UUID actualEventId = attendee.getBooking().getEvent().getId();
        if (!actualEventId.equals(verified.eventId())) {
            recordRejectedScan(attendee.getId(), actualEventId, currentUserId, "EVENT_MISMATCH");
            throw new IllegalArgumentException("Ticket does not match the event.");
        }

        // 4. Policy 2.3 statement 3: verify caller belongs to the event's organizer team.
        verifyScannerAuthorized(attendee, currentUserId, actualEventId);

        // 5. Policy 2.3 statement 5: booking status must be in admission allow-list.
        String status = attendee.getBooking().getStatus();
        if (status == null || !ADMISSIBLE_STATUSES.contains(status.toUpperCase())) {
            recordRejectedScan(attendee.getId(), actualEventId, currentUserId, "INVALID_BOOKING_STATUS");
            throw new IllegalArgumentException("Ticket booking is not eligible for admission.");
        }

        // 6. Policy 2.3 statement 4: atomic conditional update prevents concurrent double-entry.
        LocalDateTime now = LocalDateTime.now();
        int updated = attendeeRepository.atomicCheckIn(attendee.getId(), now, currentUserId);
        if (updated == 0) {
            recordRejectedScan(attendee.getId(), actualEventId, currentUserId, "ALREADY_USED");
            throw new IllegalArgumentException("Ticket has already been used.");
        }

        failureCounts.remove(attendee.getId());

        List<Attendee> siblings = attendeeRepository.findByBookingId(attendee.getBooking().getId());
        long checkedInCount = siblings.stream().filter(a -> Boolean.TRUE.equals(a.getCheckInStatus())).count();
        long total = siblings.size();

        String message = total > 1
                ? "Valid Pass (" + checkedInCount + " of " + total + " checked in)"
                : "Valid Ticket";

        // 7. Policy 2.3 statement 7: minimal disclosure (name, tier, time, status message only).
        return new ValidateTicketResponse(
                attendee.getAttendeeName(),
                attendee.getTicketTier().getName(),
                now,
                message
        );
    }

    private void verifyScannerAuthorized(Attendee attendee, UUID currentUserId, UUID eventId) {
        Organizer organizer = attendee.getBooking().getEvent().getOrganizer();
        if (organizer.getUserId().equals(currentUserId)) {
            return;
        }
        boolean isTeamMember = teamMemberRepository
                .findByOrganizerIdAndUserId(organizer.getId(), currentUserId)
                .isPresent();
        if (isTeamMember) {
            return;
        }
        User user = userRepository.findById(currentUserId)
                .orElseThrow(() -> {
                    recordRejectedScan(attendee.getId(), eventId, currentUserId, "UNAUTHORIZED_SCANNER");
                    return new SecurityException("You are not authorized to scan tickets for this event.");
                });
        if (!(user.getRole() == Role.GATE_SCANNER && organizer.getUserId().equals(user.getInvitedBy()))) {
            recordRejectedScan(attendee.getId(), eventId, currentUserId, "UNAUTHORIZED_SCANNER");
            throw new SecurityException("You are not authorized to scan tickets for this event.");
        }
    }

    /**
     * Policy 2.3 incident response: log rejected scans with scanner identity, event and timestamp
     * (never logging raw QR tokens or PII) and flag repeated failures on the same ticket.
     */
    private void recordRejectedScan(UUID ticketId, UUID eventId, UUID scannerId, String reason) {
        Instant timestamp = Instant.now();
        log.warn("Rejected ticket scan: reason={}, ticketId={}, eventId={}, scannerId={}, timestamp={}",
                reason, ticketId, eventId, scannerId, timestamp);

        if (ticketId != null) {
            if (failureCounts.size() >= MAX_TRACKED_TICKETS) {
                failureCounts.clear();
            }
            int count = failureCounts.computeIfAbsent(ticketId, k -> new AtomicInteger()).incrementAndGet();
            if (count >= REPEATED_FAILURE_THRESHOLD) {
                log.warn("ORGANIZER ALERT: repeated failed scan attempts ({}) for ticketId={}, eventId={}, lastReason={}, scannerId={}",
                        count, ticketId, eventId, reason, scannerId);
            }
        }
    }
}
