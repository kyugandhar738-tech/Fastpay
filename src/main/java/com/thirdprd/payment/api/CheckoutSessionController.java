package com.thirdprd.payment.api;

import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.common.exception.ResourceNotFoundException;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.order.dto.CreateOrderRequest;
import com.thirdprd.payment.order.dto.OrderResponse;
import com.thirdprd.payment.order.entity.Order;
import com.thirdprd.payment.order.repository.OrderRepository;
import com.thirdprd.payment.order.service.OrderService;
import com.thirdprd.payment.payment.dto.CreatePaymentRequest;
import com.thirdprd.payment.payment.dto.PaymentResponse;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.payment.service.PaymentService;
import com.thirdprd.payment.paymentlink.entity.PaymentLink;
import com.thirdprd.payment.paymentlink.repository.PaymentLinkRepository;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/checkout-session")
public class CheckoutSessionController {

    private static final UUID DEFAULT_DEMO_MERCHANT_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private final OrderRepository orderRepository;
    private final OrderService orderService;
    private final PaymentRepository paymentRepository;
    private final PaymentService paymentService;
    private final PaymentLinkRepository paymentLinkRepository;
    private final MerchantRepository merchantRepository;

    public CheckoutSessionController(OrderRepository orderRepository,
                                     OrderService orderService,
                                     PaymentRepository paymentRepository,
                                     PaymentService paymentService,
                                     PaymentLinkRepository paymentLinkRepository,
                                     MerchantRepository merchantRepository) {
        this.orderRepository = orderRepository;
        this.orderService = orderService;
        this.paymentRepository = paymentRepository;
        this.paymentService = paymentService;
        this.paymentLinkRepository = paymentLinkRepository;
        this.merchantRepository = merchantRepository;
    }

    @PostMapping("/demo-order")
    public ResponseEntity<ApiResponse<OrderResponse>> createDemoOrder(
            @RequestParam(value = "amount", required = false) Long amountPaise) {
        UUID merchantId = resolveDemoMerchantId();
        long amount = (amountPaise != null && amountPaise >= 100) ? amountPaise : 700000L;
        String receipt = "FP_DEMO_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        CreateOrderRequest request = CreateOrderRequest.builder()
                .amount(amount)
                .currency("INR")
                .receipt(receipt)
                .build();

        OrderResponse created = orderService.createOrder(merchantId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(sanitizeOrder(created)));
    }

    @PostMapping("/links/{shortCode}/order")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createOrderFromPaymentLink(@PathVariable String shortCode) {
        PaymentLink link = paymentLinkRepository.findByShortCode(shortCode)
                .orElseThrow(() -> new ResourceNotFoundException("PaymentLink", shortCode));

        if (!"ACTIVE".equalsIgnoreCase(link.getStatus())
                || (link.getExpiresAt() != null && link.getExpiresAt().isBefore(Instant.now()))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Payment link has expired or is inactive");
        }

        String merchantName = merchantRepository.findById(link.getMerchantId())
                .map(Merchant::getName)
                .orElse("FastPay Merchant");

        CreateOrderRequest request = CreateOrderRequest.builder()
                .amount(link.getAmount())
                .currency(link.getCurrency() != null ? link.getCurrency() : "INR")
                .receipt("PLINK_" + link.getShortCode())
                .build();

        OrderResponse order = sanitizeOrder(orderService.createOrder(link.getMerchantId(), request));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("order", order);
        payload.put("merchantName", merchantName);
        payload.put("description", link.getDescription() != null ? link.getDescription() : "");
        payload.put("shortCode", link.getShortCode());

        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(payload));
    }

    @GetMapping("/orders/{orderId}")
    public ResponseEntity<ApiResponse<OrderResponse>> getPublicOrder(@PathVariable UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order", orderId));
        return ResponseEntity.ok(ApiResponse.success(sanitizeOrder(orderService.mapToResponse(order))));
    }

    @PostMapping("/payments")
    public ResponseEntity<ApiResponse<PaymentResponse>> createPublicPayment(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request) {
        Order order = orderRepository.findById(request.getOrderId())
                .orElseThrow(() -> new ResourceNotFoundException("Order", request.getOrderId()));

        String effectiveKey = (idempotencyKey != null && !idempotencyKey.isBlank())
                ? idempotencyKey
                : "chk_" + order.getId() + "_" + request.getMethod();

        PaymentResponse created = paymentService.createPayment(order.getMerchantId(), effectiveKey, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(sanitizePayment(created)));
    }

    @GetMapping("/payments/{paymentId}")
    public ResponseEntity<ApiResponse<PaymentResponse>> getPublicPayment(@PathVariable UUID paymentId) {
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment", paymentId));
        PaymentResponse resp = paymentService.getPayment(payment.getMerchantId(), paymentId);
        return ResponseEntity.ok(ApiResponse.success(sanitizePayment(resp)));
    }

    private UUID resolveDemoMerchantId() {
        return merchantRepository.findById(DEFAULT_DEMO_MERCHANT_ID)
                .map(Merchant::getId)
                .or(() -> merchantRepository.findByEmail("merchant@acme.com").map(Merchant::getId))
                .or(() -> merchantRepository.findAll().stream().findFirst().map(Merchant::getId))
                .orElseGet(() -> {
                    Merchant demo = Merchant.builder()
                            .name("Acme Store")
                            .email("merchant@acme.com")
                            .status("ACTIVE")
                            .build();
                    demo.setId(DEFAULT_DEMO_MERCHANT_ID);
                    try {
                        return merchantRepository.save(demo).getId();
                    } catch (Exception e) {
                        return merchantRepository.findByEmail("merchant@acme.com")
                                .map(Merchant::getId)
                                .orElse(DEFAULT_DEMO_MERCHANT_ID);
                    }
                });
    }

    private OrderResponse sanitizeOrder(OrderResponse order) {
        order.setMerchantId(null);
        return order;
    }

    private PaymentResponse sanitizePayment(PaymentResponse payment) {
        payment.setMerchantId(null);
        return payment;
    }
}
