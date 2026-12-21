package com.phu.ecommerceapi.order.infrastructure;

import com.phu.ecommerceapi.order.application.OrderSummaryResponse;
import com.phu.ecommerceapi.order.application.ReservedOrderItem;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CustomerOrderRepository extends JpaRepository<CustomerOrderRecord, UUID> {

    boolean existsByCartId(long cartId);

    @Query("""
            select customerOrder
            from CustomerOrderRecord customerOrder
            join fetch customerOrder.customer
            where customerOrder.id = :orderId
            """)
    Optional<CustomerOrderRecord> findWithCustomerById(@Param("orderId") UUID orderId);

    @Query(
            value = """
                    select id
                    from customer_order
                    where id = :orderId
                    for update
                    """,
            nativeQuery = true
    )
    Optional<UUID> lockById(@Param("orderId") UUID orderId);

    @Query("""
            select new com.phu.ecommerceapi.order.application.ReservedOrderItem(
                item.product.productId,
                item.quantity
            )
            from OrderItemRecord item
            where item.order.id = :orderId
            """)
    List<ReservedOrderItem> findReservedItems(@Param("orderId") UUID orderId);

    @Query("""
            select customerOrder
            from CustomerOrderRecord customerOrder
            left join fetch customerOrder.items
            where customerOrder.id = :orderId
            """)
    Optional<CustomerOrderRecord> findWithItemsById(@Param("orderId") UUID orderId);

    @Query(
            value = """
                    select new com.phu.ecommerceapi.order.application.OrderSummaryResponse(
                        customerOrder.id,
                        customerOrder.status,
                        customerOrder.totalAmount,
                        customerOrder.currency,
                        customerOrder.createdAt
                    )
                    from CustomerOrderRecord customerOrder
                    where customerOrder.customer.id = :customerId
                    order by customerOrder.createdAt desc, customerOrder.id desc
                    """,
            countQuery = """
                    select count(customerOrder)
                    from CustomerOrderRecord customerOrder
                    where customerOrder.customer.id = :customerId
                    """
    )
    Page<OrderSummaryResponse> findSummariesByCustomerId(@Param("customerId") long customerId, Pageable pageable);
}
