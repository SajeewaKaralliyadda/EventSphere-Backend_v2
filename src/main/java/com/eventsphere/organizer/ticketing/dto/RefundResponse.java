package com.eventsphere.organizer.ticketing.dto;

import java.math.BigDecimal;

/** Result of a refund. The Stripe refund ID is deliberately not returned (Policy 2.6 statement 2). */
public record RefundResponse(
        String status,
        BigDecimal amount,
        String currency,
        String message
) {}
