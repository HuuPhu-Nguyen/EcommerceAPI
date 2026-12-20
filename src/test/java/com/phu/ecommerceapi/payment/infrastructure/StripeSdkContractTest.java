package com.phu.ecommerceapi.payment.infrastructure;

import com.phu.ecommerceapi.config.AppProperties;
import com.phu.ecommerceapi.payment.application.PaymentProviderTimeoutException;
import com.phu.ecommerceapi.payment.application.StripePaymentIntentSnapshot;
import com.phu.ecommerceapi.payment.application.StripeRefundSnapshot;
import com.stripe.StripeClient;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runs the real Stripe SDK against a local HTTP server. How the SDK reports errors and pages
 * through lists decides whether a customer can be charged twice, so it is checked, not assumed.
 */
class StripeSdkContractTest {

    private static final String ERROR = "{\"error\":{\"type\":\"api_error\",\"message\":\"test error\"}}";

    private final Queue<Answer> answers = new ConcurrentLinkedQueue<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private HttpServer stripe;
    private StripeClientPaymentGateway gateway;
    private StripeProviderReadAdapter reads;

    @BeforeEach
    void startLocalStripe() throws IOException {
        stripe = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stripe.createContext("/", this::respond);
        stripe.start();

        StripeClient client = StripeClient.builder()
                .setApiKey("sk_test_safe_placeholder")
                .setApiBase("http://127.0.0.1:" + stripe.getAddress().getPort())
                .setMaxNetworkRetries(0)
                .build();
        gateway = new StripeClientPaymentGateway(
                new StripeSdkPaymentIntentClient(client),
                new StripeSdkRefundClient(client),
                appProperties()
        );
        reads = new StripeProviderReadAdapter(client, appProperties());
    }

    @AfterEach
    void stopLocalStripe() {
        stripe.stop(0);
    }

    @ParameterizedTest
    @ValueSource(ints = {409, 500, 502, 503})
    void outcomeIsUnknownAfterAnErrorThatDoesNotRuleOutACharge(int status) {
        answer(status, ERROR);
        answer(status, ERROR);

        assertOutcomeIsUnknown();
    }

    @Test
    void outcomeIsUnknownAfterAnUnreadableAnswer() {
        answer(200, "<html>proxy page</html>");
        answer(200, "<html>proxy page</html>");

        assertOutcomeIsUnknown();
    }

