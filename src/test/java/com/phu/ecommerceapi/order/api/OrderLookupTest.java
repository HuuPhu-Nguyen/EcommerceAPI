package com.phu.ecommerceapi.order.api;

import com.phu.ecommerceapi.cart.infrastructure.CartModel;
import com.phu.ecommerceapi.cart.infrastructure.CartRepo;
import com.phu.ecommerceapi.catalog.infrastructure.ProductModel;
import com.phu.ecommerceapi.catalog.infrastructure.ProductRepo;
import com.phu.ecommerceapi.customer.infrastructure.UserModel;
import com.phu.ecommerceapi.customer.infrastructure.UserRepo;
import com.phu.ecommerceapi.inventory.infrastructure.InventoryRecord;
import com.phu.ecommerceapi.inventory.infrastructure.InventoryRepository;
import com.phu.ecommerceapi.order.infrastructure.CustomerOrderRecord;
import com.phu.ecommerceapi.order.infrastructure.CustomerOrderRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderLookupTest {

    private static final String OWNER = "order-owner@example.com";
    private static final String OTHER = "order-other@example.com";

    @Autowired
    private MockMvc mockMvc;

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
    void customerListsOnlyTheirOwnOrdersNewestFirst() throws Exception {
        UserModel owner = user(OWNER);
        UserModel other = user(OTHER);
        ProductModel product = product("Lookup Product", "25.00");
        UUID older = order(owner, product, 1);
        UUID newer = order(owner, product, 2);
        order(other, product, 3);
        setCreatedAt(older, OffsetDateTime.now().minusDays(1));

        mockMvc.perform(get("/orders").with(customer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].orderId").value(newer.toString()))
                .andExpect(jsonPath("$.content[0].status").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.content[0].total").value(50.00))
                .andExpect(jsonPath("$.content[0].currency").value("USD"))
                .andExpect(jsonPath("$.content[0].createdAt").exists())
                .andExpect(jsonPath("$.content[0].items").doesNotExist())
                .andExpect(jsonPath("$.content[1].orderId").value(older.toString()))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.totalPages").value(1));
    }

    @Test
    void ordersArePagedAndThePageSizeIsCapped() throws Exception {
        UserModel owner = user(OWNER);
        ProductModel product = product("Paged Product", "10.00");
        UUID older = order(owner, product, 1);
        order(owner, product, 1);
        setCreatedAt(older, OffsetDateTime.now().minusDays(1));

        mockMvc.perform(get("/orders").param("page", "1").param("size", "1").with(customer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].orderId").value(older.toString()))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.totalPages").value(2));

        mockMvc.perform(get("/orders").param("size", "500").with(customer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(100));
    }

    @Test
    void customerGetsTheirOrderWithItems() throws Exception {
        UserModel owner = user(OWNER);
        ProductModel product = product("Detailed Product", "12.50");
        UUID orderId = order(owner, product, 2);

        mockMvc.perform(get("/orders/{orderId}", orderId).with(customer(OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(orderId.toString()))
                .andExpect(jsonPath("$.customerId").value(owner.getId()))
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.total").value(25.00))
                .andExpect(jsonPath("$.currency").value("USD"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].productId").value(product.getProductId()))
                .andExpect(jsonPath("$.items[0].productName").value("Detailed Product"))
                .andExpect(jsonPath("$.items[0].quantity").value(2))
                .andExpect(jsonPath("$.items[0].unitPrice").value(12.50))
                .andExpect(jsonPath("$.items[0].lineTotal").value(25.00));
    }

    @Test
    void anotherCustomersOrderIsForbidden() throws Exception {
        UserModel owner = user(OWNER);
        user(OTHER);
        UUID orderId = order(owner, product("Private Product", "10.00"), 1);

        mockMvc.perform(get("/orders/{orderId}", orderId).with(customer(OTHER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void unknownOrderIsNotFound() throws Exception {
        user(OWNER);

        mockMvc.perform(get("/orders/{orderId}", UUID.randomUUID()).with(customer(OWNER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("Order not found"));
    }

    @Test
    void userWithoutCustomerProfileGetsNotFound() throws Exception {
        mockMvc.perform(get("/orders").with(customer("no-profile@example.com")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Customer profile not found"));
    }

    private UUID order(UserModel customer, ProductModel product, int quantity) {
        CartModel cart = cartRepo.save(new CartModel(customer.getId()));
        CustomerOrderRecord order = CustomerOrderRecord.pendingPayment(customer.getId(), cart.getId(), "USD");
        order.addItem(product.getProductId(), product.getName(), quantity, product.priceMoney());
        return orderRepository.save(order).getId();
    }

    private void setCreatedAt(UUID orderId, OffsetDateTime createdAt) {
        jdbcTemplate.update("UPDATE customer_order SET created_at = ? WHERE id = ?", createdAt, orderId);
    }

    private UserModel user(String username) {
        return userRepo.save(UserModel.builder()
                .identitySubject(username)
                .username(username)
                .email(username)
                .firstName("Order")
                .lastName("Customer")
                .build());
    }

    private ProductModel product(String name, String price) {
        ProductModel product = productRepo.save(ProductModel.builder()
                .name(name)
                .price(new BigDecimal(price))
                .currency("USD")
                .active(true)
                .build());
        inventoryRepository.save(new InventoryRecord(product.getProductId(), 10, 0));
        return product;
    }

    private RequestPostProcessor customer(String username) {
        return jwt()
                .jwt(token -> token.subject(username))
                .authorities(
                        new SimpleGrantedAuthority("ROLE_CUSTOMER"),
                        new SimpleGrantedAuthority("SCOPE_order:read")
                );
    }
}
