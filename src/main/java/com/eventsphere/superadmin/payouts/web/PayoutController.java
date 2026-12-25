package com.eventsphere.superadmin.payouts.web;

import org.springframework.security.access.prepost.PreAuthorize;
import com.eventsphere.superadmin.payouts.web.MarkPaidRequest;
import com.eventsphere.superadmin.payouts.web.PayoutDto;
import com.eventsphere.superadmin.payouts.application.command.MarkPayoutPaidCommand;
import com.eventsphere.superadmin.payouts.application.command.MarkPayoutPaidCommandHandler;
import com.eventsphere.superadmin.payouts.application.query.GetPayoutsQueryHandler;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@PreAuthorize("hasRole('SUPER_ADMIN')")
@RequestMapping("/api/v1/superadmin/payouts")
public class PayoutController {

    private final MarkPayoutPaidCommandHandler markPaidHandler;
    private final GetPayoutsQueryHandler getPayoutsHandler;

    public PayoutController(MarkPayoutPaidCommandHandler markPaidHandler, GetPayoutsQueryHandler getPayoutsHandler) {
        this.markPaidHandler = markPaidHandler;
        this.getPayoutsHandler = getPayoutsHandler;
    }

    @GetMapping
    public List<PayoutDto> listPayouts() {
        return getPayoutsHandler.handle();
    }

    @PutMapping("/{payoutId}/mark-paid")
    public PayoutDto markPaid(@PathVariable UUID payoutId, @Valid @RequestBody MarkPaidRequest body,
                              @AuthenticationPrincipal Jwt jwt) {
        MarkPayoutPaidCommand command = new MarkPayoutPaidCommand(
                payoutId, body.getTransactionRef(), body.getReason(), UUID.fromString(jwt.getSubject()));
        return markPaidHandler.handle(command);
    }
}
