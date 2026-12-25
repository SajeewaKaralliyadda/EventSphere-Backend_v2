package com.eventsphere.organizer.ticketing.repository;

import com.eventsphere.organizer.ticketing.entity.Booking;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BookingRepository extends JpaRepository<Booking, UUID> {
    List<Booking> findByEventId(UUID eventId);
    /** Locks the booking row until the transaction ends, so payment events cannot race each other. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Booking b WHERE b.id = :id")
    Optional<Booking> findByIdForUpdate(@Param("id") UUID id);

    Optional<Booking> findFirstByStripePaymentIntentId(String stripePaymentIntentId);
    Optional<Booking> findByIdAndPurchaserId(UUID id, UUID purchaserId);
    Optional<Booking> findFirstByStripePaymentIntentIdAndPurchaserId(String stripePaymentIntentId, UUID purchaserId);
    Optional<Booking> findByIdAndEventId(UUID id, UUID eventId);
    List<Booking> findByEventIdOrderByCreatedAtDesc(UUID eventId);

    @Query("SELECT b FROM Booking b WHERE b.event.id = :eventId AND b.status = 'CONFIRMED' AND (b.payoutStatus = 'UNACCOUNTED' OR b.payoutStatus IS NULL)")
    List<Booking> findUnaccountedConfirmedBookingsByEventId(@Param("eventId") UUID eventId);

    @Query("SELECT b FROM Booking b WHERE b.payoutId = :payoutId")
    List<Booking> findByPayoutId(@Param("payoutId") UUID payoutId);

    @Query("SELECT COUNT(b) FROM Booking b WHERE b.event.id = :eventId AND b.status = 'CONFIRMED'")
    Long countConfirmedBookingsByEventId(@Param("eventId") UUID eventId);

    @Query("SELECT SUM(b.totalAmount) FROM Booking b WHERE b.event.id = :eventId AND b.status = 'CONFIRMED'")
    java.math.BigDecimal sumConfirmedRevenueByEventId(@Param("eventId") UUID eventId);

    @Query("SELECT COUNT(DISTINCT b.purchaserId) FROM Booking b WHERE b.event.tenantId = :tenantId AND b.status = 'CONFIRMED'")
    long countDistinctPurchasersByTenantId(@Param("tenantId") UUID tenantId);

    /**
     * Fetches confirmed bookings for all events belonging to a tenant.
     * Used by the Tenant Admin ticket-sales dashboard chart.
     */
    @Query("""
        SELECT b FROM Booking b
        WHERE b.event.tenantId = :tenantId
          AND b.status         = 'CONFIRMED'
          AND b.createdAt     >= :since
        ORDER BY b.createdAt
        """)
    List<Booking> findConfirmedByTenantIdSince(
            @Param("tenantId") UUID tenantId,
            @Param("since")    LocalDateTime since);
}
