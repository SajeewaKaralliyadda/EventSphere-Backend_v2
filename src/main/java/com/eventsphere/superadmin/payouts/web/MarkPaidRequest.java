package com.eventsphere.superadmin.payouts.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Evidence required to mark a payout as paid (Policy 2.4 statement 5). */
public class MarkPaidRequest {

    @NotBlank(message = "transactionRef is required")
    @Size(max = 128, message = "transactionRef must be at most 128 characters")
    private String transactionRef;

    @NotBlank(message = "reason is required")
    @Size(max = 500, message = "reason must be at most 500 characters")
    private String reason;

    public String getTransactionRef() { return transactionRef; }
    public void setTransactionRef(String transactionRef) { this.transactionRef = transactionRef; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
}
