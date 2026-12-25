package com.eventsphere.organizer.ticketing.service;

import com.eventsphere.notifications.event.ReceiptDispatchedEvent;
import com.eventsphere.integration.qrcode.QRCodeGenerator;
import com.eventsphere.integration.stripe.StripeRefundService;
import com.eventsphere.attendee.tickets.entity.AttendeeRefundRequest;
import com.eventsphere.attendee.tickets.repository.AttendeeRefundRequestRepository;
import com.eventsphere.identity.entity.User;
import com.eventsphere.identity.repository.UserRepository;
import com.eventsphere.organizer.events.entity.Event;
import com.eventsphere.organizer.events.repository.EventRepository;
import com.eventsphere.organizer.ticketing.dto.*;
import com.eventsphere.organizer.ticketing.entity.Attendee;
import com.eventsphere.organizer.ticketing.entity.Booking;
import com.eventsphere.organizer.ticketing.entity.PromoCode;
import com.eventsphere.organizer.ticketing.entity.TicketTier;
import com.eventsphere.organizer.ticketing.repository.AttendeeRepository;
import com.eventsphere.organizer.ticketing.repository.BookingRepository;
import com.eventsphere.organizer.ticketing.repository.PromoCodeRepository;
import com.eventsphere.organizer.ticketing.repository.TicketTierRepository;
import com.stripe.model.Refund;
import jakarta.mail.MessagingException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@Transactional
public class BookingCommandService {

    private final BookingRepository bookingRepository;
    private final AttendeeRepository attendeeRepository;
    private final EventRepository eventRepository;
    private final TicketTierRepository ticketTierRepository;
    private final PromoCodeRepository promoCodeRepository;
    private final QRCodeGenerator qrCodeGenerator;
    private final TicketTokenService ticketTokenService;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;
    private final StripeRefundService stripeRefundService;
    private final AttendeeRefundRequestRepository attendeeRefundRequestRepository;
    private final com.eventsphere.organizer.payouts.repository.OrganizerPayoutRepository payoutRepository;
    private final com.eventsphere.organizer.payouts.repository.OrganizerBankProfileRepository bankProfileRepository;
    private final UserRepository userRepository;

    @org.springframework.beans.factory.annotation.Value("${eventsphere.platform.fee-percentage:5}")
    private BigDecimal platformFeePercentage;

    public BookingCommandService(BookingRepository bookingRepository,
                                 AttendeeRepository attendeeRepository,
                                 EventRepository eventRepository,
                                 TicketTierRepository ticketTierRepository,
                                 PromoCodeRepository promoCodeRepository,
                                 QRCodeGenerator qrCodeGenerator,
                                 TicketTokenService ticketTokenService,
                                 org.springframework.context.ApplicationEventPublisher eventPublisher,
                                 StripeRefundService stripeRefundService,
                                 AttendeeRefundRequestRepository attendeeRefundRequestRepository,
                                 com.eventsphere.organizer.payouts.repository.OrganizerPayoutRepository payoutRepository,
                                 com.eventsphere.organizer.payouts.repository.OrganizerBankProfileRepository bankProfileRepository,
                                 UserRepository userRepository) {
        this.bookingRepository = bookingRepository;
        this.attendeeRepository = attendeeRepository;
        this.eventRepository = eventRepository;
        this.ticketTierRepository = ticketTierRepository;
        this.promoCodeRepository = promoCodeRepository;
        this.qrCodeGenerator = qrCodeGenerator;
        this.ticketTokenService = ticketTokenService;
        this.eventPublisher = eventPublisher;
        this.stripeRefundService = stripeRefundService;
        this.attendeeRefundRequestRepository = attendeeRefundRequestRepository;
        this.payoutRepository = payoutRepository;
        this.bankProfileRepository = bankProfileRepository;
        this.userRepository = userRepository;
    }

    // ─── Create Booking ────────────────────────────────────────────────────────

    /**
     * Issues a complimentary booking for the organizer's own event (Policy 2.4). It is always
     * zero-value, flagged, and attributed to the issuer, whatever the ticket tier normally costs.
     *
     * @param issuerId the signed-in user, taken from the verified token
     */
    public BookingResponse issueComplimentaryBooking(ComplimentaryBookingRequest request, UUID issuerId) {
        Event event = findEvent(request.eventId());
        List<TicketTier> tiers = findTiers(event, request.attendees());

        Booking booking = new Booking();
        booking.setEvent(event);
        booking.setPurchaserEmail(request.purchaserEmail());
        // Shows the ticket in the guest's wallet if they have an account; never a client-supplied ID.
        booking.setPurchaserId(userRepository.findByEmailIgnoreCase(request.purchaserEmail())
                .map(User::getId).orElse(null));
        booking.markComplimentary(issuerId);
        return BookingResponse.from(saveConfirmed(booking, tiers, request.attendees()));
    }

