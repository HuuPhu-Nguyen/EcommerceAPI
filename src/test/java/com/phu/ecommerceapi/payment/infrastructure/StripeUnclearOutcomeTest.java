package com.phu.ecommerceapi.payment.infrastructure;

import com.phu.ecommerceapi.cart.application.CartService;
import com.phu.ecommerceapi.catalog.infrastructure.ProductModel;
import com.phu.ecommerceapi.catalog.infrastructure.ProductRepo;
import com.phu.ecommerceapi.checkout.application.CheckoutService;
import com.phu.ecommerceapi.config.AppProperties;
import com.phu.ecommerceapi.customer.infrastructure.UserModel;
import com.phu.ecommerceapi.customer.infrastructure.UserRepo;
import com.phu.ecommerceapi.identity.application.CurrentUser;
import com.phu.ecommerceapi.inventory.infrastructure.InventoryRecord;
import com.phu.ecommerceapi.inventory.infrastructure.InventoryRepository;
import com.phu.ecommerceapi.ledger.infrastructure.LedgerTransactionRepository;
import com.phu.ecommerceapi.order.domain.OrderStatus;
import com.phu.ecommerceapi.order.infrastructure.CustomerOrderRepository;
import com.phu.ecommerceapi.payment.application.CreatePaymentCommand;
import com.phu.ecommerceapi.payment.application.CreatePaymentResult;
import com.phu.ecommerceapi.payment.application.CreatePaymentUseCase;
import com.phu.ecommerceapi.payment.application.CreateRefundCommand;
import com.phu.ecommerceapi.payment.application.CreateRefundResult;
import com.phu.ecommerceapi.payment.application.CreateRefundUseCase;
import com.phu.ecommerceapi.payment.application.PaymentAttemptService;
import com.phu.ecommerceapi.payment.application.StripePaymentIntentSnapshot;
import com.phu.ecommerceapi.payment.application.StripeProviderReadPort;
import com.phu.ecommerceapi.payment.application.StripeRefundSnapshot;
import com.phu.ecommerceapi.payment.domain.PaymentStatus;
import com.phu.ecommerceapi.payment.domain.RefundStatus;
import com.phu.ecommerceapi.reconciliation.application.ReconciliationReport;
import com.phu.ecommerceapi.reconciliation.application.ReconciliationService;
import com.phu.ecommerceapi.shared.api.ConflictException;
import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.ApiException;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.model.Refund;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.param.RefundCreateParams;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static com.phu.ecommerceapi.audit.AuditEventTestCleaner.clearAuditEvents;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What happens to the customer's money when Stripe acts on a request but its answer never arrives.
 * Runs the real gateway, webhook and reconciliation code against an in-memory Stripe.
 */
