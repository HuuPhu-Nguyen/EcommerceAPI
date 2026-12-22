package com.phu.ecommerceapi.order.infrastructure;

import com.phu.ecommerceapi.cart.infrastructure.CartModel;
import com.phu.ecommerceapi.cart.infrastructure.CartRepo;
import com.phu.ecommerceapi.customer.infrastructure.UserModel;
import com.phu.ecommerceapi.customer.infrastructure.UserRepo;
import com.phu.ecommerceapi.order.application.PaymentOrderPort;
import com.phu.ecommerceapi.order.domain.OrderStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class JpaPaymentOrderAdapterTest {

    @Autowired
    private PaymentOrderPort orders;

    @Autowired
    private CustomerOrderRepository orderRepository;

    @Autowired
    private CartRepo cartRepo;

    @Autowired
    private UserRepo userRepo;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void resetData() {
        orderRepository.deleteAll();
        cartRepo.deleteAll();
        userRepo.deleteAll();
    }

    @AfterEach
    void cleanUpData() {
        resetData();
    }

    @Test
    void lockHoldsTheOrderRowUntilTheTransactionEnds() {
        UUID orderId = pendingOrder();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertThat(orders.lock(orderId)).hasValueSatisfying(order -> assertThat(order.id()).isEqualTo(orderId));
            assertThatThrownBy(() -> lockFromAnotherTransaction(orderId))
                    .rootCause()
                    .isInstanceOfSatisfying(SQLException.class, error -> assertThat(error.getSQLState())
                            .as("PostgreSQL lock_not_available")
                            .isEqualTo("55P03"));
        });

        assertThat(lockFromAnotherTransaction(orderId)).isEqualTo(orderId);
    }

    @Test
    void changingAnOrderOutsideATransactionIsRefused() {
        UUID orderId = pendingOrder();

        assertThatThrownBy(() -> orders.markPaid(orderId))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus()).isEqualTo(OrderStatus.PENDING_PAYMENT);
    }

    private UUID lockFromAnotherTransaction(UUID orderId) {
        TransactionTemplate otherTransaction = new TransactionTemplate(transactionManager);
        otherTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return otherTransaction.execute(status -> jdbcTemplate.queryForObject(
                "select id from customer_order where id = ? for update nowait",
                UUID.class,
                orderId
        ));
    }

    private UUID pendingOrder() {
        UserModel customer = userRepo.save(UserModel.builder()
                .identitySubject("payment-order-port@example.com")
                .username("payment-order-port@example.com")
                .email("payment-order-port@example.com")
                .firstName("Payment")
                .lastName("Order")
                .build());
        CartModel cart = cartRepo.save(new CartModel(customer.getId()));
        return orderRepository.save(CustomerOrderRecord.pendingPayment(customer.getId(), cart.getId(), "USD")).getId();
    }
}
