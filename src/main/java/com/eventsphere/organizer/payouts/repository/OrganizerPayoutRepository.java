package com.eventsphere.organizer.payouts.repository;

import com.eventsphere.organizer.payouts.entity.Payout;
import com.eventsphere.organizer.payouts.entity.PayoutStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrganizerPayoutRepository extends JpaRepository<Payout, UUID> {
    List<Payout> findByEventId(UUID eventId);
    List<Payout> findByTenantId(UUID tenantId);
    Optional<Payout> findByEventIdAndStatus(UUID eventId, PayoutStatus status);

    /** Locks the row, so two administrators cannot both mark it and overwrite each other's record. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM OrganizerPayout p WHERE p.id = :id")
    Optional<Payout> findByIdForUpdate(@Param("id") UUID id);
}
