package com.eventsphere.attendee.booking.service;

import com.eventsphere.attendee.booking.dto.AttendeeBookingRequest;
import com.eventsphere.attendee.booking.dto.AttendeeBookingResponse;
import com.eventsphere.attendee.booking.dto.BookingStatusResponse;
import com.eventsphere.integration.stripe.StripeCheckoutService;
import com.eventsphere.organizer.events.entity.Event;
import com.eventsphere.organizer.events.repository.EventRepository;
import com.eventsphere.organizer.ticketing.entity.Booking;
import com.eventsphere.organizer.ticketing.entity.TicketTier;
import com.eventsphere.organizer.ticketing.repository.AttendeeRepository;
import com.eventsphere.organizer.ticketing.repository.BookingRepository;
import com.eventsphere.organizer.ticketing.repository.TicketTierRepository;
import com.eventsphere.organizer.ticketing.service.BookingCommandService;
import com.eventsphere.organizer.ticketing.dto.AttendeeInput;
import com.eventsphere.organizer.ticketing.dto.CreateBookingRequest;
import com.eventsphere.organizer.ticketing.entity.PromoCode;
import com.eventsphere.organizer.ticketing.repository.PromoCodeRepository;
import com.eventsphere.identity.entity.User;
import com.eventsphere.identity.repository.UserRepository;
import com.eventsphere.payments.entity.PaymentEventOutcome;
import com.eventsphere.payments.repository.PaymentEventRepository;
import com.stripe.model.checkout.Session;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Transactional
public class AttendeeBookingService {

    private final EventRepository eventRepository;
    private final TicketTierRepository ticketTierRepository;
    private final UserRepository userRepository;
    private final BookingRepository bookingRepository;
    private final AttendeeRepository attendeeRepository;
    private final StripeCheckoutService stripeCheckoutService;
    private final BookingCommandService bookingCommandService;
    private final PromoCodeRepository promoCodeRepository;
    private final PaymentEventRepository paymentEventRepository;

    public AttendeeBookingService(EventRepository eventRepository,
                                  TicketTierRepository ticketTierRepository,
                                  UserRepository userRepository,
                                  BookingRepository bookingRepository,
                                  AttendeeRepository attendeeRepository,
                                  StripeCheckoutService stripeCheckoutService,
                                  BookingCommandService bookingCommandService,
                                  PromoCodeRepository promoCodeRepository,
                                  PaymentEventRepository paymentEventRepository) {
        this.eventRepository = eventRepository;
        this.ticketTierRepository = ticketTierRepository;
        this.userRepository = userRepository;
        this.bookingRepository = bookingRepository;
        this.attendeeRepository = attendeeRepository;
        this.stripeCheckoutService = stripeCheckoutService;
        this.bookingCommandService = bookingCommandService;
        this.promoCodeRepository = promoCodeRepository;
        this.paymentEventRepository = paymentEventRepository;
    }

