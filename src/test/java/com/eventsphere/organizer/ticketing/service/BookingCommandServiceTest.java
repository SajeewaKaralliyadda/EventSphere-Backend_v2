package com.eventsphere.organizer.ticketing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

import com.eventsphere.identity.entity.User;
import com.eventsphere.integration.qrcode.QRCodeGenerator;
import com.eventsphere.integration.stripe.StripeRefundService;
import com.eventsphere.organizer.events.entity.Event;
import com.eventsphere.organizer.team.entity.Organizer;
import com.eventsphere.organizer.ticketing.dto.AttendeeInput;
import com.eventsphere.organizer.ticketing.dto.BookingResponse;
import com.eventsphere.organizer.ticketing.dto.ComplimentaryBookingRequest;
import com.eventsphere.organizer.ticketing.entity.Booking;
import com.eventsphere.organizer.ticketing.entity.PromoCode;
import com.eventsphere.organizer.ticketing.entity.TicketTier;
import com.eventsphere.organizer.ticketing.repository.AttendeeRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Policy 2.4 (RSK-04): no booking is confirmed without a Stripe event unless it is worth zero. */
@DataJpaTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"})
@Import(BookingCommandService.class)
class BookingCommandServiceTest {

    @Autowired
    private BookingCommandService service;
    @Autowired
    private AttendeeRepository attendeeRepository;
    @Autowired
    private EntityManager em;
    @MockBean
    private QRCodeGenerator qrCodeGenerator;
    @MockBean
    private TicketTokenService ticketTokenService;
    @MockBean
    private StripeRefundService stripeRefundService;

    private final UUID issuerId = UUID.randomUUID();
    private Event event;

    @BeforeEach
    void setUp() {
        event = newEvent();
    }

    @Test
    void complimentaryBookingIsZeroValueFlaggedAndAttributed() {
        BookingResponse response = service.issueComplimentaryBooking(new ComplimentaryBookingRequest(
                event.getId(), "guest@example.test", guests(tier(event, "1500.00"))), issuerId);

        em.flush();
        em.clear();
        Booking saved = em.find(Booking.class, response.id());
        assertThat(saved.isComplimentary()).isTrue();
        assertThat(saved.getIssuedBy()).isEqualTo(issuerId);
        assertThat(saved.getTotalAmount()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(saved.getStripePaymentIntentId()).isNull();
        assertThat(saved.getStatus()).isEqualTo("CONFIRMED");
        assertThat(attendeeRepository.findByBookingId(saved.getId())).hasSize(1);
    }

    @Test
    void complimentaryBookingCannotUseAnotherEventsTier() {
        List<AttendeeInput> guests = guests(tier(newEvent(), "1500.00"));
        assertThatThrownBy(() -> service.issueComplimentaryBooking(
                new ComplimentaryBookingRequest(event.getId(), "guest@example.test", guests), issuerId))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void attendeeCanBookFreeTicketsButTheyAreNotComplimentary() {
        BookingResponse response = service.createFreeBooking(
                event.getId(), purchaser(), null, guests(tier(event, "0.00")));

        assertThat(response.status()).isEqualTo("CONFIRMED");
        assertThat(response.complimentary()).isFalse();
        assertThat(response.stripePaymentIntentId()).isNull();
    }

    @Test
    void promoCodeMustCoverTheWholePriceToSkipPayment() {
        promo("ALLFREE", "100");
        promo("HALF", "50");
        List<AttendeeInput> guests = guests(tier(event, "1500.00"));

        assertThat(service.createFreeBooking(event.getId(), purchaser(), "ALLFREE", guests).status())
                .isEqualTo("CONFIRMED");
        assertThatThrownBy(() -> service.createFreeBooking(event.getId(), purchaser(), "HALF", guests))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.createFreeBooking(event.getId(), purchaser(), null, guests))
                .isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING_PAYMENT", "REFUND_PENDING", "REFUNDED"})
    void noTicketsOrReceiptsForUnconfirmedBookings(String status) {
        Booking booking = new Booking();
        booking.setEvent(event);
        booking.setPurchaserEmail("buyer@example.test");
        booking.setTotalAmount(new BigDecimal("1500.00"));
        booking.setStatus(status);
        em.persist(booking);

        assertThatThrownBy(() -> service.generateReceiptPreview(booking.getId()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.dispatchReceipt(booking.getId(), "x", null))
                .isInstanceOf(IllegalStateException.class);
        assertThat(booking.getStatus()).isEqualTo(status);
        verifyNoInteractions(ticketTokenService);
    }

    private Event newEvent() {
        Organizer organizer = new Organizer();
        organizer.setUserId(UUID.randomUUID());
        organizer.setTenantId(UUID.randomUUID());
        organizer.setOrganizationName("Test club");
        em.persist(organizer);
        Event created = new Event();
        created.setOrganizer(organizer);
        created.setTitle("Test event");
        created.setEventDate(LocalDateTime.now().plusDays(30));
        created.setTotalCapacity(100);
        em.persist(created);
        return created;
    }

    private TicketTier tier(Event owner, String price) {
        TicketTier tier = new TicketTier();
        tier.setEvent(owner);
        tier.setName("General");
        tier.setPrice(new BigDecimal(price));
        tier.setCapacity(50);
        em.persist(tier);
        return tier;
    }

    private void promo(String code, String percent) {
        PromoCode promo = new PromoCode();
        promo.setEvent(event);
        promo.setCode(code);
        promo.setDiscountType("PERCENTAGE");
        promo.setDiscountValue(new BigDecimal(percent));
        promo.setUsesCount(0);
        em.persist(promo);
    }

    private static List<AttendeeInput> guests(TicketTier tier) {
        return List.of(new AttendeeInput(tier.getId(), "Guest", "guest@example.test"));
    }

    private static User purchaser() {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setEmail("buyer@example.test");
        return user;
    }
}