@SpringBootTest(properties = {
        "app.payment-provider.active=stripe",
        "app.payment-provider.enabled=fake,stripe",
        "app.stripe.secret-key=sk_test_safe_placeholder",
        "app.stripe.webhook-secret=" + StripeUnclearOutcomeTest.WEBHOOK_SECRET
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class StripeUnclearOutcomeTest {

    static final String WEBHOOK_SECRET = "whsec_test_unclear_outcome";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private FakeStripe stripe;

    @Autowired
    private CartService cartService;

    @Autowired
    private CheckoutService checkoutService;

    @Autowired
    private CreatePaymentUseCase createPaymentUseCase;

    @Autowired
    private CreateRefundUseCase createRefundUseCase;

    @Autowired
    private PaymentAttemptService paymentAttemptService;

    @Autowired
    private ReconciliationService reconciliationService;

    @Autowired
    private UserRepo userRepo;

    @Autowired
    private ProductRepo productRepo;

    @Autowired
    private InventoryRepository inventoryRepository;

    @Autowired
    private CustomerOrderRepository orderRepository;

    @Autowired
    private PaymentRecordRepository paymentRepository;

    @Autowired
    private RefundRecordRepository refundRepository;

    @Autowired
    private LedgerTransactionRepository ledgerTransactionRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetData() {
        stripe.reset();
        clearAuditEvents(jdbcTemplate);
        jdbcTemplate.execute("""
                TRUNCATE TABLE user_model, product_model, payment_idempotency_record, provider_webhook_event,
                    ledger_entry, ledger_transaction, reconciliation_run CASCADE
                """);
    }

    @AfterEach
    void cleanUpData() {
        resetData();
    }

    @Test
    void serverErrorAfterChargingCannotLeadToASecondCharge() throws Exception {
        PlacedOrder order = placeOrder();
        stripe.actThenFailWith(serverError());

        assertThat(pay(order, "first-try").httpStatus()).isEqualTo(503);
        assertThatThrownBy(() -> pay(order, "second-try"))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Order has a payment attempt with unknown provider outcome");

        deliverPaymentSucceeded(order).andExpect(jsonPath("$.status").value("PROCESSED"));
        assertPaidExactlyOnce(order);
    }

    @Test
    void webhookCompletesAPaymentThatTimedOut() throws Exception {
        PlacedOrder order = placeOrder();
        stripe.actThenFailWith(timeout());
        assertThat(pay(order, "timed-out").httpStatus()).isEqualTo(503);

        deliverPaymentSucceeded(order).andExpect(jsonPath("$.status").value("PROCESSED"));

        assertPaidExactlyOnce(order);
    }

    @Test
    void reconciliationCompletesAPaymentWhoseWebhookNeverCame() {
        PlacedOrder order = placeOrder();
        stripe.actThenFailWith(timeout());
        pay(order, "no-webhook");

        assertThat(reconciliationService.runReport().healthy()).isTrue();

        assertPaidExactlyOnce(order);
    }

    @Test
    void reconciliationCompletesAPaymentAfterACrash() {
        PlacedOrder order = placeOrder();
        UUID paymentId = paymentAttemptService.startAttempt(
                order.customerId(),
                order.id(),
                "crashed",
                "stripe",
                "payment:stripe:crashed:" + order.id()
        ).paymentId();
        stripe.charge("payment:stripe:crashed:" + order.id(), paymentId.toString());

        reconciliationService.runReport();

        assertPaidExactlyOnce(order);
    }

    @Test
    void paymentStripeNeverReceivedCanBeTriedAgainAfterAWhile() {
        PlacedOrder order = placeOrder();
        stripe.loseNextRequest();
        assertThat(pay(order, "lost").httpStatus()).isEqualTo(503);

        assertThat(issueCodes(reconciliationService.runReport())).containsExactly("PROVIDER_OUTCOME_UNKNOWN");
        assertThat(statusesOfPayments(order)).containsExactly(PaymentStatus.PROVIDER_TIMEOUT);

        letMinutesPassSincePayment(order, 16);
        assertThat(reconciliationService.runReport().healthy()).isTrue();
        assertThat(statusesOfPayments(order)).containsExactly(PaymentStatus.FAILED);

        assertThat(pay(order, "again").httpStatus()).isEqualTo(200);
        assertThat(statusOf(order)).isEqualTo(OrderStatus.PAID);
        assertThat(stripe.charges()).hasSize(1);
    }

    @Test
    void paymentStaysUnknownAndReportedWhileStripeCannotBeAsked() {
        PlacedOrder order = placeOrder();
        stripe.actThenFailWith(timeout());
        pay(order, "stripe-down");
        letMinutesPassSincePayment(order, 600);
        stripe.setReadsFail(true);

        assertThat(issueCodes(reconciliationService.runReport())).containsExactly("PROVIDER_OUTCOME_UNKNOWN");
        assertThat(statusesOfPayments(order)).containsExactly(PaymentStatus.PROVIDER_TIMEOUT);

        stripe.setReadsFail(false);
        reconciliationService.runReport();
        assertPaidExactlyOnce(order);
    }

    @Test
    void failureSeenWhileStripeMayStillBeWorkingIsNotFinal() {
        PlacedOrder order = placeOrder();
        stripe.setChargeStatus("requires_payment_method");
        stripe.actThenFailWith(timeout());
        pay(order, "still-working");

        reconciliationService.runReport();
        assertThat(statusesOfPayments(order)).containsExactly(PaymentStatus.PROVIDER_TIMEOUT);

        stripe.setChargeStatus("succeeded");
        reconciliationService.runReport();
        assertPaidExactlyOnce(order);
    }

    @Test
    void paymentStripeDeclinedIsFailedOnceTheRequestIsOver() {
        PlacedOrder order = placeOrder();
        stripe.setChargeStatus("requires_payment_method");
        stripe.actThenFailWith(timeout());
        pay(order, "declined-after-timeout");
        letMinutesPassSincePayment(order, 16);

        assertThat(reconciliationService.runReport().healthy()).isTrue();

        assertThat(statusesOfPayments(order)).containsExactly(PaymentStatus.FAILED);
        assertThat(paymentOf(order).getProviderPaymentId()).isEqualTo(stripe.onlyCharge().id());
    }

    @Test
    void paymentWaitingForTheCustomerIsRecordedAsPending() throws Exception {
        PlacedOrder order = placeOrder();
        stripe.setChargeStatus("requires_action");
        stripe.actThenFailWith(timeout());
        pay(order, "needs-3ds");
        letMinutesPassSincePayment(order, 16);

        reconciliationService.runReport();

        assertThat(statusesOfPayments(order)).containsExactly(PaymentStatus.PENDING);
        assertThat(paymentOf(order).getProviderPaymentId()).isEqualTo(stripe.onlyCharge().id());

        stripe.setChargeStatus("succeeded");
        deliverPaymentSucceeded(order).andExpect(jsonPath("$.status").value("PROCESSED"));
        assertPaidExactlyOnce(order);
    }

    @Test
    void repeatingTheRequestGivesTheRealOutcomeOnceItIsKnown() throws Exception {
        PlacedOrder order = placeOrder();
        stripe.actThenFailWith(timeout());
        CreatePaymentResult unknown = pay(order, "same-key");
        assertThat(pay(order, "same-key")).isEqualTo(unknown);

        deliverPaymentSucceeded(order);

        CreatePaymentResult settled = pay(order, "same-key");
        assertThat(settled.httpStatus()).isEqualTo(200);
        assertThat(settled.responseBody()).contains("\"status\":\"SUCCEEDED\"");
        assertThat(pay(order, "same-key")).isEqualTo(settled);
        assertPaidExactlyOnce(order);
    }

    @Test
    void lateSuccessForAPaymentWeGaveUpOnIsFlaggedInsteadOfApplied() throws Exception {
        PlacedOrder order = placeOrder();
        stripe.loseNextRequest();
        pay(order, "given-up");
        letMinutesPassSincePayment(order, 16);
        reconciliationService.runReport();
        assertThat(statusesOfPayments(order)).containsExactly(PaymentStatus.FAILED);

        stripe.charge("arrived-very-late", paymentOf(order).getId().toString());
        deliverPaymentSucceeded(order)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("RECONCILIATION_REQUIRED"));

        assertThat(statusOf(order)).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(ledgerTransactionRepository.count()).isZero();
        assertThat(reconciliationService.runReport().healthy()).isFalse();
    }

    @Test
    void webhookCompletesARefundThatTimedOut() throws Exception {
        PlacedOrder order = placeOrder();
        pay(order, "paid");
        stripe.actThenFailWith(timeout());
        assertThat(refund(order, "timed-out-refund").httpStatus()).isEqualTo(503);

        deliverRefundSucceeded(order).andExpect(jsonPath("$.status").value("PROCESSED"));

        assertRefundedExactlyOnce(order);
    }

    @Test
    void reconciliationCompletesARefundHiddenByAServerError() {
        PlacedOrder order = placeOrder();
        pay(order, "paid");
        stripe.actThenFailWith(serverError());
        CreateRefundResult unknown = refund(order, "refund-key");
        assertThat(unknown.httpStatus()).isEqualTo(503);
        assertThat(refund(order, "refund-key")).isEqualTo(unknown);

        reconciliationService.runReport();

        assertThat(refund(order, "refund-key").httpStatus()).isEqualTo(200);
        assertRefundedExactlyOnce(order);
    }

    @Test
    void refundStripeNeverReceivedIsFailedAfterAWhile() {
        PlacedOrder order = placeOrder();
        pay(order, "paid");
        stripe.loseNextRequest();
        refund(order, "lost-refund");
        assertThat(issueCodes(reconciliationService.runReport())).containsExactly("PROVIDER_OUTCOME_UNKNOWN");

        jdbcTemplate.update("UPDATE refund_record SET created_at = created_at - interval '16 minutes'");
        reconciliationService.runReport();

        assertThat(refundOf(order).getStatus()).isEqualTo(RefundStatus.FAILED);
        assertThat(statusOf(order)).isEqualTo(OrderStatus.PAID);
    }

    @Test
    void refundStripeNeverReceivedCanBeRetriedOnceItHasFailed() {
        PlacedOrder order = placeOrder();
        pay(order, "paid");
        stripe.loseNextRequest();
        refund(order, "lost-refund");
        jdbcTemplate.update("UPDATE refund_record SET created_at = created_at - interval '16 minutes'");
        reconciliationService.runReport();

        assertThat(refund(order, "retried-refund").httpStatus()).isEqualTo(200);

        assertThat(stripe.refunds()).hasSize(1);
        assertThat(refundStatusesOf(order)).containsExactly("FAILED", "SUCCEEDED");
        assertThat(statusOf(order)).isEqualTo(OrderStatus.REFUNDED);
        assertThat(ledgerTransactionRepository.count()).isEqualTo(2);
        assertThat(reconciliationService.runReport().healthy()).isTrue();
    }

    private List<String> refundStatusesOf(PlacedOrder order) {
        return jdbcTemplate.queryForList(
                "SELECT status FROM refund_record WHERE payment_id = ? ORDER BY created_at",
                String.class,
                paymentOf(order).getId()
        );
    }

    private void assertPaidExactlyOnce(PlacedOrder order) {
        assertThat(stripe.charges()).hasSize(1);
        assertThat(statusOf(order)).isEqualTo(OrderStatus.PAID);
        assertThat(statusesOfPayments(order)).containsExactly(PaymentStatus.SUCCEEDED);
        assertThat(paymentOf(order).getProviderPaymentId()).isEqualTo(stripe.onlyCharge().id());
        assertThat(ledgerTransactionRepository.count()).isEqualTo(1);
        assertThat(reconciliationService.runReport().healthy()).isTrue();
    }

    private void assertRefundedExactlyOnce(PlacedOrder order) {
        assertThat(stripe.refunds()).hasSize(1);
        assertThat(statusOf(order)).isEqualTo(OrderStatus.REFUNDED);
        assertThat(refundOf(order).getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(refundOf(order).getProviderRefundId()).isEqualTo(stripe.refunds().iterator().next().id());
        assertThat(ledgerTransactionRepository.count()).isEqualTo(2);
        InventoryRecord inventory = inventoryRepository.findById(order.productId()).orElseThrow();
        assertThat(inventory.getAvailableQuantity()).isEqualTo(10);
        assertThat(inventory.getReservedQuantity()).isZero();
        assertThat(reconciliationService.runReport().healthy()).isTrue();
    }

    private CreatePaymentResult pay(PlacedOrder order, String idempotencyKey) {
        return createPaymentUseCase.create(new CreatePaymentCommand(
                order.customer(),
                "unclear-outcome-" + idempotencyKey,
                "{\"orderId\":\"%s\"}".formatted(order.id()),
                order.id(),
                "stripe",
                "pm_card_visa"
        ));
    }

    private CreateRefundResult refund(PlacedOrder order, String idempotencyKey) {
        return createRefundUseCase.refund(new CreateRefundCommand(
                paymentOf(order).getId(),
                order.customer(),
                "unclear-outcome-" + idempotencyKey,
                "{\"reason\":\"customer_request\"}",
                "customer_request"
        ));
    }

    private ResultActions deliverPaymentSucceeded(PlacedOrder order) throws Exception {
        return deliverWebhook("payment_intent.succeeded", """
                {"id":"%s","object":"payment_intent","status":"succeeded","metadata":{"internalPaymentId":"%s"}}
                """.formatted(stripe.onlyCharge().id(), paymentOf(order).getId()));
    }

    private ResultActions deliverRefundSucceeded(PlacedOrder order) throws Exception {
        return deliverWebhook("refund.updated", """
                {"id":"%s","object":"refund","status":"succeeded","metadata":{"internalRefundId":"%s"}}
                """.formatted(stripe.refunds().iterator().next().id(), refundOf(order).getId()));
    }

    private ResultActions deliverWebhook(String type, String object) throws Exception {
        long timestamp = Instant.now().getEpochSecond();
        String body = """
                {"id":"evt_%s","created":%d,"type":"%s","data":{"object":%s}}
                """.formatted(UUID.randomUUID(), timestamp, type, object);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = HexFormat.of().formatHex(
                mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8))
        );
        return mockMvc.perform(post("/payments/provider-webhooks/stripe")
                .header("Stripe-Signature", "t=%d,v1=%s".formatted(timestamp, signature))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private PlacedOrder placeOrder() {
        String subject = "unclear-" + UUID.randomUUID() + "@example.com";
        UserModel user = userRepo.save(UserModel.builder()
                .identitySubject(subject)
                .username(subject)
                .email(subject)
                .firstName("Unclear")
                .lastName("Outcome")
                .build());
        ProductModel product = productRepo.save(ProductModel.builder()
                .name("Unclear Outcome Product")
                .price(new BigDecimal("10.00"))
                .active(true)
                .build());
        inventoryRepository.save(new InventoryRecord(product.getProductId(), 10, 0));

        CurrentUser customer = new CurrentUser(subject, subject, subject, Set.of("customer"), Set.of());
        long cartId = cartService.createCart(customer).cartId();
        cartService.addItem(cartId, product.getProductId(), 1, customer);
        UUID orderId = checkoutService.checkout(cartId, customer).orderId();
        return new PlacedOrder(orderId, product.getProductId(), user.getId(), customer);
    }

    private void letMinutesPassSincePayment(PlacedOrder order, int minutes) {
        jdbcTemplate.update(
                "UPDATE payment_record SET created_at = ? WHERE order_id = ?",
                OffsetDateTime.now().minusMinutes(minutes),
                order.id()
        );
    }

    private OrderStatus statusOf(PlacedOrder order) {
        return orderRepository.findById(order.id()).orElseThrow().getStatus();
    }

    private List<PaymentStatus> statusesOfPayments(PlacedOrder order) {
        return paymentRepository.findAll().stream()
                .filter(payment -> payment.getOrder().getId().equals(order.id()))
                .map(PaymentRecord::getStatus)
                .toList();
    }

    private PaymentRecord paymentOf(PlacedOrder order) {
        return paymentRepository.findByOrderId(order.id()).orElseThrow();
    }

    private RefundRecord refundOf(PlacedOrder order) {
        return refundRepository.findByPaymentId(paymentOf(order).getId()).orElseThrow();
    }

    private List<String> issueCodes(ReconciliationReport report) {
        return report.issues().stream().map(issue -> issue.code().name()).toList();
    }

    private static StripeException timeout() {
        return new ApiConnectionException("read timed out");
    }

    private static StripeException serverError() {
        return new ApiException("server error", "req_test", "api_error", 500, null);
    }

    private record PlacedOrder(UUID id, long productId, long customerId, CurrentUser customer) {
    }

    @TestConfiguration
    static class InMemoryStripeConfiguration {

        @Bean
        @Primary
        FakeStripe fakeStripe() {
            return new FakeStripe();
        }

        @Bean
        @Primary
        StripePaymentGateway fakeStripeGateway(FakeStripe stripe, AppProperties appProperties) {
            return new StripeClientPaymentGateway(stripe, stripe, appProperties);
        }
    }

    /**
     * Like Stripe, acts once per idempotency key. Unlike Stripe, fails to answer on request.
     */
    static final class FakeStripe implements StripePaymentIntentClient, StripeRefundClient, StripeProviderReadPort {

        record Movement(String id, String internalId) {
        }

        private final Map<String, Movement> charges = new LinkedHashMap<>();
        private final Map<String, Movement> refunds = new LinkedHashMap<>();
        private StripeException nextAnswer;
        private boolean loseNextRequest;
        private boolean readsFail;
        private String chargeStatus;

        void reset() {
            charges.clear();
            refunds.clear();
            nextAnswer = null;
            loseNextRequest = false;
            readsFail = false;
            chargeStatus = "succeeded";
        }

        void actThenFailWith(StripeException answer) {
            nextAnswer = answer;
        }

        void loseNextRequest() {
            loseNextRequest = true;
            nextAnswer = new ApiConnectionException("connection reset");
        }

        void setReadsFail(boolean readsFail) {
            this.readsFail = readsFail;
        }

        void setChargeStatus(String chargeStatus) {
            this.chargeStatus = chargeStatus;
        }

        void charge(String idempotencyKey, String internalPaymentId) {
            charges.putIfAbsent(idempotencyKey, new Movement("pi_" + UUID.randomUUID(), internalPaymentId));
        }

        Collection<Movement> charges() {
            return charges.values();
        }

        Collection<Movement> refunds() {
            return refunds.values();
        }

        Movement onlyCharge() {
            assertThat(charges).hasSize(1);
            return charges.values().iterator().next();
        }

        @Override
        public PaymentIntent create(PaymentIntentCreateParams params, RequestOptions options) throws StripeException {
            if (!loseNextRequest) {
                charge(options.getIdempotencyKey(), metadata(params.getMetadata(), "internalPaymentId"));
            }
            answerOrFail();
            PaymentIntent intent = new PaymentIntent();
            intent.setId(charges.get(options.getIdempotencyKey()).id());
            intent.setStatus(chargeStatus);
            return intent;
        }

        @Override
        public Refund create(RefundCreateParams params, RequestOptions options) throws StripeException {
            if (!loseNextRequest) {
                refunds.putIfAbsent(options.getIdempotencyKey(), new Movement(
                        "re_" + UUID.randomUUID(),
                        metadata(params.getMetadata(), "internalRefundId")
                ));
            }
            answerOrFail();
            Refund refund = new Refund();
            refund.setId(refunds.get(options.getIdempotencyKey()).id());
            refund.setStatus("succeeded");
            return refund;
        }

        @Override
        public Optional<StripePaymentIntentSnapshot> fetchPaymentIntent(String providerPaymentId) {
            return charge(movement -> movement.id().equals(providerPaymentId));
        }

        @Override
        public Optional<StripeRefundSnapshot> fetchRefund(String providerRefundId) {
            return refund(movement -> movement.id().equals(providerRefundId));
        }

        @Override
        public Optional<StripePaymentIntentSnapshot> findPaymentIntent(UUID paymentId, OffsetDateTime attemptedAt) {
            return charge(movement -> movement.internalId().equals(paymentId.toString()));
        }

        @Override
        public Optional<StripeRefundSnapshot> findRefund(UUID refundId, String providerPaymentId) {
            return refund(movement -> movement.internalId().equals(refundId.toString()));
        }

        private Optional<StripePaymentIntentSnapshot> charge(Predicate<Movement> wanted) {
            failReadIfAsked();
            return charges.values().stream().filter(wanted).findFirst()
                    .map(movement -> new StripePaymentIntentSnapshot(movement.id(), chargeStatus, null, null));
        }

        private Optional<StripeRefundSnapshot> refund(Predicate<Movement> wanted) {
            failReadIfAsked();
            return refunds.values().stream().filter(wanted).findFirst()
                    .map(movement -> new StripeRefundSnapshot(movement.id(), "succeeded", null, null));
        }

        private void failReadIfAsked() {
            if (readsFail) {
                throw new IllegalStateException("Stripe cannot be reached");
            }
        }

        private void answerOrFail() throws StripeException {
            StripeException answer = nextAnswer;
            nextAnswer = null;
            loseNextRequest = false;
            if (answer != null) {
                throw answer;
            }
        }

        private static String metadata(Object metadata, String key) {
            return String.valueOf(((Map<?, ?>) metadata).get(key));
        }
    }
}