    public AttendeeBookingResponse initiateBooking(UUID eventId, AttendeeBookingRequest request, String userIdStr) throws Exception {
        UUID userId = UUID.fromString(userIdStr);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + userIdStr));

        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalArgumentException("Event not found: " + eventId));

        BigDecimal totalAmount = BigDecimal.ZERO;
        List<AttendeeInput> attendeeInputs = new ArrayList<>();

        for (Map.Entry<UUID, Integer> entry : request.tickets().entrySet()) {
            UUID tierId = entry.getKey();
            Integer quantity = entry.getValue();

            if (quantity <= 0) continue;

            TicketTier tier = ticketTierRepository.findById(tierId)
                    .orElseThrow(() -> new IllegalArgumentException("Ticket tier not found: " + tierId));

            if (!tier.getEvent().getId().equals(event.getId())) {
                throw new IllegalArgumentException("Ticket tier does not belong to this event");
            }

            // In a real app we'd check availability here
            
            for (int i = 0; i < quantity; i++) {
                totalAmount = totalAmount.add(tier.getPrice());
                attendeeInputs.add(new AttendeeInput(tierId, user.getFullName(), user.getEmail()));
            }
        }

        if (attendeeInputs.isEmpty()) {
            throw new IllegalArgumentException("No tickets selected");
        }

        PromoCode appliedPromo = null;
        if (request.promoCode() != null && !request.promoCode().isBlank()) {
            PromoCode promo = promoCodeRepository.findByCode(request.promoCode().toUpperCase())
                    .orElseThrow(() -> new IllegalArgumentException("Promo code not found"));
            
            // Validates promo applicability and limits before calculation
            if (!promo.getEvent().getId().equals(event.getId())) {
                throw new IllegalArgumentException("Promo code is not valid for this event");
            }
            if (promo.getValidUntil() != null && promo.getValidUntil().isBefore(java.time.LocalDateTime.now())) {
                throw new IllegalArgumentException("Promo code is expired or inactive");
            }
            if (promo.getMaxUses() != null && promo.getUsesCount() >= promo.getMaxUses()) {
                throw new IllegalArgumentException("Promo code usage limit reached");
            }
            
            if ("PERCENTAGE".equalsIgnoreCase(promo.getDiscountType())) {
                BigDecimal discount = totalAmount.multiply(promo.getDiscountValue()).divide(new BigDecimal("100"));
                totalAmount = totalAmount.subtract(discount);
            } else {
                totalAmount = totalAmount.subtract(promo.getDiscountValue());
            }
            if (totalAmount.compareTo(BigDecimal.ZERO) < 0) {
                totalAmount = BigDecimal.ZERO;
            }
            
            appliedPromo = promo;
        }

        if (totalAmount.compareTo(BigDecimal.ZERO) <= 0) {
            // Free booking, confirm immediately
            CreateBookingRequest createRequest = new CreateBookingRequest(
                    eventId,
                    user.getEmail(),
                    user.getId(),
                    request.promoCode(),
                    "FREE_BOOKING",
                    attendeeInputs
            );
            var response = bookingCommandService.createBooking(createRequest);
            return new AttendeeBookingResponse(response.id(), totalAmount, "CONFIRMED", null);
        }

        // Stripe minimum transaction is equivalent to 50 USD cents (approx 150-200 LKR).
        // Enforce a minimum paid transaction of 200 LKR.
        // Fails if total is below Stripe's minimum threshold to prevent checkout crashes
        if (totalAmount.compareTo(new BigDecimal("200")) < 0) {
            throw new IllegalArgumentException("The minimum transaction amount allowed by the payment gateway is Rs. 200. Please increase your ticket quantity or reduce the discount.");
        }

        // Paid booking: create PENDING_PAYMENT booking
        Booking booking = new Booking();
        booking.setEvent(event);
        booking.setPurchaserEmail(user.getEmail());
        booking.setPurchaserId(user.getId());
        booking.setTotalAmount(totalAmount);
        booking.setStatus("PENDING_PAYMENT");
        booking = bookingRepository.save(booking);

        if (appliedPromo != null) {
            appliedPromo.setUsesCount(appliedPromo.getUsesCount() + 1);
            promoCodeRepository.save(appliedPromo);
        }
        
        // Persist unconfirmed attendees
        for (AttendeeInput ai : attendeeInputs) {
            com.eventsphere.organizer.ticketing.entity.Attendee attendee = new com.eventsphere.organizer.ticketing.entity.Attendee();
            attendee.setBooking(booking);
            TicketTier tier = ticketTierRepository.findById(ai.ticketTierId()).orElseThrow();
            attendee.setTicketTier(tier);
            attendee.setAttendeeName(ai.attendeeName());
            attendee.setAttendeeEmail(ai.attendeeEmail());
            attendee.setCheckInStatus(false);
            attendeeRepository.save(attendee);
        }

        // Generate Stripe Checkout Session
        Session session = stripeCheckoutService.createCheckoutSession(booking.getId().toString(), user.getId(), event.getTitle(), totalAmount);
        
        booking.setStripePaymentIntentId(session.getId()); // Session ID until the webhook replaces it with the payment intent
        bookingRepository.save(booking);
        
        return new AttendeeBookingResponse(booking.getId(), totalAmount, "PENDING_PAYMENT", session.getUrl());
    }

    /**
     * Reports the state of the caller's own checkout. It changes nothing: only a signed Stripe event
     * can confirm a paid booking (Policy 2.4, RSK-04; see StripeWebhookService).
     */
    @Transactional(readOnly = true)
    public BookingStatusResponse getCheckoutStatus(String sessionId, UUID purchaserId) {
        // While unpaid, the booking holds the session ID. Once confirmed it holds the payment intent
        // instead, and the ledger links the session to the booking.
        return bookingRepository.findFirstByStripePaymentIntentIdAndPurchaserId(sessionId, purchaserId)
                .or(() -> paymentEventRepository
                        .findFirstByCheckoutSessionIdAndOutcome(sessionId, PaymentEventOutcome.CONFIRMED.name())
                        .flatMap(event -> bookingRepository.findByIdAndPurchaserId(event.getBookingId(), purchaserId)))
                .map(booking -> new BookingStatusResponse(booking.getId(), booking.getStatus()))
                // Same answer for "does not exist" and "belongs to someone else".
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Checkout not found"));
    }
}
