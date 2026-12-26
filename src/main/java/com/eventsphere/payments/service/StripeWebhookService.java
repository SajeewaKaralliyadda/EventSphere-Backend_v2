package com.eventsphere.payments.service;

import com.eventsphere.integration.stripe.StripeCheckoutService;
import com.eventsphere.organizer.ticketing.entity.Booking;
import com.eventsphere.organizer.ticketing.repository.BookingRepository;
import com.eventsphere.organizer.ticketing.service.BookingCommandService;
import com.eventsphere.payments.entity.PaymentEvent;
import com.eventsphere.payments.entity.PaymentEvent.PaymentDetails;
import com.eventsphere.payments.entity.PaymentEventOutcome;
import com.eventsphere.payments.repository.PaymentEventRepository;
import com.stripe.exception.EventDataObjectDeserializationException;
import com.stripe.model.Charge;
import com.stripe.model.Event;
import com.stripe.model.EventDataObjectDeserializer;
import com.stripe.model.StripeObject;
import com.stripe.model.checkout.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Records verified Stripe events and confirms or refunds the booking they belong to (Policy 2.4, RSK-04).
 *
 * <p>The ledger row and the booking change share one transaction: either both are stored or neither
 * is, in which case Stripe retries. The unique event ID makes replays harmless.
 */
@Service
public class StripeWebhookService {

    private static final Logger log = LoggerFactory.getLogger(StripeWebhookService.class);

    private static final Set<String> PAYMENT_EVENTS = Set.of(
            "checkout.session.completed", "checkout.session.async_payment_succeeded");

    private final PaymentEventRepository paymentEventRepository;
    private final BookingRepository bookingRepository;
    private final BookingCommandService bookingCommandService;
    private final RefundService refundService;

    public StripeWebhookService(PaymentEventRepository paymentEventRepository,
                                BookingRepository bookingRepository,
                                BookingCommandService bookingCommandService,
                                RefundService refundService) {
        this.paymentEventRepository = paymentEventRepository;
        this.bookingRepository = bookingRepository;
        this.bookingCommandService = bookingCommandService;
        this.refundService = refundService;
    }

    /**
     * @param event   an event whose signature has already been verified
     * @param payload the exact body that was signed
     * @return the outcome, or empty if this event was already recorded
     */
    @Transactional(rollbackFor = Exception.class)
    public Optional<PaymentEventOutcome> process(Event event, String payload)
            throws EventDataObjectDeserializationException {
        if (paymentEventRepository.existsByStripeEventId(event.getId())) {
            log.info("Stripe event {} was already recorded; nothing to do", event.getId());
            return Optional.empty();
        }

        PaymentDetails details = null;
        Booking booking = null;
        PaymentEventOutcome outcome = PaymentEventOutcome.IGNORED;

        if (PAYMENT_EVENTS.contains(event.getType()) && dataObject(event) instanceof Session session) {
            details = detailsOf(session);
            // Row lock: two different events for the same booking are handled one after the other.
            booking = details.bookingId() == null ? null
                    : bookingRepository.findByIdForUpdate(details.bookingId()).orElse(null);
            outcome = reconcile(session, booking);
        } else if ("charge.refunded".equals(event.getType()) && dataObject(event) instanceof Charge charge) {
            booking = charge.getPaymentIntent() == null ? null
                    : bookingRepository.findFirstByStripePaymentIntentId(charge.getPaymentIntent())
                            .flatMap(found -> bookingRepository.findByIdForUpdate(found.getId())).orElse(null);
            details = detailsOf(charge, booking);
            outcome = refundService.applyChargeRefund(booking, charge, event.getId());
        }

        Instant createdAt = event.getCreated() == null ? null : Instant.ofEpochSecond(event.getCreated());
        paymentEventRepository.saveAndFlush(new PaymentEvent(
                event.getId(), event.getType(), createdAt, sha256(payload), outcome, details));

        if (outcome == PaymentEventOutcome.CONFIRMED) {
            confirm(booking, details);
        }

        if (outcome == PaymentEventOutcome.REFUND_EXTERNAL) {
            log.warn("Booking {} was refunded directly in Stripe, without an EventSphere user (event {})",
                    details.bookingId(), event.getId());
        }
        if (outcome.isRejected()) {
            log.warn("Stripe event {} rejected: {} (booking {})",
                    event.getId(), outcome, details.bookingId());
        } else {
            log.info("Stripe event {} ({}) recorded: {}", event.getId(), event.getType(), outcome);
        }
        return Optional.of(outcome);
    }

