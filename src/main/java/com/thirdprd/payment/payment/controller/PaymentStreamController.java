package com.thirdprd.payment.payment.controller;

import com.thirdprd.payment.api.CheckoutTokenService;
import com.thirdprd.payment.common.exception.ResourceNotFoundException;
import com.thirdprd.payment.common.exception.UnauthorizedException;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.payment.service.PaymentPushNotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
public class PaymentStreamController {

    private final PaymentPushNotificationService pushNotificationService;

    @Autowired(required = false)
    private CheckoutTokenService checkoutTokenService;

    @Autowired(required = false)
    private PaymentRepository paymentRepository;

    public PaymentStreamController(PaymentPushNotificationService pushNotificationService) {
        this.pushNotificationService = pushNotificationService;
    }

    @GetMapping(path = "/{paymentId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamPaymentStatus(
            Authentication authentication,
            @PathVariable("paymentId") UUID paymentId,
            @RequestHeader(value = "X-Checkout-Token", required = false) String headerToken,
            @RequestParam(value = "checkoutToken", required = false) String queryToken) {

        if (authentication != null && authentication.getPrincipal() instanceof UUID merchantId) {
            if (paymentRepository != null) {
                Payment p = paymentRepository.findById(paymentId)
                        .orElseThrow(() -> new ResourceNotFoundException("Payment", paymentId));
                if (!merchantId.equals(p.getMerchantId())) {
                    throw new UnauthorizedException("Not authorized to stream payment " + paymentId);
                }
            }
            return pushNotificationService.subscribe(paymentId);
        }

        if (checkoutTokenService == null) {
            throw new UnauthorizedException("Checkout session token verification is unavailable");
        }
        UUID orderId = paymentRepository != null
                ? paymentRepository.findById(paymentId).map(Payment::getOrderId).orElse(null)
                : null;
        String effectiveToken = (headerToken != null && !headerToken.isBlank()) ? headerToken : queryToken;
        checkoutTokenService.verifyPaymentAccess(effectiveToken, paymentId, orderId);
        return pushNotificationService.subscribe(paymentId);
    }
}
