package com.eventsphere.payments.repository;

import com.eventsphere.payments.entity.PaymentEvent;
import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Insert and read only. Extends the bare {@link Repository} rather than JpaRepository so that no
 * delete method exists for the ledger.
 */
public interface PaymentEventRepository extends Repository<PaymentEvent, UUID> {

    /** Flushes immediately, so a replayed event hits the unique constraint before any side effect. */
    PaymentEvent saveAndFlush(PaymentEvent event);

    boolean existsByStripeEventId(String stripeEventId);

    Optional<PaymentEvent> findByStripeEventId(String stripeEventId);

    Optional<PaymentEvent> findFirstByCheckoutSessionIdAndOutcome(String checkoutSessionId, String outcome);

    List<PaymentEvent> findByBookingIdOrderByReceivedAtAsc(UUID bookingId);
}
