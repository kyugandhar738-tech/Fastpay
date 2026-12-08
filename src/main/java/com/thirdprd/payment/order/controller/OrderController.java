package com.thirdprd.payment.order.controller;

import com.thirdprd.payment.api.CheckoutTokenService;
import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.idempotency.service.IdempotencyService;
import com.thirdprd.payment.order.dto.CreateOrderRequest;
import com.thirdprd.payment.order.dto.OrderResponse;
import com.thirdprd.payment.order.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final OrderService orderService;
    private final IdempotencyService idempotencyService;

    @Autowired(required = false)
    private CheckoutTokenService checkoutTokenService;

    public OrderController(OrderService orderService, IdempotencyService idempotencyService) {
        this.orderService = orderService;
        this.idempotencyService = idempotencyService;
    }

    @PostMapping
    public ResponseEntity<?> createOrder(
            @AuthenticationPrincipal UUID merchantId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKeyHeader,
            @Valid @RequestBody CreateOrderRequest request) throws Exception {

        return idempotencyService.executeIdempotent(
                merchantId,
                idempotencyKeyHeader,
                request,
                HttpStatus.CREATED,
                Optional::empty,
                () -> {
                    OrderResponse created = orderService.createOrder(merchantId, request);
                    if (checkoutTokenService != null && created.getId() != null) {
                        created.setCheckoutToken(checkoutTokenService.issueToken(created.getId(), null));
                    }
                    return created;
                }
        );
    }

    @GetMapping
    public ResponseEntity<ApiResponse<java.util.List<OrderResponse>>> listOrders(
            @AuthenticationPrincipal UUID merchantId) {
        return ResponseEntity.ok(ApiResponse.success(orderService.getOrdersForMerchant(merchantId)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<OrderResponse>> getOrder(
            @AuthenticationPrincipal UUID merchantId,
            @PathVariable("id") UUID id) {

        OrderResponse response = orderService.getOrder(merchantId, id);
        if (checkoutTokenService != null && response.getId() != null) {
            response.setCheckoutToken(checkoutTokenService.issueToken(response.getId(), null));
        }
        return ResponseEntity.ok(ApiResponse.success(response));
    }
}
