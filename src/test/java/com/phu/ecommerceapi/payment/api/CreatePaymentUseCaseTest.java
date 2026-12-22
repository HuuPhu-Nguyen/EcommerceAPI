package com.phu.ecommerceapi.payment.api;

import com.jayway.jsonpath.JsonPath;
import com.phu.ecommerceapi.catalog.infrastructure.ProductModel;
import com.phu.ecommerceapi.catalog.infrastructure.ProductRepo;
import com.phu.ecommerceapi.customer.infrastructure.UserModel;
import com.phu.ecommerceapi.customer.infrastructure.UserRepo;
import com.phu.ecommerceapi.audit.infrastructure.AuditEventRecord;
import com.phu.ecommerceapi.audit.infrastructure.AuditEventRepository;
import com.phu.ecommerceapi.cart.infrastructure.CartModel;
import com.phu.ecommerceapi.cart.infrastructure.CartRepo;
import com.phu.ecommerceapi.inventory.infrastructure.InventoryRecord;
import com.phu.ecommerceapi.inventory.infrastructure.InventoryRepository;
import com.phu.ecommerceapi.ledger.domain.LedgerEntryDirection;
import com.phu.ecommerceapi.ledger.domain.LedgerTransactionType;
import com.phu.ecommerceapi.ledger.infrastructure.LedgerEntryRecord;
import com.phu.ecommerceapi.ledger.infrastructure.LedgerEntryRepository;
import com.phu.ecommerceapi.ledger.infrastructure.LedgerTransactionRecord;
import com.phu.ecommerceapi.ledger.infrastructure.LedgerTransactionRepository;
import com.phu.ecommerceapi.order.application.PaymentOrderSnapshot;
import com.phu.ecommerceapi.order.domain.OrderStatus;
import com.phu.ecommerceapi.order.infrastructure.CustomerOrderRecord;
import com.phu.ecommerceapi.order.infrastructure.CustomerOrderRepository;
import com.phu.ecommerceapi.payment.domain.PaymentStatus;
import com.phu.ecommerceapi.payment.application.PaymentAttemptService;
import com.phu.ecommerceapi.payment.infrastructure.PaymentIdempotencyRecord;
import com.phu.ecommerceapi.payment.infrastructure.PaymentIdempotencyRecordRepository;
import com.phu.ecommerceapi.payment.infrastructure.PaymentRecord;
import com.phu.ecommerceapi.payment.infrastructure.PaymentRecordRepository;
import com.phu.ecommerceapi.reconciliation.application.ReconciliationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static com.phu.ecommerceapi.audit.AuditEventTestCleaner.clearAuditEvents;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CreatePaymentUseCaseTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepo userRepo;

    @Autowired
    private ProductRepo productRepo;

    @Autowired
    private InventoryRepository inventoryRepository;

    @Autowired
    private CartRepo cartRepo;

    @Autowired
    private CustomerOrderRepository orderRepository;

    @Autowired
    private PaymentRecordRepository paymentRepository;

    @Autowired
    private PaymentIdempotencyRecordRepository idempotencyRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private LedgerTransactionRepository ledgerTransactionRepository;

    @Autowired
    private LedgerEntryRepository ledgerEntryRepository;

    @Autowired
    private ReconciliationService reconciliationService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PaymentAttemptService paymentAttemptService;

    @BeforeEach
    void resetData() {
        truncateLedger();
        clearAuditEvents(jdbcTemplate);
        idempotencyRepository.deleteAll();
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        cartRepo.deleteAll();
        inventoryRepository.deleteAll();
        productRepo.deleteAll();
        userRepo.deleteAll();
    }

    @AfterEach
    void cleanUpData() {
        resetData();
    }

    @Test
    void customerCanCreatePaymentForOwnedPendingOrder() throws Exception {
        String username = "payment-customer@example.com";
        UUID orderId = pendingOrder(username);

        mockMvc.perform(post("/payments")
                        .header("Idempotency-Key", "payment-key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(paymentJson(orderId, "pm_approved"))
                        .with(customerJwt(username, "payment:create")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").exists())
                .andExpect(jsonPath("$.orderId").value(orderId.toString()))
                .andExpect(jsonPath("$.provider").value("fake"))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.providerStatus").value("SUCCEEDED"))
                .andExpect(jsonPath("$.providerPaymentId").isNotEmpty())
                .andExpect(jsonPath("$.failureCode").doesNotExist())
                .andExpect(jsonPath("$.amount").value(20.00))
                .andExpect(jsonPath("$.currency").value("USD"));

        CustomerOrderRecord order = orderRepository.findById(orderId).orElseThrow();
        PaymentRecord payment = paymentRepository.findByOrderId(orderId).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(payment.getProviderCode()).isEqualTo("fake");
        assertThat(payment.getProviderIdempotencyKey())
                .isEqualTo("payment:fake:%d:%s:payment-key-1".formatted(payment.getCustomerId(), orderId));
        assertThat(payment.getProviderPaymentId()).startsWith("fake_");
        assertPaymentIdempotencyLinked(payment, "payment-key-1");
        assertBalancedPaymentLedger(payment);
        assertThat(auditActions()).contains("CHECKOUT_ORDER_CREATED", "PAYMENT_SUCCEEDED");
    }

    @Test
    void providerSuccessIsDurableWhenPaymentLedgerPostingFails() throws Exception {
        String username = "payment-ledger-fails@example.com";
        UUID orderId = pendingOrder(username);

        disableLedgerAccountCode("ORDER_REVENUE");
        try {
            createPayment(username, "payment-ledger-fails-key", paymentJson(orderId, "pm_approved"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value("Ledger account not found: ORDER_REVENUE"));

            CustomerOrderRecord order = orderRepository.findById(orderId).orElseThrow();
            PaymentRecord payment = paymentRepository.findByOrderId(orderId).orElseThrow();
            assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT);
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PROVIDER_SUCCEEDED_LEDGER_PENDING);
            assertThat(payment.getProviderPaymentId()).startsWith("fake_");
            assertThat(payment.getCompletedAt()).isNull();
            assertThat(ledgerTransactionRepository.findAll()).isEmpty();
            assertThat(auditActions()).doesNotContain("PAYMENT_SUCCEEDED");
        } finally {
            restoreLedgerAccounts();
        }
    }

    @Test
    void chargeTheLedgerHasNotRecordedYetStillBlocksAnotherCharge() throws Exception {
        String username = "payment-ledger-behind@example.com";
        UUID orderId = pendingOrder(username);

        disableLedgerAccountCode("ORDER_REVENUE");
        try {
            createPayment(username, "payment-ledger-behind-key-1", paymentJson(orderId, "pm_approved"))
                    .andExpect(status().isBadRequest());
        } finally {
            restoreLedgerAccounts();
        }

        createPayment(username, "payment-ledger-behind-key-2", paymentJson(orderId, "pm_approved"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(jsonPath("$.detail").value("Order already has a successful payment"));

        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(paymentRepository.findAll())
                .extracting(PaymentRecord::getStatus)
                .containsExactly(PaymentStatus.PROVIDER_SUCCEEDED_LEDGER_PENDING);
    }

    @Test
    void providerSuccessIsDurableWhenPaymentAuditRecordingFails() throws Exception {
        String username = "payment-audit-fails@example.com";
        UUID orderId = pendingOrder(username);
        String latestAuditHash = currentAuditHash();

        deleteAuditHashChainState();
        try {
            createPayment(username, "payment-audit-fails-key", paymentJson(orderId, "pm_approved"))
                    .andExpect(status().isInternalServerError());

            CustomerOrderRecord order = orderRepository.findById(orderId).orElseThrow();
            PaymentRecord payment = paymentRepository.findByOrderId(orderId).orElseThrow();
            assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT);
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PROVIDER_SUCCEEDED_LEDGER_PENDING);
            assertThat(payment.getProviderPaymentId()).startsWith("fake_");
            assertThat(payment.getCompletedAt()).isNull();
            assertThat(ledgerTransactionRepository.findAll()).isEmpty();
            assertThat(auditActions()).doesNotContain("PAYMENT_SUCCEEDED");
        } finally {
            restoreAuditHashChainState(latestAuditHash);
        }
    }

    @Test
    void repeatedIdempotentPaymentRequestReturnsSameStableResponse() throws Exception {
        String username = "payment-replay@example.com";
        UUID orderId = pendingOrder(username);
        String requestBody = paymentJson(orderId, "fake", "pm_approved");

        MvcResult firstResult = createPayment(username, "payment-key-2", requestBody)
                .andExpect(status().isOk())
                .andReturn();
        MvcResult replayResult = createPayment(username, "payment-key-2", requestBody)
                .andExpect(status().isOk())
                .andReturn();

        assertThat(replayResult.getResponse().getContentAsString())
                .isEqualTo(firstResult.getResponse().getContentAsString());
        assertThat(paymentRepository.findAll()).hasSize(1);
        assertThat(auditActions().stream().filter("PAYMENT_SUCCEEDED"::equals)).hasSize(1);
    }

    @Test
    void sameIdempotencyKeyWithDifferentBodyReturnsConflictBeforeOrderStateCheck() throws Exception {
        String username = "payment-conflict@example.com";
        UUID orderId = pendingOrder(username);

        createPayment(username, "payment-key-3", paymentJson(orderId, "pm_approved"))
                .andExpect(status().isOk());

        createPayment(username, "payment-key-3", paymentJson(orderId, "pm_card_declined"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(jsonPath("$.detail").value("Idempotency key was reused with a different request body"));
    }

    @Test
    void sameIdempotencyKeyWithDifferentProviderReturnsIdempotencyConflict() throws Exception {
        String username = "payment-provider-conflict@example.com";
        UUID orderId = pendingOrder(username);

        createPayment(username, "payment-provider-key-1", paymentJson(orderId, "fake", "pm_approved"))
                .andExpect(status().isOk());

        createPayment(username, "payment-provider-key-1", paymentJson(orderId, "stripe", "pm_approved"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(jsonPath("$.detail").value("Idempotency key was reused with a different request body"));
    }

    @Test
    void unknownProviderReturnsBadRequest() throws Exception {
        String username = "payment-unknown-provider@example.com";
        UUID orderId = pendingOrder(username);

        createPayment(username, "payment-provider-key-2", paymentJson(orderId, "unknown", "pm_approved"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.detail").value("Unknown payment provider: unknown"));

        assertThat(paymentRepository.findAll()).isEmpty();
        assertThat(idempotencyRepository.findAll()).isEmpty();
    }

    @Test
    void providerUnsupportedForOrderReturnsConflictBeforePaymentAttempt() throws Exception {
        String username = "payment-unsupported-provider@example.com";
        UUID orderId = pendingOrderWithoutCheckout(username, "Yen Payment Product", "1000.00", "JPY");

        createPayment(username, "payment-provider-key-3", paymentJson(orderId, "fake", "pm_approved"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(jsonPath("$.detail").value("Payment provider is not available for this order"));

        CustomerOrderRecord order = orderRepository.findById(orderId).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(paymentRepository.findAll()).isEmpty();
        assertThat(idempotencyRepository.findAll()).isEmpty();
    }

    @Test
    void providerFailurePersistsFailedPaymentAndDoesNotMarkOrderPaid() throws Exception {
        String username = "payment-failed@example.com";
        UUID orderId = pendingOrder(username);

        createPayment(username, "payment-key-4", paymentJson(orderId, "pm_card_declined"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("fake"))
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.providerStatus").value("FAILED"))
                .andExpect(jsonPath("$.failureCode").value("fake_declined"));

        CustomerOrderRecord order = orderRepository.findById(orderId).orElseThrow();
        PaymentRecord payment = paymentRepository.findByOrderId(orderId).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(ledgerTransactionRepository.findAll()).isEmpty();
        assertThat(auditActions()).contains("PAYMENT_FAILED");
        assertThat(auditActions()).doesNotContain("PAYMENT_SUCCEEDED");
    }

    @Test
    void failedAttemptLeavesOrderPayableAndSecondAttemptCanSucceed() throws Exception {
        String username = "payment-failed-retry@example.com";
        UUID orderId = pendingOrder(username);

        createPayment(username, "payment-key-failed-retry-1", paymentJson(orderId, "pm_card_declined"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));

        CustomerOrderRecord afterFailure = orderRepository.findById(orderId).orElseThrow();
        assertThat(afterFailure.getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT);

        createPayment(username, "payment-key-failed-retry-2", paymentJson(orderId, "pm_approved"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));

        CustomerOrderRecord afterRetry = orderRepository.findById(orderId).orElseThrow();
        PaymentRecord latestPayment = paymentRepository.findFirstByOrderIdOrderByCreatedAtDesc(orderId).orElseThrow();
        assertThat(afterRetry.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(latestPayment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(paymentRepository.findAll())
                .extracting(PaymentRecord::getStatus)
                .containsExactlyInAnyOrder(PaymentStatus.FAILED, PaymentStatus.SUCCEEDED);
        assertThat(ledgerTransactionRepository.findAll()).hasSize(1);
        assertThat(auditActions()).contains("PAYMENT_FAILED", "PAYMENT_SUCCEEDED");
    }

    @Test
    void pendingAttemptBlocksAnotherAttemptForSameOrder() throws Exception {
        String username = "payment-pending-blocks@example.com";
        UUID orderId = pendingOrder(username);
        CustomerOrderRecord order = orderRepository.findById(orderId).orElseThrow();
        String providerIdempotencyKey = "payment:fake:%d:%s:seed-pending".formatted(
                order.getCustomerId(),
                orderId
        );
        paymentRepository.saveAndFlush(PaymentRecord.pending(
                paymentOrder(order),
                "seed-pending",
                "fake",
                providerIdempotencyKey
        ));

        createPayment(username, "payment-key-pending-blocked", paymentJson(orderId, "pm_approved"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(jsonPath("$.detail").value("Order already has a payment attempt in progress"));

        CustomerOrderRecord unchangedOrder = orderRepository.findById(orderId).orElseThrow();
        assertThat(unchangedOrder.getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(paymentRepository.findAll()).hasSize(1);
        assertThat(idempotencyRepository.findAll()).isEmpty();
    }

    @Test
    void providerTimeoutLeavesOrderPayableButBlocksRetryUntilRecovery() throws Exception {
        String username = "payment-timeout-blocks@example.com";
        UUID orderId = pendingOrder(username);

        createPayment(username, "payment-key-timeout-1", paymentJson(orderId, "pm_provider_timeout"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("PROVIDER_TIMEOUT"))
                .andExpect(jsonPath("$.failureCode").value("provider_timeout"));

        CustomerOrderRecord afterTimeout = orderRepository.findById(orderId).orElseThrow();
        PaymentRecord timeoutPayment = paymentRepository.findByOrderId(orderId).orElseThrow();
        assertThat(afterTimeout.getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(timeoutPayment.getStatus()).isEqualTo(PaymentStatus.PROVIDER_TIMEOUT);

        createPayment(username, "payment-key-timeout-2", paymentJson(orderId, "pm_approved"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(jsonPath("$.detail").value("Order has a payment attempt with unknown provider outcome"));

        assertThat(paymentRepository.findAll()).hasSize(1);
        assertThat(idempotencyRepository.findAll()).hasSize(1);
        assertThat(auditActions()).contains("PAYMENT_PROVIDER_TIMEOUT");
        assertThat(auditActions()).doesNotContain("PAYMENT_SUCCEEDED");
    }

    @Test
    void timedOutPaymentTheProviderNeverReceivedIsFailedSoTheOrderCanBePaid() throws Exception {
        String username = "payment-timeout-settled@example.com";
        UUID orderId = pendingOrder(username);
        createPayment(username, "payment-key-settled-1", paymentJson(orderId, "pm_provider_timeout"))
                .andExpect(status().isServiceUnavailable());

        jdbcTemplate.update("UPDATE payment_record SET created_at = created_at - interval '16 minutes'");
        reconciliationService.runReport();

        createPayment(username, "payment-key-settled-2", paymentJson(orderId, "pm_approved"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));
    }

    @Test
    void successfulAttemptBlocksAnotherAttemptForSameOrder() throws Exception {
        String username = "payment-success-blocks@example.com";
        UUID orderId = pendingOrder(username);

        createPayment(username, "payment-key-success-blocks-1", paymentJson(orderId, "pm_approved"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));

        createPayment(username, "payment-key-success-blocks-2", paymentJson(orderId, "pm_approved"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(jsonPath("$.detail").value("Order is not payable"));

        CustomerOrderRecord order = orderRepository.findById(orderId).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(paymentRepository.findAll()).hasSize(1);
        assertThat(idempotencyRepository.findAll()).hasSize(1);
    }

    @Test
    void crossCustomerPaymentIsDeniedAndDoesNotCreatePayment() throws Exception {
        String owner = "payment-owner@example.com";
        String attacker = "payment-attacker@example.com";
        UUID orderId = pendingOrder(owner);
        user(attacker);

        createPayment(attacker, "payment-key-5", paymentJson(orderId, "pm_approved"))
                .andExpect(status().isForbidden());

        CustomerOrderRecord order = orderRepository.findById(orderId).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(paymentRepository.findAll()).isEmpty();
        assertThat(idempotencyRepository.findAll()).isEmpty();
        assertThat(auditActions()).doesNotContain("PAYMENT_SUCCEEDED", "PAYMENT_FAILED");
    }

    @Test
    void startingAnAttemptRechecksOwnershipUnderTheLock() throws Exception {
        UUID orderId = pendingOrder("payment-lock-owner@example.com");
        long attackerId = user("payment-lock-attacker@example.com").getId();

        assertThatThrownBy(() -> paymentAttemptService.startAttempt(
                attackerId,
                orderId,
                "payment-lock-key",
                "fake",
                "payment:fake:payment-lock-key"
        ))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Order does not belong to current user");

        assertThat(paymentRepository.findAll()).isEmpty();
    }

    @Test
    void oversizedPaymentRequestIsRejectedBeforePersistence() throws Exception {
        String requestBody = paymentJson(UUID.randomUUID(), "fake", "x".repeat(33_000));

        createPayment("payment-large-body@example.com", "payment-large-body-key", requestBody)
                .andExpect(status().is(413))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.detail").value("JSON request body is too large"));

        assertThat(paymentRepository.findAll()).isEmpty();
        assertThat(idempotencyRepository.findAll()).isEmpty();
    }

    @Test
    void overlongPaymentProviderIsRejectedBeforePersistence() throws Exception {
        createPayment(
                        "payment-provider-too-long@example.com",
                        "payment-provider-too-long-key",
                        paymentJson(UUID.randomUUID(), "p".repeat(33), "pm_approved")
                )
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        assertThat(paymentRepository.findAll()).isEmpty();
        assertThat(idempotencyRepository.findAll()).isEmpty();
    }

    @Test
    void overlongPaymentMethodTokenIsRejectedBeforePersistence() throws Exception {
        createPayment(
                        "payment-token-too-long@example.com",
                        "payment-token-too-long-key",
                        paymentJson(UUID.randomUUID(), "fake", "t".repeat(129))
                )
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        assertThat(paymentRepository.findAll()).isEmpty();
        assertThat(idempotencyRepository.findAll()).isEmpty();
    }

    private org.springframework.test.web.servlet.ResultActions createPayment(
            String username,
            String idempotencyKey,
            String requestBody
    ) throws Exception {
        return mockMvc.perform(post("/payments")
                .header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content(requestBody)
                .with(customerJwt(username, "payment:create")));
    }

    private UUID pendingOrder(String username) throws Exception {
        user(username);
        ProductModel product = product("Payment Product", 10);
        long cartId = createCart(username);
        addItem(username, cartId, product.getProductId(), 2);
        return checkout(username, cartId);
    }

    private UUID pendingOrderWithoutCheckout(
            String username,
            String productName,
            String price,
            String currency
    ) {
        UserModel customer = user(username);
        CartModel cart = cartRepo.save(new CartModel(customer.getId()));
        ProductModel product = product(productName, 10, price, currency);
        CustomerOrderRecord order = CustomerOrderRecord.pendingPayment(customer.getId(), cart.getId(), currency);
        order.addItem(product.getProductId(), product.getName(), 1, product.priceMoney());
        return orderRepository.save(order).getId();
    }

    private static PaymentOrderSnapshot paymentOrder(CustomerOrderRecord order) {
        return new PaymentOrderSnapshot(
                order.getId(),
                order.getCustomerId(),
                order.getStatus(),
                order.getTotalAmount(),
                order.getCurrency()
        );
    }

    private long createCart(String username) throws Exception {
        MvcResult result = mockMvc.perform(post("/cart")
                        .with(customerJwt(username, "cart:write")))
                .andExpect(status().isOk())
                .andReturn();

        Number cartId = JsonPath.read(result.getResponse().getContentAsString(), "$.cartId");
        return cartId.longValue();
    }

    private void addItem(String username, long cartId, long productId, int quantity) throws Exception {
        mockMvc.perform(post("/cart/{cartId}/items", cartId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "productId": %d,
                                  "quantity": %d
                                }
                                """.formatted(productId, quantity))
                        .with(customerJwt(username, "cart:write")))
                .andExpect(status().isOk());
    }

    private UUID checkout(String username, long cartId) throws Exception {
        MvcResult result = mockMvc.perform(post("/checkout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "cartId": %d
                                }
                                """.formatted(cartId))
                        .with(customerJwt(username, "checkout:write")))
                .andExpect(status().isOk())
                .andReturn();

        String orderId = JsonPath.read(result.getResponse().getContentAsString(), "$.orderId");
        return UUID.fromString(orderId);
    }

    private UserModel user(String username) {
        return userRepo.save(UserModel.builder()
                .identitySubject(username)
                .username(username)
                .email(username)
                .firstName("Payment")
                .lastName("Customer")
                .build());
    }

    private ProductModel product(String name, int availableQuantity) {
        return product(name, availableQuantity, "10.00", "USD");
    }

    private ProductModel product(String name, int availableQuantity, String price, String currency) {
        ProductModel product = productRepo.save(ProductModel.builder()
                .name(name)
                .price(new java.math.BigDecimal(price))
                .currency(currency)
                .active(true)
                .build());
        inventoryRepository.save(new InventoryRecord(product.getProductId(), availableQuantity, 0));
        return product;
    }

    private RequestPostProcessor customerJwt(String username, String scope) {
        return jwt()
                .jwt(jwt -> jwt
                        .subject(username)
                        .claim("preferred_username", username)
                        .claim("email", username))
                .authorities(
                        new SimpleGrantedAuthority("ROLE_CUSTOMER"),
                        new SimpleGrantedAuthority("SCOPE_" + scope)
                );
    }

    private String paymentJson(UUID orderId, String paymentMethodToken) {
        return paymentJson(orderId, null, paymentMethodToken);
    }

    private String paymentJson(UUID orderId, String provider, String paymentMethodToken) {
        if (provider == null) {
            return """
                    {
                      "orderId": "%s",
                      "paymentMethodToken": "%s"
                    }
                    """.formatted(orderId, paymentMethodToken);
        }
        return """
                {
                  "orderId": "%s",
                  "provider": "%s",
                  "paymentMethodToken": "%s"
                }
                """.formatted(orderId, provider, paymentMethodToken);
    }

    private void assertBalancedPaymentLedger(PaymentRecord payment) {
        LedgerTransactionRecord transaction = ledgerTransactionRepository
                .findByReferenceTypeAndReferenceIdAndTransactionType(
                        "PAYMENT",
                        payment.getId().toString(),
                        LedgerTransactionType.PAYMENT_CAPTURE
                )
                .orElseThrow();
        List<LedgerEntryRecord> entries = ledgerEntryRepository.findByTransactionId(transaction.getId());

        assertThat(entries).hasSize(2);
        assertThat(entries)
                .extracting(LedgerEntryRecord::getDirection)
                .containsExactlyInAnyOrder(LedgerEntryDirection.DEBIT, LedgerEntryDirection.CREDIT);
        assertThat(total(entries, LedgerEntryDirection.DEBIT)).isEqualByComparingTo(payment.getAmount());
        assertThat(total(entries, LedgerEntryDirection.CREDIT)).isEqualByComparingTo(payment.getAmount());
        assertThat(entries)
                .extracting(LedgerEntryRecord::getCurrency)
                .containsOnly(payment.getCurrency());
    }

    private BigDecimal total(List<LedgerEntryRecord> entries, LedgerEntryDirection direction) {
        return entries.stream()
                .filter(entry -> entry.getDirection() == direction)
                .map(LedgerEntryRecord::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private void truncateLedger() {
        jdbcTemplate.execute("TRUNCATE TABLE ledger_entry, ledger_transaction RESTART IDENTITY");
    }

    private void disableLedgerAccountCode(String accountCode) {
        jdbcTemplate.update(
                "UPDATE ledger_account SET code = ? WHERE code = ?",
                accountCode + "_DISABLED",
                accountCode
        );
    }

    private void restoreLedgerAccounts() {
        jdbcTemplate.update(
                """
                        UPDATE ledger_account
                        SET code = 'PAYMENT_PROVIDER_CLEARING'
                        WHERE id = '00000000-0000-0000-0000-000000000101'
                        """
        );
        jdbcTemplate.update(
                """
                        UPDATE ledger_account
                        SET code = 'ORDER_REVENUE'
                        WHERE id = '00000000-0000-0000-0000-000000000102'
                        """
        );
    }

    private String currentAuditHash() {
        List<String> hashes = jdbcTemplate.queryForList(
                "SELECT latest_hash FROM audit_hash_chain_state WHERE id = 1",
                String.class
        );
        return hashes.isEmpty() ? null : hashes.getFirst();
    }

    private void deleteAuditHashChainState() {
        jdbcTemplate.update("DELETE FROM audit_hash_chain_state WHERE id = 1");
    }

    private void restoreAuditHashChainState(String latestAuditHash) {
        jdbcTemplate.update(
                """
                        INSERT INTO audit_hash_chain_state (id, latest_hash, updated_at)
                        VALUES (1, ?, CURRENT_TIMESTAMP)
                        ON CONFLICT (id) DO UPDATE
                        SET latest_hash = EXCLUDED.latest_hash,
                            updated_at = EXCLUDED.updated_at
                        """,
                latestAuditHash
        );
    }

    private List<String> auditActions() {
        return auditEventRepository.findAll()
                .stream()
                .map(AuditEventRecord::getAction)
                .toList();
    }

    private void assertPaymentIdempotencyLinked(PaymentRecord payment, String idempotencyKey) {
        PaymentIdempotencyRecord idempotencyRecord = idempotencyRepository
                .findByCustomerIdAndEndpointAndOperationAndIdempotencyKey(
                        payment.getCustomerId(),
                        "/payments",
                        "CREATE_PAYMENT",
                        idempotencyKey
                )
                .orElseThrow();

        assertThat(idempotencyRecord.getResourceType()).isEqualTo("PAYMENT");
        assertThat(idempotencyRecord.getResourceId()).isEqualTo(payment.getId());
        assertThat(idempotencyRecord.getProviderCode()).isEqualTo(payment.getProviderCode());
        assertThat(idempotencyRecord.getProviderIdempotencyKey()).isEqualTo(payment.getProviderIdempotencyKey());
        assertThat(idempotencyRecord.getRecoveryStatus()).isEqualTo("NOT_REQUIRED");
    }
}