    /**
     * Confirms an attendee's own booking whose price is zero, either because the tickets are free or
     * because a promo code covers everything. Anything else must be paid through Stripe Checkout.
     */
    public BookingResponse createFreeBooking(UUID eventId, User purchaser, String promoCode,
                                             List<AttendeeInput> attendees) {
        Event event = findEvent(eventId);
        List<TicketTier> tiers = findTiers(event, attendees);
        BigDecimal total = tiers.stream().map(TicketTier::getPrice).reduce(BigDecimal.ZERO, BigDecimal::add);

        // Apply promo code if present
        if (promoCode != null && !promoCode.isBlank()) {
            PromoCode promo = promoCodeRepository.findByCode(promoCode.toUpperCase())
                    .orElseThrow(() -> new IllegalArgumentException("Promo code not found: " + promoCode));

            if (!promo.getEvent().getId().equals(event.getId())) {
                throw new IllegalArgumentException("Promo code is not valid for this event");
            }

            if (promo.getMaxUses() != null && promo.getUsesCount() >= promo.getMaxUses()) {
                throw new IllegalArgumentException("Promo code usage limit has been reached");
            }

            total = PromoCodeCommandService.calculateDiscounted(total, promo);

            // Increment uses_count
            promo.setUsesCount(promo.getUsesCount() + 1);
            promoCodeRepository.save(promo);
        }

        if (total.signum() != 0) {
            throw new IllegalStateException("This booking is not free and must be paid through checkout");
        }

        Booking booking = new Booking();
        booking.setEvent(event);
        booking.setPurchaserEmail(purchaser.getEmail());
        booking.setPurchaserId(purchaser.getId());
        booking.setTotalAmount(BigDecimal.ZERO);
        return BookingResponse.from(saveConfirmed(booking, tiers, attendees));
    }