    @Transactional(readOnly = true)
    public boolean isRecorded(String stripeEventId) {
        return paymentEventRepository.existsByStripeEventId(stripeEventId);
    }

    /** Compares what Stripe says was paid with what EventSphere expected for this booking. */
    private static PaymentEventOutcome reconcile(Session session, Booking booking) {
        if (booking == null) {
            return PaymentEventOutcome.REJECTED_BOOKING_NOT_FOUND;
        }
        if (!"paid".equals(session.getPaymentStatus())) {
            return PaymentEventOutcome.NOT_PAID;
        }
        if (!StripeCheckoutService.CURRENCY.equalsIgnoreCase(session.getCurrency())) {
            return PaymentEventOutcome.REJECTED_CURRENCY_MISMATCH;
        }
        Long paid = session.getAmountTotal();
        if (paid == null || paid != StripeCheckoutService.toMinorUnits(booking.getTotalAmount())) {
            return PaymentEventOutcome.REJECTED_AMOUNT_MISMATCH;
        }
        Map<String, String> metadata = session.getMetadata();
        String purchaserId = metadata == null
                ? null : metadata.get(StripeCheckoutService.PURCHASER_ID_METADATA);
        if (booking.getPurchaserId() == null
                || !booking.getPurchaserId().toString().equals(purchaserId)) {
            return PaymentEventOutcome.REJECTED_PURCHASER_MISMATCH;
        }
        if (!"PENDING_PAYMENT".equals(booking.getStatus())) {
            return PaymentEventOutcome.ALREADY_PROCESSED;
        }
        // Until it is paid, the booking stores the ID of the one Checkout Session created for it.
        if (!session.getId().equals(booking.getStripePaymentIntentId())) {
            return PaymentEventOutcome.REJECTED_SESSION_MISMATCH;
        }
        return PaymentEventOutcome.CONFIRMED;
    }

    private void confirm(Booking booking, PaymentDetails details) {
        booking.setStatus("CONFIRMED");
        if (details.paymentIntentId() != null) {
            booking.setStripePaymentIntentId(details.paymentIntentId()); // needed for refunds
        }
        bookingRepository.save(booking);
        bookingCommandService.generateReceiptPreview(booking.getId()); // creates the signed QR codes
    }

    private static StripeObject dataObject(Event event) throws EventDataObjectDeserializationException {
        EventDataObjectDeserializer deserializer = event.getDataObjectDeserializer();
        Optional<StripeObject> object = deserializer.getObject();
        // getObject() is empty when the Stripe account uses another API version than this SDK.
        // The few session fields read here are the same in both; a real failure throws, so the
        // event is retried instead of being lost.
        return object.isPresent() ? object.get() : deserializer.deserializeUnsafe();
    }

    private static PaymentDetails detailsOf(Session session) {
        return new PaymentDetails(parseUuid(session.getClientReferenceId()), session.getId(),
                session.getPaymentIntent(), session.getPaymentStatus(),
                session.getAmountTotal(), session.getCurrency());
    }

    private static PaymentDetails detailsOf(Charge charge, Booking booking) {
        return new PaymentDetails(booking == null ? null : booking.getId(), null, charge.getPaymentIntent(),
                Boolean.TRUE.equals(charge.getRefunded()) ? "refunded" : "partially_refunded",
                charge.getAmountRefunded(), charge.getCurrency());
    }

    private static UUID parseUuid(String value) {
        try {
            return value == null ? null : UUID.fromString(value);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static String sha256(String payload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }
}
