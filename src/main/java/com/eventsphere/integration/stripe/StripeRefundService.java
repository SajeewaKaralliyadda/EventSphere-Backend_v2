package com.eventsphere.integration.stripe;

import com.stripe.exception.StripeException;
import com.stripe.model.Refund;
import com.stripe.net.RequestOptions;
import com.stripe.param.RefundCreateParams;
import com.stripe.param.RefundListParams;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

@Service
public class StripeRefundService {

    private static final String RECORD_ID_METADATA = "refund_record_id";

    /**
     * Refunds part or all of a payment.
     *
     * @param amountMinor amount in cents, calculated by the server
     * @param recordId    the refund record; also the idempotency key, so a retry cannot refund twice
     */
    public Refund refund(String paymentIntentId, long amountMinor, UUID recordId) throws StripeException {
        RefundCreateParams params = RefundCreateParams.builder()
                .setPaymentIntent(paymentIntentId)
                .setAmount(amountMinor)
                .putMetadata(RECORD_ID_METADATA, recordId.toString())
                .build();
        return Refund.create(params, RequestOptions.builder()
                .setIdempotencyKey("refund-" + recordId)
                .build());
    }

    /** Finds the refund of an interrupted attempt. Stripe forgets idempotency keys after a day or so. */
    public Optional<Refund> findRefund(String paymentIntentId, UUID recordId) throws StripeException {
        RefundListParams params = RefundListParams.builder()
                .setPaymentIntent(paymentIntentId).setLimit(100L).build();
        return Refund.list(params).getData().stream()
                .filter(refund -> refund.getMetadata() != null
                        && recordId.toString().equals(refund.getMetadata().get(RECORD_ID_METADATA)))
                .findFirst();
    }
}
