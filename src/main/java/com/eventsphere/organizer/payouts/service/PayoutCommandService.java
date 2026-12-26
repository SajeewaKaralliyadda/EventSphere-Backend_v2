package com.eventsphere.organizer.payouts.service;

import com.eventsphere.organizer.events.entity.Event;
import com.eventsphere.organizer.events.repository.EventRepository;
import com.eventsphere.organizer.payouts.dto.OrganizerBankProfileRequest;
import com.eventsphere.organizer.payouts.entity.OrganizerBankProfile;
import com.eventsphere.organizer.payouts.entity.Payout;
import com.eventsphere.organizer.payouts.entity.PayoutStatus;
import com.eventsphere.organizer.payouts.repository.OrganizerBankProfileRepository;
import com.eventsphere.organizer.payouts.repository.OrganizerPayoutRepository;
import com.eventsphere.organizer.ticketing.entity.Booking;
import com.eventsphere.organizer.ticketing.entity.BookingPayoutStatus;
import com.eventsphere.organizer.ticketing.repository.BookingRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional
public class PayoutCommandService {

    private final OrganizerPayoutRepository payoutRepository;
    private final OrganizerBankProfileRepository bankProfileRepository;
    private final BookingRepository bookingRepository;
    private final EventRepository eventRepository;

    @Value("${eventsphere.platform.fee-percentage:5}")
    private BigDecimal platformFeePercentage;

    public PayoutCommandService(OrganizerPayoutRepository payoutRepository, OrganizerBankProfileRepository bankProfileRepository, BookingRepository bookingRepository, EventRepository eventRepository) {
        this.payoutRepository = payoutRepository;
        this.bankProfileRepository = bankProfileRepository;
        this.bookingRepository = bookingRepository;
        this.eventRepository = eventRepository;
    }

    public UUID createOrUpdateBankProfile(UUID tenantId, OrganizerBankProfileRequest request) {
        OrganizerBankProfile profile = bankProfileRepository.findByTenantId(tenantId)
                .orElse(new OrganizerBankProfile());
        
        profile.setTenantId(tenantId);
        profile.setAccountHolderName(request.accountHolderName());
        profile.setBankName(request.bankName());
        profile.setAccountNumber(request.accountNumber());
        profile.setRoutingNumber(request.routingNumber());

        if (profile.getNegativeBalance() == null) {
            profile.setNegativeBalance(BigDecimal.ZERO);
        }

        return bankProfileRepository.save(profile).getId();
    }

    public UUID requestPayout(UUID tenantId, UUID eventId) {
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalArgumentException("Event not found"));

        if (!event.getTenantId().equals(tenantId)) {
            throw new IllegalArgumentException("Event does not belong to tenant");
        }

        OrganizerBankProfile bankProfile = bankProfileRepository.findByTenantId(tenantId)
                .orElseThrow(() -> new IllegalStateException("Organizer Bank Profile is required to request payout"));

        Optional<Payout> existingPending = payoutRepository.findByEventIdAndStatus(eventId, PayoutStatus.PENDING);
        if (existingPending.isPresent()) {
            throw new IllegalStateException("A payout request is already pending for this event");
        }

        List<Booking> unaccountedBookings = bookingRepository.findUnaccountedConfirmedBookingsByEventId(eventId);
        if (unaccountedBookings.isEmpty()) {
            throw new IllegalStateException("No unaccounted revenue found for this event");
        }

        BigDecimal totalRevenue = unaccountedBookings.stream()
                .map(Booking::getTotalAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // Deduct negative balance if any
        BigDecimal effectiveRevenue = totalRevenue;
        BigDecimal appliedNegativeBalance = BigDecimal.ZERO;
        if (bankProfile.getNegativeBalance().compareTo(BigDecimal.ZERO) > 0) {
            if (totalRevenue.compareTo(bankProfile.getNegativeBalance()) >= 0) {
                effectiveRevenue = totalRevenue.subtract(bankProfile.getNegativeBalance());
                appliedNegativeBalance = bankProfile.getNegativeBalance();
                bankProfile.setNegativeBalance(BigDecimal.ZERO);
            } else {
                appliedNegativeBalance = totalRevenue;
                bankProfile.setNegativeBalance(bankProfile.getNegativeBalance().subtract(totalRevenue));
                effectiveRevenue = BigDecimal.ZERO;
            }
            bankProfileRepository.save(bankProfile);
        }

        BigDecimal platformFee = effectiveRevenue.multiply(platformFeePercentage).divide(new BigDecimal("100"));
        BigDecimal netPayoutAmount = effectiveRevenue.subtract(platformFee);

        Payout payout = new Payout();
        payout.setTenantId(tenantId);
        payout.setEvent(event);
        payout.setTotalRevenue(totalRevenue); // Total gross revenue from bookings
        payout.setPlatformFee(platformFee);
        payout.setNetPayoutAmount(netPayoutAmount); // Net payout after platform fee and negative balance deduction
        payout.setStatus(PayoutStatus.PENDING);
        payout.setBankProfile(bankProfile);

        Payout savedPayout = payoutRepository.save(payout);

        for (Booking booking : unaccountedBookings) {
            booking.setPayoutStatus(BookingPayoutStatus.ACCOUNTED);
            booking.setPayoutId(savedPayout.getId());
        }
        bookingRepository.saveAll(unaccountedBookings);

        return savedPayout.getId();
    }

    public void markPayoutPaid(UUID payoutId, UUID paidBy, String transactionRef, String reason) {
        Payout payout = payoutRepository.findByIdForUpdate(payoutId)
                .orElseThrow(() -> new IllegalArgumentException("Payout not found"));
        
        if (payout.getStatus() != PayoutStatus.PENDING) {
            throw new IllegalStateException("Only PENDING payouts can be marked as PAID");
        }

        payout.markPaid(paidBy, transactionRef, reason);
        payoutRepository.save(payout);
    }

    public void rejectPayout(UUID payoutId) {
        Payout payout = payoutRepository.findById(payoutId)
                .orElseThrow(() -> new IllegalArgumentException("Payout not found"));

        if (payout.getStatus() != PayoutStatus.PENDING) {
            throw new IllegalStateException("Only PENDING payouts can be rejected");
        }

        payout.setStatus(PayoutStatus.REJECTED);
        payoutRepository.save(payout);

        List<Booking> bookings = bookingRepository.findByPayoutId(payoutId);
        for (Booking booking : bookings) {
            booking.setPayoutStatus(BookingPayoutStatus.UNACCOUNTED);
            booking.setPayoutId(null);
        }
        bookingRepository.saveAll(bookings);
    }
}
