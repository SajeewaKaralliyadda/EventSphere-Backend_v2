package com.eventsphere.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.eventsphere.attendee.booking.service.AttendeeBookingService;
import com.eventsphere.integration.stripe.StripeCheckoutService;
import com.eventsphere.integration.stripe.StripeRefundService;
import com.eventsphere.organizer.events.entity.Event;
import com.eventsphere.organizer.team.entity.Organizer;
import com.eventsphere.organizer.ticketing.entity.Booking;
import com.eventsphere.organizer.ticketing.service.BookingCommandService;
import com.eventsphere.payments.entity.PaymentEvent;
import com.eventsphere.payments.entity.PaymentEventOutcome;
import com.eventsphere.payments.repository.PaymentEventRepository;
import com.eventsphere.payments.service.RefundService;
import com.eventsphere.payments.service.StripeWebhookService;
import com.stripe.net.Webhook;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/** Policy 2.4 (RSK-04): reconciliation, replay and rollback against a real (in-memory) database. */
@DataJpaTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"})
@Import({StripeWebhookService.class, RefundService.class, AttendeeBookingService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED) // the service must commit and roll back itself
class StripeWebhookServiceTest {

    @Autowired
    private StripeWebhookService service;
    @Autowired
    private PaymentEventRepository ledger;
    @Autowired
    private EntityManager em;
    @Autowired
    private TransactionTemplate tx;
    @Autowired
    private AttendeeBookingService attendeeBookingService;
    @MockBean
    private BookingCommandService bookingCommandService;
    @MockBean
    private StripeRefundService stripeRefundService;
    @MockBean
    private StripeCheckoutService stripeCheckoutService;

    private final UUID purchaserId = UUID.randomUUID();
    private UUID bookingId;
    private StripeTestEvents.Checkout checkout;

    @BeforeEach
    void pendingBooking() {
        String sessionId = "cs_test_" + UUID.randomUUID();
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
            Booking booking = new Booking();
            booking.setEvent(event);
            booking.setPurchaserId(purchaserId);
            booking.setPurchaserEmail("buyer@example.test");
            booking.setTotalAmount(new BigDecimal("1500.00"));
            booking.setStatus("PENDING_PAYMENT");
            booking.setStripePaymentIntentId(sessionId);
            em.persist(booking);
            return booking.getId();
        });
        checkout = new StripeTestEvents.Checkout(bookingId, purchaserId);
        checkout.sessionId = sessionId;
    }

    @Test
    void confirmsReconciledPaymentAndRecordsIt() throws Exception {
        assertThat(process()).contains(PaymentEventOutcome.CONFIRMED);

        assertThat(booking().getStatus()).isEqualTo("CONFIRMED");
        assertThat(booking().getStripePaymentIntentId()).isEqualTo("pi_test_1");
        verify(bookingCommandService).generateReceiptPreview(bookingId);

        PaymentEvent row = ledger.findByStripeEventId(checkout.eventId).orElseThrow();
        assertThat(row.getOutcome()).isEqualTo(PaymentEventOutcome.CONFIRMED);
        assertThat(row.getBookingId()).isEqualTo(bookingId);
        assertThat(row.getAmountMinor()).isEqualTo(150_000);
        assertThat(row.getCurrency()).isEqualTo("lkr");
        assertThat(row.getPayloadSha256()).matches("[0-9a-f]{64}");
    }

    @Test
    void readsEventsFromAnotherStripeApiVersion() throws Exception {
        checkout.apiVersion = "2020-08-27";
        assertThat(process()).contains(PaymentEventOutcome.CONFIRMED);
    }

    @Test
    void replayedEventChangesNothing() throws Exception {
        process();
        assertThat(process()).isEmpty();

        assertThat(ledger.findByBookingIdOrderByReceivedAtAsc(bookingId)).hasSize(1);
        verify(bookingCommandService, times(1)).generateReceiptPreview(bookingId);
    }

    @Test
    void secondEventForPaidBookingIsRecordedButDoesNotConfirmAgain() throws Exception {
        process();
        checkout.eventId = "evt_" + UUID.randomUUID();
        checkout.type = "checkout.session.async_payment_succeeded";

        assertThat(process()).contains(PaymentEventOutcome.ALREADY_PROCESSED);
        verify(bookingCommandService, times(1)).generateReceiptPreview(bookingId);
    }

    @ParameterizedTest
    @CsvSource({
            "amount,        1,                                    REJECTED_AMOUNT_MISMATCH",
            "currency,      usd,                                  REJECTED_CURRENCY_MISMATCH",
            "purchaserId,   11111111-1111-1111-1111-111111111111, REJECTED_PURCHASER_MISMATCH",
            "sessionId,     cs_other,                             REJECTED_SESSION_MISMATCH",
            "bookingRef,    22222222-2222-2222-2222-222222222222, REJECTED_BOOKING_NOT_FOUND",
            "bookingRef,    not-a-uuid,                           REJECTED_BOOKING_NOT_FOUND",
            "paymentStatus, unpaid,                               NOT_PAID",
            "type,          payment_intent.created,               IGNORED"})
    void doesNotConfirmButRecords(String field, String value, PaymentEventOutcome expected) throws Exception {
        switch (field) {
            case "amount" -> checkout.amount = Long.parseLong(value);
            case "currency" -> checkout.currency = value;
            case "purchaserId" -> checkout.purchaserId = value;
            case "sessionId" -> checkout.sessionId = value;
            case "bookingRef" -> checkout.bookingRef = value;
            case "paymentStatus" -> checkout.paymentStatus = value;
            case "type" -> checkout.type = value;
            default -> throw new IllegalArgumentException(field);
        }

        assertThat(process()).contains(expected);

        assertThat(booking().getStatus()).isEqualTo("PENDING_PAYMENT");
        assertThat(ledger.findByStripeEventId(checkout.eventId).orElseThrow().getOutcome()).isEqualTo(expected);
        verify(bookingCommandService, never()).generateReceiptPreview(any());
    }

    @Test
    void statusRequestReportsButNeverConfirms() throws Exception {
        assertThat(checkoutStatus()).isEqualTo("PENDING_PAYMENT");
        assertThat(booking().getStatus()).isEqualTo("PENDING_PAYMENT");

        process();

        // The booking no longer stores the session ID; the ledger still finds it.
        assertThat(checkoutStatus()).isEqualTo("CONFIRMED");
    }

    @Test
    void statusIsHiddenFromOtherUsersBeforeAndAfterPayment() throws Exception {
        UUID stranger = UUID.randomUUID();
        assertThatThrownBy(() -> attendeeBookingService.getCheckoutStatus(checkout.sessionId, stranger))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");

        process();

        assertThatThrownBy(() -> attendeeBookingService.getCheckoutStatus(checkout.sessionId, stranger))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }

    @Test
    void failureRollsBackLedgerAndBookingSoStripeCanRetry() throws Exception {
        doThrow(new IllegalStateException("QR failed"))
                .when(bookingCommandService).generateReceiptPreview(bookingId);

        assertThatThrownBy(this::process).isInstanceOf(IllegalStateException.class);

        assertThat(service.isRecorded(checkout.eventId)).isFalse();
        assertThat(booking().getStatus()).isEqualTo("PENDING_PAYMENT");
    }

    @Test
    void databaseRefusesTheSameEventIdTwice() {
        PaymentEvent first = new PaymentEvent("evt_same", "t", null, "0".repeat(64), PaymentEventOutcome.IGNORED, null);
        PaymentEvent second = new PaymentEvent("evt_same", "t", null, "0".repeat(64), PaymentEventOutcome.IGNORED, null);
        ledger.saveAndFlush(first);
        assertThatThrownBy(() -> ledger.saveAndFlush(second)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @ParameterizedTest
    @CsvSource({"200, 20000", "333.335, 33334", "19.99, 1999", "0.1, 10"})
    void convertsAmountsToCentsLikeTheDatabaseColumn(BigDecimal amount, long expected) {
        assertThat(StripeCheckoutService.toMinorUnits(amount)).isEqualTo(expected);
    }

    private Optional<PaymentEventOutcome> process() throws Exception {
        String payload = checkout.json();
        String header = StripeTestEvents.signature(payload, StripeTestEvents.WEBHOOK_SECRET, Instant.now());
        return service.process(
                Webhook.constructEvent(payload, header, StripeTestEvents.WEBHOOK_SECRET), payload);
    }

    private String checkoutStatus() {
        return attendeeBookingService.getCheckoutStatus(checkout.sessionId, purchaserId).status();
    }

    private Booking booking() {
        return tx.execute(status -> em.find(Booking.class, bookingId));
    }
}
