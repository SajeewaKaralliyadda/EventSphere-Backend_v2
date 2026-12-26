package com.eventsphere.organizer.payouts.controller;

import com.eventsphere.organizer.payouts.dto.MarkPayoutPaidRequest;
import com.eventsphere.organizer.payouts.dto.OrganizerBankProfileRequest;
import com.eventsphere.organizer.payouts.dto.OrganizerBankProfileResponse;
import com.eventsphere.organizer.payouts.dto.PayoutResponse;
import com.eventsphere.organizer.payouts.service.PayoutCommandService;
import com.eventsphere.organizer.payouts.service.PayoutQueryService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController("organizerPayoutController")
@RequestMapping("/api/v1/payouts")
public class PayoutController {

    private final PayoutCommandService payoutCommandService;
    private final PayoutQueryService payoutQueryService;

    public PayoutController(PayoutCommandService payoutCommandService, PayoutQueryService payoutQueryService) {
        this.payoutCommandService = payoutCommandService;
        this.payoutQueryService = payoutQueryService;
    }

    @GetMapping("/bank-profile/{tenantId}")
    @PreAuthorize("hasRole('SUPER_ADMIN') or @authz.isTenantAdminOf(#tenantId)")
    public ResponseEntity<OrganizerBankProfileResponse> getBankProfile(@PathVariable UUID tenantId) {
        return ResponseEntity.ok(payoutQueryService.getBankProfileByTenantId(tenantId));
    }

    @PostMapping("/bank-profile/{tenantId}")
    @PreAuthorize("@authz.isTenantAdminOf(#tenantId)")
    public ResponseEntity<UUID> updateBankProfile(
            @PathVariable UUID tenantId,
            @Valid @RequestBody OrganizerBankProfileRequest request) {
        return ResponseEntity.ok(payoutCommandService.createOrUpdateBankProfile(tenantId, request));
    }

    @GetMapping("/tenant/{tenantId}")
    @PreAuthorize("hasRole('SUPER_ADMIN') or @authz.isTenantAdminOf(#tenantId)")
    public ResponseEntity<List<PayoutResponse>> getPayoutsByTenant(@PathVariable UUID tenantId) {
        return ResponseEntity.ok(payoutQueryService.getPayoutsByTenantId(tenantId));
    }

    @GetMapping("/event/{eventId}")
    @PreAuthorize("hasRole('SUPER_ADMIN') or @authz.isTenantAdminOfEvent(#eventId)")
    public ResponseEntity<List<PayoutResponse>> getPayoutsByEvent(@PathVariable UUID eventId) {
        return ResponseEntity.ok(payoutQueryService.getPayoutsByEventId(eventId));
    }

    @PostMapping("/request/{tenantId}/{eventId}")
    @PreAuthorize("@authz.isTenantAdminOf(#tenantId)")
    public ResponseEntity<UUID> requestPayout(
            @PathVariable UUID tenantId,
            @PathVariable UUID eventId) {
        return ResponseEntity.ok(payoutCommandService.requestPayout(tenantId, eventId));
    }

    @GetMapping("/pending")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<List<PayoutResponse>> getPendingPayouts() {
        return ResponseEntity.ok(payoutQueryService.getPendingPayouts());
    }

    @PostMapping("/{payoutId}/mark-paid")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<Void> markPayoutPaid(
            @PathVariable UUID payoutId,
            @Valid @RequestBody MarkPayoutPaidRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        payoutCommandService.markPayoutPaid(payoutId, UUID.fromString(jwt.getSubject()),
                request.transactionRef().trim(), request.reason().trim());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{payoutId}/reject")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<Void> rejectPayout(@PathVariable UUID payoutId) {
        payoutCommandService.rejectPayout(payoutId);
        return ResponseEntity.ok().build();
    }
}
