package com.eventsphere.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.eventsphere.integration.stripe.StripeRefundService;
import com.eventsphere.organizer.events.entity.Event;
import com.eventsphere.organizer.team.entity.Organizer;
import com.eventsphere.organizer.ticketing.entity.Attendee;
import com.eventsphere.organizer.ticketing.entity.Booking;
import com.eventsphere.organizer.ticketing.entity.TicketTier;
import com.eventsphere.organizer.ticketing.repository.AttendeeRepository;
import com.eventsphere.organizer.ticketing.service.BookingCommandService;
import com.eventsphere.payments.entity.PaymentEventOutcome;
import com.eventsphere.payments.entity.RefundRecord;
import com.eventsphere.payments.repository.PaymentEventRepository;
import com.eventsphere.payments.repository.RefundRecordRepository;
import com.eventsphere.payments.service.RefundService;
import com.eventsphere.payments.service.StripeWebhookService;
import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.InvalidRequestException;
import com.stripe.model.Refund;
import com.stripe.net.Webhook;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Policy 2.4 statement 5 (RSK-04): every refund leaves a record of who, when, why and how much. */
@DataJpaTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"})
@Import({RefundService.class, StripeWebhookService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class RefundServiceTest {

    private static final BigDecimal FULL = new BigDecimal("100");
    private static final BigDecimal HALF = new BigDecimal("50");

    @Autowired
    private RefundService service;
    @Autowired
    private StripeWebhookService webhook;
    @Autowired
    private RefundRecordRepository refunds;
    @Autowired
    private PaymentEventRepository ledger;
    @Autowired
    private AttendeeRepository attendees;
    @Autowired
    private EntityManager em;
    @Autowired
    private TransactionTemplate tx;
    @MockBean
    private StripeRefundService stripe;
    @MockBean
    private BookingCommandService bookingCommandService;

    private final UUID issuer = UUID.randomUUID();
    private final String paymentIntent = "pi_" + UUID.randomUUID();
    private UUID bookingId;

    @BeforeEach
    void paidBooking() {
        bookingId = tx.execute(status -> {
            Organizer organizer = new Organizer();
            organizer.setUserId(UUID.randomUUID());
            organizer.setTenantId(UUID.randomUUID());
            organizer.setOrganizationName("Test club");
            em.persist(organizer);
            Event event = new Event();
            event.setOrganizer(organizer);
            event.setTitle("Test event");
            event.setEventDate(LocalDateTime.now().plusDays(30));
            event.setTotalCapacity(100);
            em.persist(event);
            TicketTier tier = new TicketTier();
            tier.setEvent(event);
            tier.setName("General");
            tier.setPrice(new BigDecimal("1500.00"));
            tier.setCapacity(50);
            em.persist(tier);
            Booking booking = new Booking();
            booking.setEvent(event);
            booking.setPurchaserEmail("buyer@example.test");
            booking.setTotalAmount(new BigDecimal("1500.00"));
            booking.setStatus("CONFIRMED");
            booking.setStripePaymentIntentId(paymentIntent);
            em.persist(booking);
            Attendee attendee = new Attendee();
            attendee.setBooking(booking);
            attendee.setTicketTier(tier);
            attendee.setAttendeeName("Buyer");
            attendee.setAttendeeEmail("buyer@example.test");
            em.persist(attendee);
            return booking.getId();
        });
    }

    @Test
    void refundRecordsWhoWhyHowMuchAndTheStripeReference() throws Exception {
        String refundId = stripeAnswers("succeeded");

        service.issueRefund(bookingId, HALF, "  Event moved  ", issuer);

        RefundRecord record = onlyRecord();
        assertThat(record.getIssuedBy()).isEqualTo(issuer);
        assertThat(record.getReason()).isEqualTo("Event moved");
        assertThat(record.getAmount()).isEqualByComparingTo("750.00");
        assertThat(record.getStatus()).isEqualTo(RefundRecord.Status.SUCCEEDED);
        assertThat(record.getStripeRefundId()).isEqualTo(refundId);
        assertThat(record.getCompletedAt()).isNotNull();
        verify(stripe).refund(paymentIntent, 75_000, record.getId());
        assertThat(bookingStatus()).isEqualTo("REFUNDED");
    }

    @Test
    void refundedTicketsAreMarkedAndKept() throws Exception {
        stripeAnswers("succeeded");
        service.issueRefund(bookingId, FULL, "Cancelled", issuer);

        assertThat(attendees.findByBookingId(bookingId)).isEmpty(); // hidden from the application
        assertThat(ticketRow()).isEqualTo("REFUNDED/deleted");      // still in the database
    }

    @Test
    void recordExistsBeforeStripeIsCalled() throws Exception {
        when(stripe.refund(any(), anyLong(), any())).thenAnswer(call -> {
            assertThat(onlyRecord().getStatus()).isEqualTo(RefundRecord.Status.PENDING);
            return refund("succeeded");
        });
        service.issueRefund(bookingId, FULL, "Cancelled", issuer);
        verify(stripe).refund(any(), anyLong(), any());
    }

    @Test
    void refusedRefundIsRecordedAsFailedAndCanBeTriedAgain() throws Exception {
        when(stripe.refund(any(), anyLong(), any()))
                .thenThrow(new InvalidRequestException("no", null, null, null, 400, null));
        assertThatThrownBy(() -> service.issueRefund(bookingId, FULL, "Cancelled", issuer))
                .isInstanceOf(InvalidRequestException.class);

        assertThat(onlyRecord().getStatus()).isEqualTo(RefundRecord.Status.FAILED);
        assertThat(bookingStatus()).isEqualTo("CONFIRMED");
        assertThat(ticketRow()).isEqualTo("ACTIVE/kept");

        org.mockito.Mockito.reset(stripe);
        stripeAnswers("succeeded");
        service.issueRefund(bookingId, FULL, "Cancelled", issuer);
        assertThat(records()).extracting(RefundRecord::getStatus)
                .containsExactly(RefundRecord.Status.FAILED, RefundRecord.Status.SUCCEEDED);
    }

    @Test
    void interruptedRefundIsResumedNotRepeated() throws Exception {
        when(stripe.refund(any(), anyLong(), any())).thenThrow(new ApiConnectionException("timeout"));
        assertThatThrownBy(() -> service.issueRefund(bookingId, FULL, "Cancelled", issuer))
                .isInstanceOf(ApiConnectionException.class);
        UUID recordId = onlyRecord().getId();
        assertThat(onlyRecord().getStatus()).isEqualTo(RefundRecord.Status.PENDING);

        assertThatThrownBy(() -> service.issueRefund(bookingId, HALF, "Other", issuer))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("in progress");

        Refund earlier = refund("succeeded"); // the first request had reached Stripe after all
        when(stripe.findRefund(paymentIntent, recordId)).thenReturn(Optional.of(earlier));
        service.issueRefund(bookingId, FULL, "Retry", UUID.randomUUID());

        verify(stripe, times(1)).refund(any(), anyLong(), any());
        assertThat(onlyRecord().getStatus()).isEqualTo(RefundRecord.Status.SUCCEEDED);
        assertThat(onlyRecord().getIssuedBy()).isEqualTo(issuer);
    }

    @Test
    void secondRefundIsRefused() throws Exception {
        stripeAnswers("succeeded");
        service.issueRefund(bookingId, FULL, "Cancelled", issuer);
        assertThatThrownBy(() -> service.issueRefund(bookingId, FULL, "Again", issuer))
                .isInstanceOf(IllegalStateException.class);
        verify(stripe, times(1)).refund(any(), anyLong(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING_PAYMENT", "CANCELLED"})
    void unpaidBookingCannotBeRefunded(String status) {
        tx.executeWithoutResult(s -> em.find(Booking.class, bookingId).setStatus(status));
        assertThatThrownBy(() -> service.issueRefund(bookingId, FULL, "x", issuer))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(stripe);
        assertThat(records()).isEmpty();
    }

    @Test
    void webhookConfirmsARefundIssuedHere() throws Exception {
        stripeAnswers("succeeded");
        service.issueRefund(bookingId, FULL, "Cancelled", issuer);

        assertThat(chargeRefunded("evt_a" + bookingId, 150_000, true)).contains(PaymentEventOutcome.REFUND_CONFIRMED);
        assertThat(onlyRecord().getStripeEventId()).isEqualTo("evt_a" + bookingId);
        assertThat(chargeRefunded("evt_a" + bookingId, 150_000, true)).isEmpty(); // replay
        assertThat(records()).hasSize(1);
    }

    @Test
    void webhookCompletesAnInterruptedRefund() throws Exception {
        when(stripe.refund(any(), anyLong(), any())).thenThrow(new ApiConnectionException("timeout"));
        assertThatThrownBy(() -> service.issueRefund(bookingId, HALF, "Cancelled", issuer))
                .isInstanceOf(ApiConnectionException.class);

        assertThat(chargeRefunded("evt_b" + bookingId, 75_000, false)).contains(PaymentEventOutcome.REFUND_CONFIRMED);
        assertThat(onlyRecord().getStatus()).isEqualTo(RefundRecord.Status.SUCCEEDED);
        assertThat(onlyRecord().getIssuedBy()).isEqualTo(issuer);
        assertThat(bookingStatus()).isEqualTo("REFUNDED");
    }

    @Test
    void refundMadeInStripeIsRecordedWithoutAUser() throws Exception {
        // Partial: recorded, tickets stay valid.
        assertThat(chargeRefunded("evt_c" + bookingId, 50_000, false)).contains(PaymentEventOutcome.REFUND_EXTERNAL);
        assertThat(onlyRecord().getSource()).isEqualTo(RefundRecord.Source.STRIPE);
        assertThat(onlyRecord().getIssuedBy()).isNull();
        assertThat(bookingStatus()).isEqualTo("CONFIRMED");

        assertThatThrownBy(() -> service.issueRefund(bookingId, FULL, "Too much", issuer))
                .isInstanceOf(IllegalStateException.class);
        verify(stripe, never()).refund(any(), anyLong(), any());

        // The rest: the event carries the running total, so only the difference is recorded.
        chargeRefunded("evt_d" + bookingId, 150_000, true);
        assertThat(records()).hasSize(2);
        assertThat(records().get(1).getAmount()).isEqualByComparingTo("1000.00");
        assertThat(bookingStatus()).isEqualTo("REFUNDED");
        assertThat(ticketRow()).isEqualTo("REFUNDED/deleted");
        assertThat(ledger.findByBookingIdOrderByReceivedAtAsc(bookingId)).hasSize(2);
    }

    private String stripeAnswers(String status) throws Exception {
        Refund refund = refund(status);
        when(stripe.refund(eq(paymentIntent), anyLong(), any())).thenReturn(refund);
        return refund.getId();
    }

    private static Refund refund(String status) {
        Refund refund = new Refund();
        refund.setId("re_" + UUID.randomUUID());
        refund.setStatus(status);
        return refund;
    }

    private Optional<PaymentEventOutcome> chargeRefunded(String eventId, long total, boolean full) throws Exception {
        String payload = StripeTestEvents.chargeRefunded(eventId, paymentIntent, total, full);
        String header = StripeTestEvents.signature(payload, StripeTestEvents.WEBHOOK_SECRET, Instant.now());
        return webhook.process(
                Webhook.constructEvent(payload, header, StripeTestEvents.WEBHOOK_SECRET), payload);
    }

    private List<RefundRecord> records() {
        return refunds.findByBookingIdOrderByCreatedAtAsc(bookingId);
    }

    private RefundRecord onlyRecord() {
        assertThat(records()).hasSize(1);
        return records().get(0);
    }

    private String bookingStatus() {
        return tx.execute(s -> em.find(Booking.class, bookingId).getStatus());
    }

    /** Reads the row directly, because the entity hides soft-deleted tickets. */
    private String ticketRow() {
        Object[] row = tx.execute(s -> (Object[]) em.createNativeQuery(
                        "SELECT status, deleted_at FROM attendees WHERE booking_id = :id")
                .setParameter("id", bookingId).getSingleResult());
        return row[0] + (row[1] == null ? "/kept" : "/deleted");
    }
}
