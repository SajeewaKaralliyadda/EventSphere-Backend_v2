package com.eventsphere.payments.repository;

import com.eventsphere.payments.entity.RefundRecord;
import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** No delete methods: refund records are never removed (Policy 2.4). */
public interface RefundRecordRepository extends Repository<RefundRecord, UUID> {

    RefundRecord save(RefundRecord refund);

    Optional<RefundRecord> findById(UUID id);

    List<RefundRecord> findByBookingIdOrderByCreatedAtAsc(UUID bookingId);
}
