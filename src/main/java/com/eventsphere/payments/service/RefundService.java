package com.eventsphere.payments.service;

import com.eventsphere.attendee.tickets.repository.AttendeeRefundRequestRepository;
import com.eventsphere.integration.stripe.StripeCheckoutService;
import com.eventsphere.integration.stripe.StripeRefundService;
import com.eventsphere.organizer.payouts.entity.Payout;
import com.eventsphere.organizer.payouts.entity.PayoutStatus;
import com.eventsphere.organizer.payouts.repository.OrganizerBankProfileRepository;
import com.eventsphere.organizer.payouts.repository.OrganizerPayoutRepository;
import com.eventsphere.organizer.ticketing.entity.Booking;
import com.eventsphere.organizer.ticketing.entity.BookingPayoutStatus;
import com.eventsphere.organizer.ticketing.repository.AttendeeRepository;
import com.eventsphere.organizer.ticketing.repository.BookingRepository;
import com.eventsphere.payments.entity.PaymentEventOutcome;
import com.eventsphere.payments.entity.RefundRecord;
import com.eventsphere.payments.repository.RefundRecordRepository;
import com.stripe.exception.StripeException;
import com.stripe.model.Charge;
import com.stripe.model.Refund;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Issues and records refunds (Policy 2.4 statement 5, RSK-04).
 *
 * <p>A refund has three steps: save who, why and how much; call Stripe outside any database
 * transaction; store the result. If the last step fails, the PENDING record remains and is completed
 * by a retry or by the charge.refunded webhook, whichever comes first. Every step locks the booking.
 */
