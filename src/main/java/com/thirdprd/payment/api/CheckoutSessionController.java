package com.thirdprd.payment.api;

import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.common.enums.OrderStatus;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.common.exception.ResourceNotFoundException;
import com.thirdprd.payment.common.exception.UnauthorizedException;
import com.thirdprd.payment.idempotency.service.IdempotencyService;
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
import com.thirdprd.payment.provider.UpiValidationService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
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

    @Autowired(required = false)
    private CheckoutTokenService checkoutTokenService;

    @Autowired(required = false)
    private IdempotencyService idempotencyService;

    @Autowired(required = false)
    private UpiValidationService upiValidationService;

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

        OrderResponse created = sanitizeOrder(orderService.createOrder(merchantId, request));
        if (checkoutTokenService != null) {
            created.setCheckoutToken(checkoutTokenService.issueToken(created.getId(), null));
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(created));
    }

    @PostMapping("/links/{shortCode}/order")
    @Transactional
    public ResponseEntity<ApiResponse<Map<String, Object>>> createOrderFromPaymentLink(@PathVariable String shortCode) {
        PaymentLink link = paymentLinkRepository.findByShortCodeForUpdate(shortCode)
                .orElseThrow(() -> new ResourceNotFoundException("PaymentLink", shortCode));

        if (!"ACTIVE".equalsIgnoreCase(link.getStatus())
                || (link.getExpiresAt() != null && link.getExpiresAt().isBefore(Instant.now()))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Payment link has expired or is inactive");
        }
        if (link.getUsedCount() >= link.getMaxUses()) {
            link.setStatus("USED");
            link.setUpdatedAt(Instant.now());
            paymentLinkRepository.save(link);
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Payment link has already been redeemed");
        }

        int nextUsedCount = link.getUsedCount() + 1;
        link.setUsedCount(nextUsedCount);
        if (nextUsedCount >= link.getMaxUses()) {
            link.setStatus("USED");
        }
        link.setUpdatedAt(Instant.now());
        paymentLinkRepository.save(link);

        String merchantName = merchantRepository.findById(link.getMerchantId())
                .map(Merchant::getName)
                .orElse("FastPay Merchant");

        CreateOrderRequest request = CreateOrderRequest.builder()
                .amount(link.getAmount())
                .currency(link.getCurrency() != null ? link.getCurrency() : "INR")
                .receipt("PLINK_" + link.getShortCode() + "_" + nextUsedCount)
                .build();

        OrderResponse order = sanitizeOrder(orderService.createOrder(link.getMerchantId(), request));
        String token = checkoutTokenService != null ? checkoutTokenService.issueToken(order.getId(), null) : null;
        order.setCheckoutToken(token);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("order", order);
        payload.put("merchantName", merchantName);
        payload.put("description", link.getDescription() != null ? link.getDescription() : "");
        payload.put("shortCode", link.getShortCode());
        if (token != null) {
            payload.put("checkoutToken", token);
        }

        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(payload));
    }

    @GetMapping("/orders/{orderId}")
    public ResponseEntity<ApiResponse<OrderResponse>> getPublicOrder(
            Authentication authentication,
            @RequestHeader(value = "X-Checkout-Token", required = false) String checkoutToken,
            @PathVariable UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order", orderId));

        verifyOrderAuthorization(authentication, checkoutToken, order);

        if (order.getExpiresAt() != null && order.getExpiresAt().isBefore(Instant.now())
                && order.getStatus() != OrderStatus.PAID && order.getStatus() != OrderStatus.EXPIRED) {
            order.setStatus(OrderStatus.EXPIRED);
            order = orderRepository.save(order);
        }
        return ResponseEntity.ok(ApiResponse.success(sanitizeOrder(orderService.mapToResponse(order))));
    }

    @PostMapping("/payments")
    public ResponseEntity<Object> createPublicPayment(
            Authentication authentication,
            @RequestHeader(value = "X-Checkout-Token", required = false) String checkoutToken,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request) throws Exception {
        Order order = orderRepository.findById(request.getOrderId())
                .orElseThrow(() -> new ResourceNotFoundException("Order", request.getOrderId()));

        verifyOrderAuthorization(authentication, checkoutToken, order);

        String effectiveKey = (idempotencyKey != null && !idempotencyKey.isBlank())
                ? idempotencyKey
                : "chk_" + order.getId() + "_" + request.getMethod();

        if (idempotencyService != null) {
            return idempotencyService.executeIdempotent(
                    order.getMerchantId(),
                    effectiveKey,
                    request,
                    HttpStatus.CREATED,
                    () -> paymentService.findByIdempotencyKey(order.getMerchantId(), effectiveKey)
                            .filter(p -> p.getStatus() != PaymentStatus.PROCESSING)
                            .map(p -> attachCheckoutTokenAndSanitize(order.getId(), p)),
                    () -> attachCheckoutTokenAndSanitize(
                            order.getId(),
                            paymentService.createPayment(order.getMerchantId(), effectiveKey, request))
            );
        }

        PaymentResponse created = attachCheckoutTokenAndSanitize(
                order.getId(),
                paymentService.createPayment(order.getMerchantId(), effectiveKey, request));
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(created));
    }

    private PaymentResponse attachCheckoutTokenAndSanitize(UUID orderId, PaymentResponse payment) {
        PaymentResponse sanitized = sanitizePayment(payment);
        if (checkoutTokenService != null && sanitized.getId() != null) {
            sanitized.setCheckoutToken(checkoutTokenService.issueToken(orderId, sanitized.getId()));
        }
        return sanitized;
    }

    @PostMapping("/upi/verify")
    public ResponseEntity<ApiResponse<UpiValidationService.VpaVerificationResult>> verifyUpiVpa(
            @RequestBody(required = false) Map<String, Object> request) {
        String vpa = request != null && request.get("vpa") != null ? String.valueOf(request.get("vpa")) : "";
        UpiValidationService validator = upiValidationService != null ? upiValidationService : new UpiValidationService();
        return ResponseEntity.ok(ApiResponse.success(validator.verifyVpa(vpa)));
    }

    @GetMapping("/payments/{paymentId}")
    public ResponseEntity<ApiResponse<PaymentResponse>> getPublicPayment(
            Authentication authentication,
            @RequestHeader(value = "X-Checkout-Token", required = false) String checkoutToken,
            @PathVariable UUID paymentId) {
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment", paymentId));

        verifyPaymentAuthorization(authentication, checkoutToken, payment);

        PaymentResponse resp = sanitizePayment(paymentService.getPayment(payment.getMerchantId(), paymentId));
        return ResponseEntity.ok(ApiResponse.success(resp));
    }

    private void verifyOrderAuthorization(Authentication authentication, String checkoutToken, Order order) {
        if (authentication != null && authentication.getPrincipal() instanceof UUID authMerchantId) {
            if (!authMerchantId.equals(order.getMerchantId())) {
                throw new UnauthorizedException("Merchant is not authorized for order " + order.getId());
            }
            return;
        }
        if (checkoutTokenService == null) {
            throw new UnauthorizedException("Checkout session token verification is unavailable");
        }
        checkoutTokenService.verifyOrderAccess(checkoutToken, order.getId());
    }

    private void verifyPaymentAuthorization(Authentication authentication, String checkoutToken, Payment payment) {
        if (authentication != null && authentication.getPrincipal() instanceof UUID authMerchantId) {
            if (!authMerchantId.equals(payment.getMerchantId())) {
                throw new UnauthorizedException("Merchant is not authorized for payment " + payment.getId());
            }
            return;
        }
        if (checkoutTokenService == null) {
            throw new UnauthorizedException("Checkout session token verification is unavailable");
        }
        checkoutTokenService.verifyPaymentAccess(checkoutToken, payment.getId(), payment.getOrderId());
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