    private Event findEvent(UUID eventId) {
        return eventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalArgumentException("Event not found: " + eventId));
    }

    private List<TicketTier> findTiers(Event event, List<AttendeeInput> attendees) {
        List<TicketTier> tiers = new ArrayList<>();
        for (AttendeeInput ai : attendees) {
            TicketTier tier = ticketTierRepository.findById(ai.ticketTierId())
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Ticket tier not found: " + ai.ticketTierId()));
            if (!tier.getEvent().getId().equals(event.getId())) {
                throw new IllegalArgumentException(
                        "Ticket tier " + ai.ticketTierId() + " does not belong to this event");
            }
            tiers.add(tier);
        }
        return tiers;
    }

    /** Stores a zero-value booking as CONFIRMED. QR codes are generated later, with the receipt. */
    private Booking saveConfirmed(Booking booking, List<TicketTier> tiers, List<AttendeeInput> attendees) {
        booking.setStatus("CONFIRMED");
        Booking savedBooking = bookingRepository.save(booking);

        for (int i = 0; i < attendees.size(); i++) {
            AttendeeInput ai = attendees.get(i);
            Attendee attendee = new Attendee();
            attendee.setBooking(savedBooking);
            attendee.setTicketTier(tiers.get(i));
            attendee.setAttendeeName(ai.attendeeName());
            attendee.setAttendeeEmail(ai.attendeeEmail());
            attendee.setCheckInStatus(false);
            attendeeRepository.save(attendee);
        }
        return savedBooking;
    }

    /**
     * Tickets and receipts exist only for confirmed bookings. Without this check, dispatching a
     * receipt would move an unpaid booking to a status the gate accepts (Policy 2.4).
     */
    private static void requireConfirmed(Booking booking) {
        if (!"CONFIRMED".equals(booking.getStatus()) && !"RECEIPT_DISPATCHED".equals(booking.getStatus())) {
            throw new IllegalStateException("Receipts are available only for confirmed bookings");
        }
    }

    // ─── Generate Receipt Preview ──────────────────────────────────────────────

    /**
     * Generates the receipt preview and QR codes for all attendees.
     * Does NOT send any email. Returns data for manual review on the Organizer frontend.
     */
    public ReceiptPreviewResponse generateReceiptPreview(UUID bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found: " + bookingId));

        requireConfirmed(booking);

        List<Attendee> attendees = attendeeRepository.findByBookingId(bookingId);

        // Generate QR Codes for attendees that don't have one yet
        for (Attendee attendee : attendees) {
            if (attendee.getQrCodeUrl() == null || attendee.getQrCodeUrl().isEmpty()) {
                try {
                    // Policy 2.3 (RSK-03): signed HMAC-SHA256 QR payload instead of plain-text UUIDs
                    String qrData = ticketTokenService.sign(
                            attendee.getId(),
                            booking.getEvent().getId(),
                            Instant.now());
                    String base64Qr = qrCodeGenerator.generateQRCodeBase64(qrData);
                    attendee.setQrCodeUrl(base64Qr);
                } catch (Exception e) {
                    throw new RuntimeException(
                            "Failed to generate QR Code for attendee " + attendee.getId(), e);
                }
            }
        }
        attendeeRepository.saveAll(attendees);

        List<AttendeeResponse> attendeeResponses = attendees.stream()
                .map(AttendeeResponse::from)
                .toList();

        String htmlBody = buildReceiptHtml(booking, attendees);

        return new ReceiptPreviewResponse(
                BookingResponse.from(booking),
                attendeeResponses,
                "Your Ticket Receipt for " + booking.getEvent().getTitle(),
                htmlBody
        );
    }

    // ─── Dispatch Receipt ──────────────────────────────────────────────────────

    /**
     * Final step: Organizer calls this to dispatch the receipt to the attendee.
     * Accepts an optional custom HTML body and optional manual file attachments.
     */
    public void dispatchReceipt(UUID bookingId, String customHtmlBody,
                                MultipartFile[] optionalAttachments) throws MessagingException {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found: " + bookingId));

        requireConfirmed(booking);

        String subject = "Your Tickets for " + booking.getEvent().getTitle();
        eventPublisher.publishEvent(new ReceiptDispatchedEvent(
                booking.getPurchaserEmail(), subject, customHtmlBody, optionalAttachments));

        booking.setStatus("RECEIPT_DISPATCHED");
        bookingRepository.save(booking);
    }

    // ─── Stripe Refund ─────────────────────────────────────────────────────────

    /**
     * Issues a percentage-based Stripe refund against the booking's payment intent.
     * Updates booking status to REFUNDED upon success.
     */
    public Refund issueRefund(UUID bookingId, double refundPercentage) throws Exception {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found: " + bookingId));

        if (booking.getStripePaymentIntentId() == null
                || booking.getStripePaymentIntentId().isBlank()) {
            throw new IllegalArgumentException(
                    "This booking has no Stripe Payment Intent on record — cannot refund");
        }

        if ("REFUNDED".equals(booking.getStatus())) {
            throw new IllegalStateException("This booking has already been refunded");
        }

        Refund refund = stripeRefundService.refundPayment(
                booking.getStripePaymentIntentId(), refundPercentage);

        booking.setStatus("REFUNDED");
        
        // Payout recalculation logic
        if (booking.getPayoutStatus() == com.eventsphere.organizer.ticketing.entity.BookingPayoutStatus.ACCOUNTED && booking.getPayoutId() != null) {
            com.eventsphere.organizer.payouts.entity.Payout payout = payoutRepository.findById(booking.getPayoutId()).orElse(null);
            if (payout != null) {
                BigDecimal refundAmount = booking.getTotalAmount().multiply(BigDecimal.valueOf(refundPercentage / 100.0));
                if (payout.getStatus() == com.eventsphere.organizer.payouts.entity.PayoutStatus.PENDING) {
                    payout.setTotalRevenue(payout.getTotalRevenue().subtract(refundAmount));
                    BigDecimal newPlatformFee = payout.getTotalRevenue().multiply(platformFeePercentage).divide(new BigDecimal("100"));
                    payout.setPlatformFee(newPlatformFee);
                    payout.setNetPayoutAmount(payout.getTotalRevenue().subtract(newPlatformFee));
                    payoutRepository.save(payout);
                } else if (payout.getStatus() == com.eventsphere.organizer.payouts.entity.PayoutStatus.PAID) {
                    com.eventsphere.organizer.payouts.entity.OrganizerBankProfile bankProfile = bankProfileRepository.findByTenantId(payout.getTenantId()).orElse(null);
                    if (bankProfile != null) {
                        BigDecimal effectiveRefund = refundAmount.subtract(refundAmount.multiply(platformFeePercentage).divide(new BigDecimal("100")));
                        bankProfile.setNegativeBalance(bankProfile.getNegativeBalance().add(effectiveRefund));
                        bankProfileRepository.save(bankProfile);
                    }
                }
            }
        }
        
        bookingRepository.save(booking);

        // Update the attendee refund request if it exists
        attendeeRefundRequestRepository.findByBookingId(bookingId).ifPresent(request -> {
            request.setStatus("APPROVED");
            attendeeRefundRequestRepository.save(request);
        });

        // Delete associated Attendee records to free up event capacity
        List<Attendee> attendees = attendeeRepository.findByBookingId(bookingId);
        attendeeRepository.deleteAll(attendees);

        return refund;
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private static String buildReceiptHtml(Booking booking, List<Attendee> attendees) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html>")
          .append("<body style=\"margin:0;padding:0;font-family:'Inter',sans-serif;background-color:#f1f5f9;\">")
          .append("<table width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" style=\"background-color:#f1f5f9;padding:40px 20px;\">")
          .append("<tr><td align=\"center\">")
          .append("<table width=\"600\" cellpadding=\"0\" cellspacing=\"0\" style=\"background-color:#ffffff;border-radius:16px;overflow:hidden;box-shadow:0 10px 25px -5px rgba(0,0,0,0.05);\">")
          .append("<tr><td style=\"background:linear-gradient(135deg, #1e3a8a 0%, #4f46e5 100%);padding:32px 40px;text-align:center;\">")
          .append("<h2 style=\"color:#ffffff;font-size:28px;font-weight:800;margin:0;letter-spacing:-0.5px;\">EventSphere</h2>")
          .append("</td></tr>")
          .append("<tr><td style=\"padding:40px;\">")
          .append("<h1 style=\"color:#0f172a;font-size:24px;font-weight:700;margin-top:0;margin-bottom:24px;\">🎟 Booking Confirmation</h1>")
          .append("<div style=\"background-color:#f8fafc;padding:24px;border-radius:12px;margin-bottom:32px;border:1px solid #e2e8f0;\">")
          .append("<p style=\"margin:0 0 12px 0;color:#334155;font-size:16px;\"><strong>Event:</strong> ").append(booking.getEvent().getTitle()).append("</p>")
          .append("<p style=\"margin:0 0 12px 0;color:#334155;font-size:16px;\"><strong>Total Amount Paid:</strong> $").append(booking.getTotalAmount()).append("</p>")
          .append("<p style=\"margin:0;color:#334155;font-size:16px;\"><strong>Status:</strong> <span style=\"color:#059669;font-weight:600;\">").append(booking.getStatus()).append("</span></p>")
          .append("</div>")
          .append("<h2 style=\"color:#0f172a;font-size:20px;font-weight:700;margin-top:0;margin-bottom:24px;\">Your Tickets</h2>");

        for (Attendee a : attendees) {
            sb.append("<div style=\"border:1px solid #e2e8f0;padding:24px;margin-bottom:16px;border-radius:12px;background-color:#ffffff;\">")
              .append("<p style=\"margin:0 0 8px 0;color:#0f172a;font-size:18px;font-weight:600;\">").append(a.getAttendeeName()).append("</p>")
              .append("<p style=\"margin:0 0 16px 0;color:#64748b;font-size:15px;\">Tier: ").append(a.getTicketTier().getName()).append("</p>");
            if (a.getQrCodeUrl() != null) {
                sb.append("<div style=\"text-align:center;padding:16px;background-color:#f8fafc;border-radius:8px;\">")
                  .append("<img src=\"").append(a.getQrCodeUrl())
                  .append("\" alt=\"QR Code\" width=\"200\" height=\"200\" style=\"display:block;margin:0 auto;\"/>")
                  .append("</div>");
            }
            sb.append("</div>");
        }

        sb.append("</td></tr>")
          .append("<tr><td style=\"background-color:#f8fafc;padding:24px 40px;text-align:center;border-top:1px solid #e2e8f0;\">")
          .append("<p style=\"color:#64748b;font-size:13px;margin:0 0 8px 0;\">This is an automated receipt from EventSphere. Please do not reply.</p>")
          .append("<p style=\"color:#94a3b8;font-size:12px;margin:0;\">&copy; 2026 EventSphere. All rights reserved.</p>")
          .append("</td></tr>")
          .append("</table></td></tr></table></body></html>");
        return sb.toString();
    }
}
