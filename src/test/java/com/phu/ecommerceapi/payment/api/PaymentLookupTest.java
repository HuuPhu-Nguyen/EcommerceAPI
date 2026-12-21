package com.phu.ecommerceapi.payment.api;

import com.jayway.jsonpath.JsonPath;
import com.phu.ecommerceapi.cart.infrastructure.CartRepo;
import com.phu.ecommerceapi.catalog.infrastructure.ProductModel;
import com.phu.ecommerceapi.catalog.infrastructure.ProductRepo;
import com.phu.ecommerceapi.customer.infrastructure.UserModel;
import com.phu.ecommerceapi.customer.infrastructure.UserRepo;
import com.phu.ecommerceapi.inventory.infrastructure.InventoryRecord;
import com.phu.ecommerceapi.inventory.infrastructure.InventoryRepository;
import com.phu.ecommerceapi.order.infrastructure.CustomerOrderRepository;
import com.phu.ecommerceapi.payment.infrastructure.PaymentIdempotencyRecordRepository;
import com.phu.ecommerceapi.payment.infrastructure.PaymentRecordRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.skyscreamer.jsonassert.JSONAssert;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.util.UUID;

import static com.phu.ecommerceapi.audit.AuditEventTestCleaner.clearAuditEvents;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentLookupTest {

    private static final String OWNER = "payment-lookup-owner@example.com";
    private static final String OTHER = "payment-lookup-other@example.com";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PaymentIdempotencyRecordRepository idempotencyRepository;

    @Autowired
    private PaymentRecordRepository paymentRepository;

    @Autowired
    private CustomerOrderRepository orderRepository;

    @Autowired
    private CartRepo cartRepo;

    @Autowired
    private UserRepo userRepo;

    @Autowired
    private ProductRepo productRepo;

    @Autowired
    private InventoryRepository inventoryRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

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
    void customerGetsTheirPaymentInTheSameShapeAsCreation() throws Exception {
        MvcResult created = createPayment(OWNER, paidOrder(OWNER), "lookup-payment-0001");
        String createdBody = created.getResponse().getContentAsString();
        String paymentId = JsonPath.read(createdBody, "$.paymentId");

        String lookedUpBody = mockMvc.perform(get("/payments/{paymentId}", paymentId).with(customer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.provider").value("fake"))
                .andReturn()
                .getResponse()
                .getContentAsString();

        JSONAssert.assertEquals(createdBody, lookedUpBody, true);
    }

    @Test
    void anotherCustomersPaymentIsForbidden() throws Exception {
        MvcResult created = createPayment(OWNER, paidOrder(OWNER), "lookup-payment-0002");
        String paymentId = JsonPath.read(created.getResponse().getContentAsString(), "$.paymentId");
        user(OTHER);

        mockMvc.perform(get("/payments/{paymentId}", paymentId).with(customer(OTHER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void unknownPaymentIsNotFound() throws Exception {
        user(OWNER);

        mockMvc.perform(get("/payments/{paymentId}", UUID.randomUUID()).with(customer(OWNER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Payment not found"));
    }

    private UUID paidOrder(String username) throws Exception {
        user(username);
        ProductModel product = product();
        long cartId = JsonPath.<Number>read(mockMvc.perform(post("/cart").with(customer(username, "cart:write")))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(), "$.cartId").longValue();

        mockMvc.perform(post("/cart/{cartId}/items", cartId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"productId": %d, "quantity": 2}
                                """.formatted(product.getProductId()))
                        .with(customer(username, "cart:write")))
                .andExpect(status().isOk());

        String orderId = JsonPath.read(mockMvc.perform(post("/checkout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cartId": %d}
                                """.formatted(cartId))
                        .with(customer(username, "checkout:write")))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(), "$.orderId");
        return UUID.fromString(orderId);
    }

    private MvcResult createPayment(String username, UUID orderId, String idempotencyKey) throws Exception {
        return mockMvc.perform(post("/payments")
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderId": "%s", "paymentMethodToken": "pm_approved"}
                                """.formatted(orderId))
                        .with(customer(username, "payment:create")))
                .andExpect(status().isOk())
                .andReturn();
    }

    private UserModel user(String username) {
        return userRepo.save(UserModel.builder()
                .identitySubject(username)
                .username(username)
                .email(username)
                .firstName("Payment")
                .lastName("Lookup")
                .build());
    }

    private ProductModel product() {
        ProductModel product = productRepo.save(ProductModel.builder()
                .name("Lookup Product")
                .price(new BigDecimal("10.00"))
                .currency("USD")
                .active(true)
                .build());
        inventoryRepository.save(new InventoryRecord(product.getProductId(), 10, 0));
        return product;
    }

    private RequestPostProcessor customer(String username) {
        return customer(username, "payment:read");
    }

    private RequestPostProcessor customer(String username, String scope) {
        return jwt()
                .jwt(token -> token.subject(username))
                .authorities(
                        new SimpleGrantedAuthority("ROLE_CUSTOMER"),
                        new SimpleGrantedAuthority("SCOPE_" + scope)
                );
    }
}
