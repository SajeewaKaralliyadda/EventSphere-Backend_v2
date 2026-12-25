package com.eventsphere.superadmin.payouts.application.command;

import java.util.UUID;

public record MarkPayoutPaidCommand(UUID payoutId, String transactionRef, String reason, UUID paidBy) {
}
