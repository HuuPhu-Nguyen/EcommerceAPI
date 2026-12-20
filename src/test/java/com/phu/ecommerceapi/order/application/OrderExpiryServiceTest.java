package com.phu.ecommerceapi.order.application;

import com.phu.ecommerceapi.audit.application.AuditEventRecorder;
import com.phu.ecommerceapi.audit.infrastructure.AuditEventRepository;
import com.phu.ecommerceapi.cart.application.CartService;
import com.phu.ecommerceapi.cart.infrastructure.CartRepo;
import com.phu.ecommerceapi.catalog.infrastructure.ProductModel;
import com.phu.ecommerceapi.catalog.infrastructure.ProductRepo;
import com.phu.ecommerceapi.checkout.application.CheckoutService;
import com.phu.ecommerceapi.customer.infrastructure.UserModel;
import com.phu.ecommerceapi.customer.infrastructure.UserRepo;
import com.phu.ecommerceapi.identity.application.CurrentUser;
import com.phu.ecommerceapi.inventory.infrastructure.InventoryRecord;
import com.phu.ecommerceapi.inventory.infrastructure.InventoryRepository;
import com.phu.ecommerceapi.order.domain.OrderStatus;
import com.phu.ecommerceapi.order.infrastructure.CustomerOrderRepository;
import com.phu.ecommerceapi.payment.application.CreatePaymentCommand;
import com.phu.ecommerceapi.payment.application.CreatePaymentUseCase;
import com.phu.ecommerceapi.payment.application.PaymentAttemptService;
import com.phu.ecommerceapi.payment.infrastructure.PaymentIdempotencyRecordRepository;
import com.phu.ecommerceapi.payment.infrastructure.PaymentRecordRepository;
import com.phu.ecommerceapi.shared.api.ConflictException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.phu.ecommerceapi.audit.AuditEventTestCleaner.clearAuditEvents;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class OrderExpiryServiceTest {

    private static final int STOCK = 10;
    private static final int ORDERED = 3;

    @Autowired
    private OrderExpiryService orderExpiryService;

    @Autowired
    private OrderExpiryProperties properties;

    @Autowired
    private OrderPersistencePort orderPersistencePort;

    @Autowired
    private OrderPaymentStatusPort orderPaymentStatusPort;

    @Autowired
    private OrderStockReleaseService orderStockReleaseService;

    @Autowired
    private AuditEventRecorder auditEventRecorder;

    @Autowired
    private CartService cartService;

    @Autowired
    private CheckoutService checkoutService;

    @Autowired
    private CreatePaymentUseCase createPaymentUseCase;

    @Autowired
    private PaymentAttemptService paymentAttemptService;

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
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void resetData() {
        jdbcTemplate.execute("TRUNCATE TABLE ledger_entry, ledger_transaction RESTART IDENTITY");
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
    void unpaidOrderIsCancelledAndItsStockReturned() {
        PlacedOrder order = placeOrder();
        assertStock(order, STOCK - ORDERED, ORDERED);
        letPaymentWindowPass(order);

        assertThat(orderExpiryService.expireUnpaidOrders()).isEqualTo(1);

        assertThat(statusOf(order)).isEqualTo(OrderStatus.CANCELLED);
        assertStock(order, STOCK, 0);
        assertThat(auditEventRepository.findAll())
                .filteredOn(event -> event.getAction().equals("ORDER_EXPIRED"))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getResourceType()).isEqualTo("ORDER");
                    assertThat(event.getResourceId()).isEqualTo(order.id().toString());
                });
    }

    @Test
    void orderStillInsideThePaymentWindowIsLeftAlone() {
        PlacedOrder order = placeOrder();
        setAge(order, properties.paymentWindowMinutes() - 1);

        assertThat(orderExpiryService.expireUnpaidOrders()).isZero();

        assertStillHoldingStock(order, OrderStatus.PENDING_PAYMENT);
    }

    @Test
    void laterRunsDoNotReturnTheSameStockAgain() {
        PlacedOrder order = placeOrder();
        letPaymentWindowPass(order);

        assertThat(orderExpiryService.expireUnpaidOrders()).isEqualTo(1);
        assertThat(orderExpiryService.expireUnpaidOrders()).isZero();

        assertStock(order, STOCK, 0);
    }

    @Test
    void paidOrderKeepsItsStock() {
        PlacedOrder order = placeOrder();
        pay(order, "pm_approved");
        letPaymentWindowPass(order);

        assertThat(orderExpiryService.expireUnpaidOrders()).isZero();

        assertStillHoldingStock(order, OrderStatus.PAID);
    }

    @Test
    void orderWhosePaymentWasDeclinedExpires() {
        PlacedOrder order = placeOrder();
        pay(order, "pm_card_declined");
        letPaymentWindowPass(order);

        assertThat(orderExpiryService.expireUnpaidOrders()).isEqualTo(1);

        assertThat(statusOf(order)).isEqualTo(OrderStatus.CANCELLED);
        assertStock(order, STOCK, 0);
    }

    @Test
    void orderWhosePaymentMayStillSucceedKeepsItsStock() {
        PlacedOrder inProgress = placeOrder();
        startPayment(inProgress);
        letPaymentWindowPass(inProgress);
        PlacedOrder timedOut = placeOrder();
        pay(timedOut, "pm_provider_timeout");
        letPaymentWindowPass(timedOut);

        assertThat(orderExpiryService.expireUnpaidOrders()).isZero();

        assertStillHoldingStock(inProgress, OrderStatus.PENDING_PAYMENT);
        assertStillHoldingStock(timedOut, OrderStatus.PENDING_PAYMENT);
    }

    @Test
    void unresolvedPaymentsDoNotHoldUpTheOrdersBehindThem() {
        PlacedOrder timedOut = placeOrder();
        pay(timedOut, "pm_provider_timeout");
        setAge(timedOut, properties.paymentWindowMinutes() + 60);
        PlacedOrder unpaid = placeOrder();
        letPaymentWindowPass(unpaid);

        assertThat(expiryServiceWithBatchSize(1).expireUnpaidOrders()).isEqualTo(1);

        assertThat(statusOf(unpaid)).isEqualTo(OrderStatus.CANCELLED);
        assertStillHoldingStock(timedOut, OrderStatus.PENDING_PAYMENT);
    }

    @Test
    void oneFailingOrderIsRolledBackAndDoesNotStopTheRest() {
        PlacedOrder failing = placeOrder();
        setAge(failing, properties.paymentWindowMinutes() + 60);
        PlacedOrder unpaid = placeOrder();
        letPaymentWindowPass(unpaid);
        inventoryRepository.deleteById(failing.productId());

        assertThat(orderExpiryService.expireUnpaidOrders()).isEqualTo(1);

        assertThat(statusOf(failing)).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(statusOf(unpaid)).isEqualTo(OrderStatus.CANCELLED);
        assertStock(unpaid, STOCK, 0);
    }

    @Test
    void expiredOrderCanNoLongerBePaid() {
        PlacedOrder order = placeOrder();
        letPaymentWindowPass(order);
        orderExpiryService.expireUnpaidOrders();

        assertThatThrownBy(() -> pay(order, "pm_approved"))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Order is not payable");

        assertThat(paymentRepository.findAll()).isEmpty();
        assertStock(order, STOCK, 0);
    }

    @Test
    void paymentThatStartsWhileExpiryWaitsForTheOrderKeepsItOpen() throws Exception {
        PlacedOrder order = placeOrder();
        letPaymentWindowPass(order);

        List<Integer> expired = expireWhileOrderIsLocked(1, () -> startPayment(order));

        assertThat(expired).containsExactly(0);
        assertStillHoldingStock(order, OrderStatus.PENDING_PAYMENT);
    }

    @Test
    void simultaneousRunsReturnTheStockOnce() throws Exception {
        PlacedOrder order = placeOrder();
        letPaymentWindowPass(order);

        List<Integer> expired = expireWhileOrderIsLocked(2, () -> orderRepository.lockById(order.id()));

        assertThat(expired).containsExactlyInAnyOrder(0, 1);
        assertThat(statusOf(order)).isEqualTo(OrderStatus.CANCELLED);
        assertStock(order, STOCK, 0);
    }

    /**
     * Starts expiry on other threads while this one holds the order lock, and only lets go of the
     * lock once every run has picked the order and is waiting for it.
     */
    private List<Integer> expireWhileOrderIsLocked(int runs, Runnable lockOrder) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(runs);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                lockOrder.run();
                for (int run = 0; run < runs; run++) {
                    results.add(executor.submit(orderExpiryService::expireUnpaidOrders));
                }
                waitForBlockedConnections(runs);
            });

            List<Integer> expired = new ArrayList<>();
            for (Future<Integer> result : results) {
                expired.add(result.get(10, TimeUnit.SECONDS));
            }
            return expired;
        } finally {
            executor.shutdownNow();
        }
    }

    private void waitForBlockedConnections(int expected) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (System.nanoTime() < deadline) {
            Integer blocked = jdbcTemplate.queryForObject(
                    "SELECT count(DISTINCT pid) FROM pg_locks WHERE NOT granted",
                    Integer.class
            );
            if (blocked != null && blocked >= expected) {
                return;
            }
            sleepBriefly();
        }
        throw new AssertionError("Expiry never waited for the order lock");
    }

    private void sleepBriefly() {
        try {
            Thread.sleep(25);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for expiry", exception);
        }
    }

    private OrderExpiryService expiryServiceWithBatchSize(int batchSize) {
        return new OrderExpiryService(
                orderPersistencePort,
                orderPaymentStatusPort,
                orderStockReleaseService,
                auditEventRecorder,
                new OrderExpiryProperties(properties.paymentWindowMinutes(), batchSize),
                transactionManager
        );
    }

    private PlacedOrder placeOrder() {
        String subject = "expiry-" + UUID.randomUUID() + "@example.com";
        UserModel user = userRepo.save(UserModel.builder()
                .identitySubject(subject)
                .username(subject)
                .email(subject)
                .firstName("Expiry")
                .lastName("Customer")
                .build());
        ProductModel product = productRepo.save(ProductModel.builder()
                .name("Expiry Product")
                .price(new BigDecimal("10.00"))
                .active(true)
                .build());
        inventoryRepository.save(new InventoryRecord(product.getProductId(), STOCK, 0));

        CurrentUser customer = new CurrentUser(subject, subject, subject, Set.of("customer"), Set.of());
        long cartId = cartService.createCart(customer).cartId();
        cartService.addItem(cartId, product.getProductId(), ORDERED, customer);
        UUID orderId = checkoutService.checkout(cartId, customer).orderId();
        return new PlacedOrder(orderId, product.getProductId(), user.getId(), customer);
    }

    private void pay(PlacedOrder order, String paymentMethodToken) {
        createPaymentUseCase.create(new CreatePaymentCommand(
                order.customer(),
                "expiry-payment-" + UUID.randomUUID(),
                "{\"orderId\":\"%s\"}".formatted(order.id()),
                order.id(),
                "fake",
                paymentMethodToken
        ));
    }

    private void startPayment(PlacedOrder order) {
        String idempotencyKey = "expiry-payment-" + UUID.randomUUID();
        paymentAttemptService.startAttempt(
                order.customerId(),
                order.id(),
                idempotencyKey,
                "fake",
                "payment:fake:" + idempotencyKey
        );
    }

    private void letPaymentWindowPass(PlacedOrder order) {
        setAge(order, properties.paymentWindowMinutes() + 1);
    }

    private void setAge(PlacedOrder order, int minutes) {
        jdbcTemplate.update(
                "UPDATE customer_order SET created_at = ? WHERE id = ?",
                OffsetDateTime.now().minusMinutes(minutes),
                order.id()
        );
    }

    private OrderStatus statusOf(PlacedOrder order) {
        return orderRepository.findById(order.id()).orElseThrow().getStatus();
    }

    private void assertStillHoldingStock(PlacedOrder order, OrderStatus expectedStatus) {
        assertThat(statusOf(order)).isEqualTo(expectedStatus);
        assertStock(order, STOCK - ORDERED, ORDERED);
    }

    private void assertStock(PlacedOrder order, int availableQuantity, int reservedQuantity) {
        InventoryRecord inventory = inventoryRepository.findById(order.productId()).orElseThrow();
        assertThat(inventory.getAvailableQuantity()).isEqualTo(availableQuantity);
        assertThat(inventory.getReservedQuantity()).isEqualTo(reservedQuantity);
    }

    private record PlacedOrder(UUID id, long productId, long customerId, CurrentUser customer) {
    }
}
