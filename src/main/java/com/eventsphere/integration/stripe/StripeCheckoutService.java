package com.eventsphere.integration.stripe;

import com.stripe.Stripe;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

@Service
public class StripeCheckoutService {

    /** The only currency EventSphere charges in; the webhook rejects any other. */
    public static final String CURRENCY = "lkr";
    /** Policy 2.4 statement 2c: the booking ID travels in the metadata as well. */
    public static final String BOOKING_ID_METADATA = "booking_id";
    /** Session metadata key the webhook uses to check who the payment belongs to. */
    public static final String PURCHASER_ID_METADATA = "purchaser_id";

    @Value("${stripe.secret.key}")
    private String stripeSecretKey;

    @Value("${eventsphere.frontend-url}")
    private String frontendUrl;

    @PostConstruct
    public void init() {
        Stripe.apiKey = stripeSecretKey;
    }

    /**
     * Creates a Stripe Checkout Session for the booking.
     * 
     * @param bookingId The internal booking UUID.
     * @param purchaserId The user who is paying; checked again when Stripe reports the payment.
     * @param eventTitle The title of the event to show on Stripe.
     * @param totalAmount The total amount in USD (or applicable currency).
     * @return The created Stripe Session.
     */
    public Session createCheckoutSession(String bookingId, UUID purchaserId, String eventTitle, BigDecimal totalAmount) throws Exception {
        // Stripe APIs require all amounts to be specified in the smallest currency unit (cents/cents-equivalent)
        long amountInCents = toMinorUnits(totalAmount);

        SessionCreateParams params = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.PAYMENT)
                // The webhook (Policy 2.4) matches the payment to the booking and purchaser with these;
                // session_id in the success URL lets the client ask about this checkout.
                .setClientReferenceId(bookingId)
                .putMetadata(BOOKING_ID_METADATA, bookingId)
                .putMetadata(PURCHASER_ID_METADATA, purchaserId.toString())
                .setSuccessUrl(frontendUrl + "/attendee/checkout/success?session_id={CHECKOUT_SESSION_ID}")
                .setCancelUrl(frontendUrl + "/attendee/checkout/cancel") // Optional cancel route
                .addLineItem(
                        SessionCreateParams.LineItem.builder()
                                .setQuantity(1L)
                                .setPriceData(
                                        SessionCreateParams.LineItem.PriceData.builder()
                                                .setCurrency(CURRENCY) // Sri Lankan Rupee
                                                .setUnitAmount(amountInCents)
                                                .setProductData(
                                                        SessionCreateParams.LineItem.PriceData.ProductData.builder()
                                                                .setName("Tickets for " + eventTitle)
                                                                .build())
                                                .build())
                                .build())
                .build();

        return Session.create(params);
    }

    /**
     * Converts an amount to cents, rounding to two decimals the way the database column does, so the
     * amount charged and the amount expected by the webhook are always the same number.
     */
    public static long toMinorUnits(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();
    }
}