    @Test
    void outcomeIsUnknownWhenTheConnectionFails() {
        stripe.stop(0);

        assertOutcomeIsUnknown();
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 402, 403, 404, 429})
    void requestIsRejectedAfterAClearClientError(int status) {
        answer(status, ERROR);
        answer(status, ERROR);

        assertThatThrownBy(() -> gateway.createPaymentIntent(payment()))
                .isInstanceOf(StripePaymentGatewayException.class);
        assertThatThrownBy(() -> gateway.createRefund(refund()))
                .isInstanceOf(StripePaymentGatewayException.class);
    }

    @Test
    void findsOurPaymentOnALaterPage() {
        UUID paymentId = UUID.randomUUID();
        OffsetDateTime attemptedAt = OffsetDateTime.parse("2026-12-20T10:00:00Z");
        answer(200, page(true, object("pi_other", "payment_intent", "internalPaymentId", UUID.randomUUID())));
        answer(200, page(false, object("pi_ours", "payment_intent", "internalPaymentId", paymentId)));

        assertThat(reads.findPaymentIntent(paymentId, attemptedAt))
                .get()
                .extracting(StripePaymentIntentSnapshot::providerPaymentId, StripePaymentIntentSnapshot::status)
                .containsExactly("pi_ours", "succeeded");

        assertThat(requests.getFirst())
                .startsWith("GET /v1/payment_intents?")
                .contains("created[gte]=" + attemptedAt.minusHours(1).toEpochSecond())
                .contains("created[lte]=" + attemptedAt.plusHours(1).toEpochSecond());
        assertThat(requests.getLast()).contains("starting_after=pi_other");
    }

    @Test
    void findsOurRefundAmongTheRefundsOfThePayment() {
        UUID refundId = UUID.randomUUID();
        answer(200, page(
                false,
                object("re_other", "refund", "internalRefundId", UUID.randomUUID()),
                object("re_ours", "refund", "internalRefundId", refundId)
        ));

        assertThat(reads.findRefund(refundId, "pi_paid"))
                .get()
                .extracting(StripeRefundSnapshot::providerRefundId, StripeRefundSnapshot::status)
                .containsExactly("re_ours", "succeeded");

        assertThat(requests.getFirst()).startsWith("GET /v1/refunds?").contains("payment_intent=pi_paid");
    }

    @Test
    void reportsNoRecordWhenStripeHasNone() {
        answer(200, page(false));
        answer(200, page(false));

        assertThat(reads.findPaymentIntent(UUID.randomUUID(), OffsetDateTime.now())).isEmpty();
        assertThat(reads.findRefund(UUID.randomUUID(), "pi_paid")).isEmpty();
    }

    @Test
    void failedLookupIsNeverMistakenForNoRecord() {
        answer(500, ERROR);
        assertThatThrownBy(() -> reads.findPaymentIntent(UUID.randomUUID(), OffsetDateTime.now()))
                .isInstanceOf(RuntimeException.class);

        answer(200, page(true, object("pi_other", "payment_intent", "internalPaymentId", UUID.randomUUID())));
        answer(500, ERROR);
        assertThatThrownBy(() -> reads.findPaymentIntent(UUID.randomUUID(), OffsetDateTime.now()))
                .isInstanceOf(RuntimeException.class);
    }

    private void assertOutcomeIsUnknown() {
        assertThatThrownBy(() -> gateway.createPaymentIntent(payment()))
                .isInstanceOf(PaymentProviderTimeoutException.class);
        assertThatThrownBy(() -> gateway.createRefund(refund()))
                .isInstanceOf(PaymentProviderTimeoutException.class);
    }

    private void answer(int status, String body) {
        answers.add(new Answer(status, body));
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            exchange.getRequestBody().readAllBytes();
            requests.add(exchange.getRequestMethod() + " "
                    + URLDecoder.decode(exchange.getRequestURI().toString(), StandardCharsets.UTF_8));
            Answer answer = answers.remove();
            byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(answer.status(), body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private String page(boolean hasMore, String... objects) {
        return "{\"object\":\"list\",\"url\":\"/v1/test\",\"has_more\":%s,\"data\":[%s]}"
                .formatted(hasMore, String.join(",", objects));
    }

    private String object(String id, String type, String metadataKey, UUID internalId) {
        return "{\"id\":\"%s\",\"object\":\"%s\",\"status\":\"succeeded\",\"metadata\":{\"%s\":\"%s\"}}"
                .formatted(id, type, metadataKey, internalId);
    }

    private StripePaymentIntentCreateRequest payment() {
        return new StripePaymentIntentCreateRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                1000L,
                "USD",
                "pm_card_visa",
                "payment:stripe:42:contract:key",
                Map.of("providerCode", "stripe")
        );
    }

    private StripeRefundCreateRequest refund() {
        return new StripeRefundCreateRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "pi_paid",
                1000L,
                "USD",
                "refund:stripe:42:contract:key",
                Map.of("providerCode", "stripe")
        );
    }

    private AppProperties appProperties() {
        return new AppProperties(
                "test",
                "keycloak",
                new AppProperties.PaymentProviderProperties("stripe", List.of("stripe")),
                new AppProperties.FakeProvider("fake-webhook-secret"),
                new AppProperties.StripeProviderProperties(
                        "sk_test_safe_placeholder",
                        "whsec_test_safe_placeholder",
                        "",
                        2000,
                        5000
                )
        );
    }

    private record Answer(int status, String body) {
    }
}
