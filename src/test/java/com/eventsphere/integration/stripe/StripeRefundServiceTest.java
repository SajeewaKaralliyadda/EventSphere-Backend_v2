package com.eventsphere.integration.stripe;

import static org.assertj.core.api.Assertions.assertThat;

import com.stripe.Stripe;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/** Checks the real HTTP request against a local stand-in for the Stripe API. */
class StripeRefundServiceTest {

    private final StripeRefundService service = new StripeRefundService();
    private final UUID recordId = UUID.randomUUID();
    private final List<String> keys = new CopyOnWriteArrayList<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private String previousKey;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/refunds", exchange -> {
            boolean list = "GET".equals(exchange.getRequestMethod());
            if (!list) {
                keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
                bodies.add(URLDecoder.decode(new String(exchange.getRequestBody().readAllBytes(),
                        StandardCharsets.UTF_8), StandardCharsets.UTF_8));
            }
            String refund = "{\"id\":\"re_1\",\"object\":\"refund\",\"status\":\"succeeded\","
                    + "\"metadata\":{\"refund_record_id\":\"" + recordId + "\"}}";
            byte[] answer = (list ? "{\"object\":\"list\",\"data\":[" + refund + "]}" : refund)
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        previousKey = Stripe.apiKey;
        Stripe.apiKey = "placeholder";
        Stripe.overrideApiBase("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        Stripe.overrideApiBase(Stripe.LIVE_API_BASE);
        Stripe.apiKey = previousKey;
        server.stop(0);
    }

    @Test
    void retrySendsTheSameIdempotencyKey() throws Exception {
        service.refund("pi_1", 75_000, recordId);
        service.refund("pi_1", 75_000, recordId);

        assertThat(keys).containsExactly("refund-" + recordId, "refund-" + recordId);
        assertThat(bodies.get(0)).contains("payment_intent=pi_1", "amount=75000", recordId.toString());
    }

    @Test
    void findsAnEarlierRefundByRecordId() throws Exception {
        assertThat(service.findRefund("pi_1", recordId)).isPresent();
        assertThat(service.findRefund("pi_1", UUID.randomUUID())).isEmpty();
    }
}
