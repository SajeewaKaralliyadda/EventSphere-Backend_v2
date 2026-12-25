package com.eventsphere.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eventsphere.superadmin.payouts.application.command.MarkPayoutPaidCommand;
import com.eventsphere.superadmin.payouts.application.command.MarkPayoutPaidCommandHandler;
import com.eventsphere.superadmin.payouts.entity.Payout;
import com.eventsphere.superadmin.payouts.web.MarkPaidRequest;
import com.eventsphere.organizer.payouts.dto.MarkPayoutPaidRequest;
import com.eventsphere.organizer.ticketing.dto.RefundRequest;
import jakarta.persistence.EntityManager;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Policy 2.4 statement 5 (RSK-04): a payout is PAID only together with who, when, why and reference. */
@DataJpaTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"})
@Import(MarkPayoutPaidCommandHandler.class)
class PayoutRecordTest {

    @Autowired
    private MarkPayoutPaidCommandHandler handler;
    @Autowired
    private EntityManager em;

    @Test
    void recordsTheEvidenceOnceAndRefusesASecondPayment() {
        Payout payout = new Payout();
        payout.setTenantName("University A");
        payout.setTotalSales(new BigDecimal("1000.00"));
        payout.setNetPayout(new BigDecimal("950.00"));
        payout.setDate(LocalDate.now());
        em.persist(payout);
        UUID admin = UUID.randomUUID();

        handler.handle(new MarkPayoutPaidCommand(payout.getId(), " TRX-1 ", " May sales ", admin));
        em.flush();
        em.clear();

        Payout saved = em.find(Payout.class, payout.getId());
        assertThat(saved.getStatus()).isEqualTo(Payout.PayoutStatus.PAID);
        assertThat(saved.getPaidBy()).isEqualTo(admin);
        assertThat(saved.getPaidAt()).isNotNull();
        assertThat(saved.getTransactionRef()).isEqualTo("TRX-1");
        assertThat(saved.getPaymentReason()).isEqualTo("May sales");

        MarkPayoutPaidCommand again = new MarkPayoutPaidCommand(saved.getId(), "TRX-2", "x", UUID.randomUUID());
        assertThatThrownBy(() -> handler.handle(again)).isInstanceOf(IllegalStateException.class);
        assertThat(saved.getPaidBy()).isEqualTo(admin);
    }

    @Test
    void reasonIsRequiredOnAllThreeRequests() {
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        MarkPaidRequest superAdmin = new MarkPaidRequest();
        superAdmin.setTransactionRef("TRX-1");
        superAdmin.setReason(" ");

        assertThat(validator.validate(superAdmin)).hasSize(1);
        assertThat(validator.validate(new MarkPayoutPaidRequest("TRX-1", null))).hasSize(1);
        assertThat(validator.validate(new RefundRequest(BigDecimal.TEN, " "))).hasSize(1);
        assertThat(validator.validate(new RefundRequest(BigDecimal.TEN, "Cancelled"))).isEmpty();
    }
}
