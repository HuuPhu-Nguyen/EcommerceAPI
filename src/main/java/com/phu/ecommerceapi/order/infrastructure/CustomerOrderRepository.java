package com.phu.ecommerceapi.order.infrastructure;

import com.phu.ecommerceapi.order.application.ReservedOrderItem;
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
}
