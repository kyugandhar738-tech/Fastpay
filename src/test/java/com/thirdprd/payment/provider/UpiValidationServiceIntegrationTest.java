package com.thirdprd.payment.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.order.dto.CreateOrderRequest;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.order.service.OrderService;
import com.thirdprd.payment.api.CheckoutTokenService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UpiValidationServiceIntegrationTest {

    @Autowired
    private UpiValidationService upiValidationService;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private OrderService orderService;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private CheckoutTokenService checkoutTokenService;

    @Test
    void testVerifyVpaRules() {
        var validOkIcici = upiValidationService.verifyVpa("customer.01@okicici");
        assertTrue(validOkIcici.isValid());
        assertEquals("Google Pay (ICICI Bank)", validOkIcici.getPspName());

        var validYbl = upiValidationService.verifyVpa("merchant_12@ybl");
        assertTrue(validYbl.isValid());
        assertEquals("PhonePe (Yes Bank)", validYbl.getPspName());

        assertFalse(upiValidationService.verifyVpa("").isValid());
        assertFalse(upiValidationService.verifyVpa("abc").isValid());
        assertFalse(upiValidationService.verifyVpa("user@gmail.com").isValid());
        assertFalse(upiValidationService.verifyVpa("user..1@okicici").isValid());
        assertFalse(upiValidationService.verifyVpa("user @okicici").isValid());

        var unknownHandle = upiValidationService.verifyVpa("rahul@unknownbank");
        assertFalse(unknownHandle.isValid());
        assertEquals("UNSUPPORTED_UPI_HANDLE", unknownHandle.getErrorCode());

        var notFoundVpa = upiValidationService.verifyVpa("invalid@okicici");
        assertFalse(notFoundVpa.isValid());
        assertEquals("VPA_NOT_FOUND", notFoundVpa.getErrorCode());
    }

    @Test
    void testCheckoutVerifyEndpointReturnsValidAndInvalidStates() throws Exception {
        mockMvc.perform(post("/api/v1/checkout-session/upi/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("vpa", "customer@okhdfcbank"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.valid", is(true)))
                .andExpect(jsonPath("$.data.vpa", is("customer@okhdfcbank")))
                .andExpect(jsonPath("$.data.pspName", is("Google Pay (HDFC Bank)")));

        mockMvc.perform(post("/api/v1/checkout-session/upi/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("vpa", "bad@fake"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.valid", is(false)))
                .andExpect(jsonPath("$.data.errorCode", is("UNSUPPORTED_UPI_HANDLE")));
    }

    @Test
    void testCheckoutPaymentRejectsInvalidUpiIdWithoutPersistingPayment() throws Exception {
        Merchant merchant = merchantRepository.findByEmail("upi_verify_test@fastpay.io")
                .orElseGet(() -> merchantRepository.save(Merchant.builder()
                        .name("UPI Verify Store")
                        .email("upi_verify_test@fastpay.io")
                        .status("ACTIVE")
                        .build()));

        var order = orderService.createOrder(merchant.getId(), CreateOrderRequest.builder()
                .amount(50000L)
                .currency("INR")
                .receipt("rcpt_upi_verify_" + UUID.randomUUID())
                .build());

        String checkoutToken = checkoutTokenService.issueToken(order.getId(), null);

        mockMvc.perform(post("/api/v1/checkout-session/payments")
                        .header("X-Checkout-Token", checkoutToken)
                        .header("Idempotency-Key", "idem_bad_vpa_" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "orderId", order.getId().toString(),
                                "method", "UPI",
                                "vpa", "not_a_valid_upi"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success", is(false)));

        assertFalse(paymentRepository.existsByOrderIdAndStatusIn(order.getId(), java.util.List.of(PaymentStatus.values())),
                "Invalid VPA must be rejected before creating a payment row");
    }
}
