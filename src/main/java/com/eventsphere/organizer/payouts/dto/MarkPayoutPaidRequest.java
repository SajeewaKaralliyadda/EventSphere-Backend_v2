package com.eventsphere.organizer.payouts.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Evidence required to mark a payout as paid (Policy 2.4 statement 5). */
public record MarkPayoutPaidRequest(

        @NotBlank(message = "transactionRef is required")
        @Size(max = 128, message = "transactionRef must be at most 128 characters")
        String transactionRef,

        @NotBlank(message = "reason is required")
        @Size(max = 500, message = "reason must be at most 500 characters")
        String reason
) {}