@Service
public class RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundService.class);

    private static final Set<String> REFUNDABLE = Set.of("CONFIRMED", "RECEIPT_DISPATCHED", "REFUND_PENDING");
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final RefundRecordRepository refundRepository;
    private final BookingRepository bookingRepository;
    private final AttendeeRepository attendeeRepository;
    private final AttendeeRefundRequestRepository refundRequestRepository;
    private final OrganizerPayoutRepository payoutRepository;
    private final OrganizerBankProfileRepository bankProfileRepository;
    private final StripeRefundService stripeRefundService;
    private final TransactionTemplate transaction;
    private final BigDecimal platformFeePercentage;

    public RefundService(RefundRecordRepository refundRepository,
                         BookingRepository bookingRepository,
                         AttendeeRepository attendeeRepository,
                         AttendeeRefundRequestRepository refundRequestRepository,
                         OrganizerPayoutRepository payoutRepository,
                         OrganizerBankProfileRepository bankProfileRepository,
                         StripeRefundService stripeRefundService,
                         TransactionTemplate transaction,
                         @Value("${eventsphere.platform.fee-percentage:5}") BigDecimal platformFeePercentage) {
        this.refundRepository = refundRepository;
        this.bookingRepository = bookingRepository;
        this.attendeeRepository = attendeeRepository;
        this.refundRequestRepository = refundRequestRepository;
        this.payoutRepository = payoutRepository;
        this.bankProfileRepository = bankProfileRepository;
        this.stripeRefundService = stripeRefundService;
        this.transaction = transaction;
        this.platformFeePercentage = platformFeePercentage;
    }

    private record Attempt(UUID refundId, String paymentIntentId, long amountMinor, boolean resumed) {
    }

    /** @param issuerId the signed-in user, taken from the verified token */
    public RefundRecord issueRefund(UUID bookingId, BigDecimal percentage, String reason, UUID issuerId)
            throws StripeException {
        Attempt attempt = transaction.execute(status -> begin(bookingId, percentage, reason, issuerId));

        Refund refund;
        try {
            // An interrupted attempt may already have reached Stripe, so look before asking again.
            Optional<Refund> earlier = attempt.resumed()
                    ? stripeRefundService.findRefund(attempt.paymentIntentId(), attempt.refundId())
                    : Optional.empty();
            refund = earlier.isPresent() ? earlier.get() : stripeRefundService.refund(
                    attempt.paymentIntentId(), attempt.amountMinor(), attempt.refundId());
        } catch (StripeException ex) {
            if (wasRefused(ex)) {
                finish(bookingId, attempt.refundId(), null, false);
            }
            throw ex; // otherwise the outcome is unknown and the record stays PENDING
        }

        boolean accepted = !"failed".equals(refund.getStatus()) && !"canceled".equals(refund.getStatus());
        RefundRecord record = finish(bookingId, attempt.refundId(), refund.getId(), accepted);
        if (!accepted) {
            throw new IllegalStateException("Stripe could not complete this refund");
        }
        return record;
    }

    private Attempt begin(UUID bookingId, BigDecimal percentage, String reason, UUID issuerId) {
        Booking booking = lock(bookingId);
        if ("REFUNDED".equals(booking.getStatus())) {
            throw new IllegalStateException("This booking has already been refunded");
        }
        if (!REFUNDABLE.contains(booking.getStatus()) || booking.getStripePaymentIntentId() == null
                || booking.getStripePaymentIntentId().isBlank()) {
            throw new IllegalStateException("This booking has no completed Stripe payment to refund");
        }

        BigDecimal amount = booking.getTotalAmount().multiply(percentage)
                .divide(HUNDRED, 2, RoundingMode.HALF_UP);
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("The refund amount must be greater than zero");
        }

        List<RefundRecord> refunds = refundRepository.findByBookingIdOrderByCreatedAtAsc(bookingId);
        Optional<RefundRecord> pending = pending(refunds);
        if (pending.isPresent()) {
            if (pending.get().getAmount().compareTo(amount) != 0) {
                throw new IllegalStateException("A refund of Rs. " + pending.get().getAmount()
                        + " is already in progress for this booking. Retry with the same amount.");
            }
            return attempt(pending.get(), booking, true);
        }
        if (succeededTotal(refunds).add(amount).compareTo(booking.getTotalAmount()) > 0) {
            throw new IllegalStateException("The refund is larger than the amount not yet refunded");
        }
        return attempt(refundRepository.save(RefundRecord.issuedBy(
                issuerId, bookingId, amount, StripeCheckoutService.CURRENCY, reason.trim())), booking, false);
    }

    private static Attempt attempt(RefundRecord refund, Booking booking, boolean resumed) {
        return new Attempt(refund.getId(), booking.getStripePaymentIntentId(),
                StripeCheckoutService.toMinorUnits(refund.getAmount()), resumed);
    }

    private RefundRecord finish(UUID bookingId, UUID refundId, String stripeRefundId, boolean accepted) {
        return transaction.execute(status -> {
            Booking booking = lock(bookingId);
            RefundRecord refund = refundRepository.findById(refundId).orElseThrow();
            refund.linkRefund(stripeRefundId);
            // The webhook may have completed it already.
            if (refund.getStatus() == RefundRecord.Status.PENDING) {
                if (accepted) {
                    refund.succeed();
                    adjustPayout(booking, refund.getAmount());
                    closeBooking(booking);
                } else {
                    refund.fail();
                }
            }
            log.info("Refund {} for booking {} is {}", refundId, bookingId, refund.getStatus());
            return refundRepository.save(refund);
        });
    }

    /**
     * Applies a verified charge.refunded event: completes the matching record, or creates one for a
     * refund made directly in Stripe so that no refund goes unrecorded.
     *
     * @param booking the booking paid by this charge, already locked, or null if there is none
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentEventOutcome applyChargeRefund(Booking booking, Charge charge, String eventId) {
        if (booking == null) {
            return PaymentEventOutcome.REJECTED_BOOKING_NOT_FOUND;
        }
        if (!StripeCheckoutService.CURRENCY.equalsIgnoreCase(charge.getCurrency())) {
            return PaymentEventOutcome.REJECTED_CURRENCY_MISMATCH;
        }
        List<RefundRecord> refunds = refundRepository.findByBookingIdOrderByCreatedAtAsc(booking.getId());
        // Stripe reports the running total for the charge, not the size of the latest refund.
        long refunded = charge.getAmountRefunded() == null ? 0 : charge.getAmountRefunded();
        BigDecimal unrecorded = BigDecimal.valueOf(refunded, 2).subtract(succeededTotal(refunds));

        if (unrecorded.signum() <= 0) {
            refunds.stream().filter(r -> r.getStatus() == RefundRecord.Status.SUCCEEDED)
                    .forEach(r -> r.linkEvent(eventId));
            return PaymentEventOutcome.REFUND_CONFIRMED;
        }

        Optional<RefundRecord> pending = pending(refunds)
                .filter(r -> r.getAmount().compareTo(unrecorded) == 0);
        RefundRecord refund = pending.orElseGet(() -> RefundRecord.madeInStripe(
                booking.getId(), unrecorded, StripeCheckoutService.CURRENCY));
        refund.linkEvent(eventId);
        refund.succeed();
        refundRepository.save(refund);
        adjustPayout(booking, unrecorded);
        // A partial refund made in Stripe is recorded but does not take the tickets away.
        if (pending.isPresent() || Boolean.TRUE.equals(charge.getRefunded())) {
            closeBooking(booking);
        }
        return pending.isPresent() ? PaymentEventOutcome.REFUND_CONFIRMED : PaymentEventOutcome.REFUND_EXTERNAL;
    }

    /** Marks the booking REFUNDED and soft-deletes its tickets, which frees the event capacity. */
    private void closeBooking(Booking booking) {
        booking.setStatus("REFUNDED");
        bookingRepository.save(booking);
        refundRequestRepository.findByBookingId(booking.getId()).ifPresent(request -> {
            request.setStatus("APPROVED");
            refundRequestRepository.save(request);
        });
        attendeeRepository.softDeleteAsRefunded(booking.getId(), LocalDateTime.now());
    }

    /** Takes the refund out of a pending payout, or carries it to the next one if already paid. */
    private void adjustPayout(Booking booking, BigDecimal refundAmount) {
        if (booking.getPayoutStatus() != BookingPayoutStatus.ACCOUNTED || booking.getPayoutId() == null) {
            return;
        }
        Payout payout = payoutRepository.findById(booking.getPayoutId()).orElse(null);
        if (payout == null) {
            return;
        }
        if (payout.getStatus() == PayoutStatus.PENDING) {
            payout.setTotalRevenue(payout.getTotalRevenue().subtract(refundAmount));
            payout.setPlatformFee(platformFee(payout.getTotalRevenue()));
            payout.setNetPayoutAmount(payout.getTotalRevenue().subtract(payout.getPlatformFee()));
            payoutRepository.save(payout);
        } else if (payout.getStatus() == PayoutStatus.PAID) {
            bankProfileRepository.findByTenantId(payout.getTenantId()).ifPresent(profile -> {
                profile.setNegativeBalance(profile.getNegativeBalance()
                        .add(refundAmount.subtract(platformFee(refundAmount))));
                bankProfileRepository.save(profile);
            });
        }
    }

    private BigDecimal platformFee(BigDecimal amount) {
        return amount.multiply(platformFeePercentage).divide(HUNDRED);
    }

    private Booking lock(UUID bookingId) {
        return bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found: " + bookingId));
    }

    private static Optional<RefundRecord> pending(List<RefundRecord> refunds) {
        return refunds.stream().filter(r -> r.getStatus() == RefundRecord.Status.PENDING).findFirst();
    }

    private static BigDecimal succeededTotal(List<RefundRecord> refunds) {
        return refunds.stream().filter(r -> r.getStatus() == RefundRecord.Status.SUCCEEDED)
                .map(RefundRecord::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** True if Stripe definitely did not refund. Timeouts, conflicts, 429 and 5xx are not definite. */
    private static boolean wasRefused(StripeException ex) {
        Integer code = ex.getStatusCode();
        return code != null && code >= 400 && code < 500 && code != 409 && code != 429;
    }
}
