package com.phu.ecommerceapi.order.api;

import com.phu.ecommerceapi.identity.api.AuthenticatedUser;
import com.phu.ecommerceapi.identity.application.CurrentUser;
import com.phu.ecommerceapi.identity.application.SecurityExpressions;
import com.phu.ecommerceapi.order.application.OrderLookupService;
import com.phu.ecommerceapi.order.application.OrderResponse;
import com.phu.ecommerceapi.order.application.OrderSummaryResponse;
import com.phu.ecommerceapi.shared.api.OpenApiExamples;
import com.phu.ecommerceapi.shared.api.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/orders")
@Tag(name = "Orders", description = "The signed-in customer's order history and order details.")
public class OrderController {

    private final OrderLookupService orderLookupService;

    public OrderController(OrderLookupService orderLookupService) {
        this.orderLookupService = orderLookupService;
    }

    @GetMapping
    @PreAuthorize(SecurityExpressions.CUSTOMER_ORDER_READ)
    @Operation(
            summary = "List your orders",
            description = "Returns the signed-in customer's orders, newest first. The page size is capped at 100."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "One page of the customer's orders.",
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = PageResponse.class),
                            examples = @ExampleObject(value = OpenApiExamples.ORDER_PAGE_RESPONSE)
                    )
            ),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing or invalid bearer token.",
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class),
                            examples = @ExampleObject(value = OpenApiExamples.UNAUTHORIZED_PROBLEM)
                    )
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "Customer role and order read scope are required.",
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class),
                            examples = @ExampleObject(value = OpenApiExamples.FORBIDDEN_PROBLEM)
                    )
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "The signed-in user has no customer profile yet.",
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class),
                            examples = @ExampleObject(value = OpenApiExamples.NOT_FOUND_PROBLEM)
                    )
            )
    })
    public ResponseEntity<PageResponse<OrderSummaryResponse>> listOrders(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @Parameter(hidden = true)
            @AuthenticatedUser CurrentUser currentUser
    ) {
        return ResponseEntity.ok(orderLookupService.listOrders(currentUser, page, size));
    }

    @GetMapping("/{orderId}")
    @PreAuthorize(SecurityExpressions.CUSTOMER_ORDER_READ)
    @Operation(
            summary = "Get an order",
            description = "Returns one of the signed-in customer's orders with its items."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "The order and its items.",
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = OrderResponse.class),
                            examples = @ExampleObject(value = OpenApiExamples.ORDER_RESPONSE)
                    )
            ),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing or invalid bearer token.",
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class),
                            examples = @ExampleObject(value = OpenApiExamples.UNAUTHORIZED_PROBLEM)
                    )
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "The order belongs to another customer, or the customer role or order read scope is missing.",
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class),
                            examples = @ExampleObject(value = OpenApiExamples.FORBIDDEN_PROBLEM)
                    )
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "No order has this id.",
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class),
                            examples = @ExampleObject(value = OpenApiExamples.NOT_FOUND_PROBLEM)
                    )
            )
    })
    public ResponseEntity<OrderResponse> getOrder(
            @PathVariable UUID orderId,
            @Parameter(hidden = true)
            @AuthenticatedUser CurrentUser currentUser
    ) {
        return ResponseEntity.ok(orderLookupService.getOrder(orderId, currentUser));
    }
}
