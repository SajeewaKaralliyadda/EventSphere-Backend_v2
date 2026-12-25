package com.eventsphere.payments;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.eventsphere.config.SecurityConfig;
import com.eventsphere.payments.controller.StripeWebhookController;
import com.eventsphere.payments.entity.PaymentEventOutcome;
import com.eventsphere.payments.service.StripeSignatureVerifier;
import com.eventsphere.payments.service.StripeWebhookService;
import com.eventsphere.security.SupabaseJwtAuthConverter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Policy 2.4 (RSK-04): only fresh events signed by Stripe pass, through the real security filters. */
@WebMvcTest(StripeWebhookController.class)
@Import({SecurityConfig.class, StripeSignatureVerifier.class})
class StripeWebhookControllerTest {

    @DynamicPropertySource
    static void secret(DynamicPropertyRegistry registry) {
        registry.add("stripe.webhook.secret", () -> StripeTestEvents.WEBHOOK_SECRET);
    }

    @Autowired
    private MockMvc mvc;
    @MockBean
    private StripeWebhookService webhookService;
    @MockBean
    private SupabaseJwtAuthConverter jwtAuthConverter;
    @MockBean
    private JwtDecoder jwtDecoder;

    private String payload;

    @BeforeEach
    void setUp() {
        payload = new StripeTestEvents.Checkout(UUID.randomUUID(), UUID.randomUUID()).json();
    }

    @Test
    void acceptsValidEventWithoutUserToken() throws Exception {
        when(webhookService.process(any(), anyString()))
                .thenReturn(Optional.of(PaymentEventOutcome.CONFIRMED));

        send(payload, sign(StripeTestEvents.WEBHOOK_SECRET, Instant.now()), 200);

        verify(webhookService).process(
                argThat(e -> "checkout.session.completed".equals(e.getType())), eq(payload));
    }

    @Test
    void rejectsEventSignedWithAnotherSecret() throws Exception {
        send(payload, sign("attacker-secret", Instant.now()), 400);
        verifyNoInteractions(webhookService);
    }

    @Test
    void rejectsPayloadChangedAfterSigning() throws Exception {
        String signature = sign(StripeTestEvents.WEBHOOK_SECRET, Instant.now());
        send(payload.replace("150000", "1"), signature, 400);
        verifyNoInteractions(webhookService);
    }

    @Test
    void rejectsOldSignature() throws Exception {
        send(payload, sign(StripeTestEvents.WEBHOOK_SECRET, Instant.now().minusSeconds(310)), 400);
        verifyNoInteractions(webhookService);
    }

    @Test
    void rejectsMissingOrMalformedSignature() throws Exception {
        mvc.perform(post(StripeWebhookController.PATH).content(payload)).andExpect(status().isBadRequest());
        send(payload, "", 400);
        send(payload, "not-a-signature", 400);
        send("{not json", "t=1,v1=00", 400);
        verifyNoInteractions(webhookService);
    }

    @Test
    void rejectsOversizedBody() throws Exception {
        send("x".repeat(512 * 1024 + 1), "t=1,v1=00", 413);
        verifyNoInteractions(webhookService);
    }

    @Test
    void acknowledgesReplay() throws Exception {
        when(webhookService.process(any(), anyString())).thenReturn(Optional.empty());
        send(payload, sign(StripeTestEvents.WEBHOOK_SECRET, Instant.now()), 200);
    }

    @Test
    void acknowledgesParallelDuplicateButNotOtherDatabaseErrors() throws Exception {
        when(webhookService.process(any(), anyString()))
                .thenThrow(new DataIntegrityViolationException("constraint"));

        when(webhookService.isRecorded(anyString())).thenReturn(true);
        send(payload, sign(StripeTestEvents.WEBHOOK_SECRET, Instant.now()), 200);

        when(webhookService.isRecorded(anyString())).thenReturn(false);
        send(payload, sign(StripeTestEvents.WEBHOOK_SECRET, Instant.now()), 500);
    }

    @Test
    void onlyPostIsPublic() throws Exception {
        mvc.perform(get(StripeWebhookController.PATH)).andExpect(status().isUnauthorized());
    }

    private String sign(String secret, Instant at) throws Exception {
        return StripeTestEvents.signature(payload, secret, at);
    }

    private void send(String body, String signature, int expectedStatus) throws Exception {
        mvc.perform(post(StripeWebhookController.PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Stripe-Signature", signature)
                        .content(body))
                .andExpect(status().is(expectedStatus));
    }
}
