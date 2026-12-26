package com.eventsphere.organizer.ticketing.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * Request body for issuing a Stripe refund against a booking's payment intent.
 */
public record RefundRequest(

        @NotNull(message = "refundPercentage is required")
        @DecimalMin(value = "0.01", message = "refundPercentage must be > 0")
        @DecimalMax(value = "100.0", message = "refundPercentage must be <= 100")
        BigDecimal refundPercentage,

        /** Stored with the refund record (Policy 2.4 statement 5). */
        @NotBlank(message = "reason is required")
        @Size(max = 500, message = "reason must be at most 500 characters")
        String reason
) {}
