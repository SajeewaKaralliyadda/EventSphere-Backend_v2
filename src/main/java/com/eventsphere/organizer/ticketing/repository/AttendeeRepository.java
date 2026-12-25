package com.eventsphere.organizer.ticketing.repository;

import com.eventsphere.organizer.ticketing.entity.Attendee;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public interface AttendeeRepository extends JpaRepository<Attendee, UUID> {
    List<Attendee> findByBookingEventId(UUID eventId);
    List<Attendee> findByBookingId(UUID bookingId);

    /**
     * Policy 2.3 statement 4 (RSK-03): atomic conditional check-in update.
     * Returns 1 if this call won admission, or 0 if the ticket was already checked in.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Attendee a SET a.checkInStatus = true, a.checkInTime = :checkInTime, a.checkedInBy = :scannerId "
            + "WHERE a.id = :id AND (a.checkInStatus = false OR a.checkInStatus IS NULL)")
    int atomicCheckIn(@Param("id") UUID id,
                      @Param("checkInTime") LocalDateTime checkInTime,
                      @Param("scannerId") UUID scannerId);

    /** Policy 2.4 (RSK-04): refunded tickets are marked and soft-deleted, never removed. */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Attendee a SET a.status = 'REFUNDED', a.deletedAt = :now, a.updatedAt = :now "
            + "WHERE a.booking.id = :bookingId")
    int softDeleteAsRefunded(@Param("bookingId") UUID bookingId, @Param("now") LocalDateTime now);
}
