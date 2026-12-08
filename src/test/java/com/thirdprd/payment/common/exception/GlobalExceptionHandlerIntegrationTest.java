package com.thirdprd.payment.common.exception;

import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.entity.MerchantApiKey;
import com.thirdprd.payment.merchant.repository.MerchantApiKeyRepository;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GlobalExceptionHandlerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private GlobalExceptionHandler exceptionHandler;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private MerchantApiKeyRepository apiKeyRepository;

    private String apiKey;

    @BeforeEach
    void setUp() {
        Merchant merchant = merchantRepository.save(Merchant.builder()
                .name("Phase1 QA Store")
                .email("phase1_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());
        apiKey = "rzp_test_p1_" + UUID.randomUUID().toString().replace("-", "");
        apiKeyRepository.save(MerchantApiKey.builder()
                .merchantId(merchant.getId())
                .keyId(apiKey)
                .keySecretHash("hash")
                .isTestMode(true)
                .build());
    }

    @Test
    void unsupportedHttpMethodsReturn405InsteadOf500() throws Exception {
        mockMvc.perform(get("/api/v1/merchant/login"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().exists("Allow"))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("METHOD_NOT_ALLOWED"));

        mockMvc.perform(delete("/api/v1/ledger")
                        .header("Authorization", "Bearer " + apiKey))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().exists("Allow"))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("METHOD_NOT_ALLOWED"));
    }

    @Test
    void malformedJsonAndInvalidUuidReturn400InsteadOf500() throws Exception {
        mockMvc.perform(post("/api/v1/merchant/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"broken-json\""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"))
                .andExpect(jsonPath("$.error.description").value("Malformed JSON request body or invalid field format"));

        mockMvc.perform(get("/api/v1/orders/not-a-uuid")
                        .header("Authorization", "Bearer " + apiKey))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"))
                .andExpect(jsonPath("$.error.description").exists());
    }

    @Test
    void preservesExistingStatusMappingsAndKeepsUnexpectedServerErrors500() throws Exception {
        mockMvc.perform(get("/api/v1/orders/" + UUID.randomUUID())
                        .header("Authorization", "Bearer " + apiKey))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"));

        mockMvc.perform(post("/api/v1/reconciliation/run")
                        .header("Authorization", "Bearer " + apiKey))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        ResponseEntity<ApiResponse<Object>> unauthorized = exceptionHandler.handleUnauthorizedException(
                new UnauthorizedException("Invalid credentials"));
        assertEquals(HttpStatus.UNAUTHORIZED, unauthorized.getStatusCode());

        ResponseEntity<ApiResponse<Object>> conflict = exceptionHandler.handleIdempotencyConflictException(
                new IdempotencyConflictException("key-1"));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());

        ResponseEntity<ApiResponse<Object>> invalidTransition = exceptionHandler.handleInvalidStateTransitionException(
                new InvalidStateTransitionException(PaymentStatus.CREATED, PaymentStatus.REFUNDED));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, invalidTransition.getStatusCode());

        ResponseEntity<ApiResponse<Object>> unavailable = exceptionHandler.handleServiceUnavailableException(
                new ServiceUnavailableException("PSP timeout"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, unavailable.getStatusCode());

        ResponseEntity<ApiResponse<Object>> serverError = exceptionHandler.handleGenericException(
                new IllegalStateException("Unexpected NPE"));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, serverError.getStatusCode());
        assertNotNull(serverError.getBody());
        assertEquals("INTERNAL_ERROR", serverError.getBody().getError().getCode());
    }
}
