package com.thirdprd.payment.config.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantApiKeyRepository;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.user.entity.User;
import com.thirdprd.payment.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthenticationSecurityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private MerchantApiKeyRepository apiKeyRepository;

    @Autowired
    private JwtService jwtService;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    @BeforeEach
    void setUp() {
        apiKeyRepository.deleteAll();
    }

    @Test
    void bruteForceLoginLocksAfterFiveFailedAttemptsAndDisabledAccountIsBlocked() throws Exception {
        String email = "lockout_" + UUID.randomUUID() + "@fastpay.io";
        userRepository.save(User.builder()
                .email(email)
                .passwordHash(encoder.encode("CorrectPass2026!"))
                .name("Lockout Store")
                .role("OWNER")
                .isActive(true)
                .build());

        String badPayload = objectMapper.writeValueAsString(Map.of(
                "email", email,
                "password", "WrongPass999!"
        ));

        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/v1/merchant/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(badPayload))
                    .andExpect(status().isUnauthorized());
        }

        // 6th attempt even with valid password must return 429 Too Many Requests
        mockMvc.perform(post("/api/v1/merchant/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", "CorrectPass2026!"
                        ))))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("RATE_LIMIT_EXCEEDED"));

        // Disabled user cannot log in with valid password (403), nor probe status with wrong password (401)
        String disabledEmail = "disabled_" + UUID.randomUUID() + "@fastpay.io";
        userRepository.save(User.builder()
                .email(disabledEmail)
                .passwordHash(encoder.encode("DisabledPass2026!"))
                .name("Suspended Store")
                .role("OWNER")
                .isActive(false)
                .build());

        mockMvc.perform(post("/api/v1/merchant/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", disabledEmail,
                                "password", "WrongPass!"
                        ))))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/merchant/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", disabledEmail,
                                "password", "DisabledPass2026!"
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("ACCOUNT_DISABLED"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void loginRateLimiterUsesRedisWhenAvailable() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(ops);
        when(ops.increment("fastpay:auth:fail:alice@fastpay.io")).thenReturn(5L);
        when(redisTemplate.hasKey("fastpay:auth:lockout:alice@fastpay.io")).thenReturn(true);

        LoginRateLimiterService limiter = new LoginRateLimiterService(redisTemplate, 5, 15);
        limiter.recordFailedAttempt("alice@fastpay.io");

        verify(ops).set(eq("fastpay:auth:lockout:alice@fastpay.io"), eq("1"), any(Duration.class));
        assertTrue(limiter.isLockedOut("alice@fastpay.io"));

        limiter.reset("alice@fastpay.io");
        verify(redisTemplate).delete("fastpay:auth:fail:alice@fastpay.io");
        verify(redisTemplate).delete("fastpay:auth:lockout:alice@fastpay.io");
    }

    @Test
    void weakPasswordRejectedAndApiKeyRevocationEnforcesOwnershipAndImmediatelyBlocksAccess() throws Exception {
        mockMvc.perform(post("/api/v1/merchant/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", "weak_" + UUID.randomUUID() + "@fastpay.io",
                                "password", "short",
                                "businessName", "Weak Corp"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("WEAK_PASSWORD"));

        Merchant merchantA = merchantRepository.save(Merchant.builder()
                .name("Key Owner A")
                .email("owner_a_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());
        Merchant merchantB = merchantRepository.save(Merchant.builder()
                .name("Key Owner B")
                .email("owner_b_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());

        String jwtA = jwtService.generateToken(merchantA.getId(), merchantA.getEmail(), "OWNER");
        String jwtB = jwtService.generateToken(merchantB.getId(), merchantB.getEmail(), "OWNER");

        MvcResult createResult = mockMvc.perform(post("/api/v1/merchant/api-keys")
                        .header("Authorization", "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"isTestMode\":true}"))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode data = objectMapper.readTree(createResult.getResponse().getContentAsString()).path("data");
        String keyId = data.path("keyId").asText();
        String secret = data.path("secret").asText();
        assertNotNull(keyId);
        assertFalse(secret.isBlank());

        String basicAuth = "Basic " + Base64.getEncoder()
                .encodeToString((keyId + ":" + secret).getBytes(StandardCharsets.UTF_8));

        // Key works before revocation
        mockMvc.perform(get("/api/v1/merchant/api-keys")
                        .header("Authorization", basicAuth))
                .andExpect(status().isOk());

        // Cross-merchant revocation is forbidden
        mockMvc.perform(post("/api/v1/merchant/api-keys/" + keyId + "/revoke")
                        .header("Authorization", "Bearer " + jwtB))
                .andExpect(status().isForbidden());

        // Owner revokes key
        mockMvc.perform(post("/api/v1/merchant/api-keys/" + keyId + "/revoke")
                        .header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REVOKED"));

        // Revoked key is rejected immediately
        mockMvc.perform(get("/api/v1/merchant/api-keys")
                        .header("Authorization", basicAuth))
                .andExpect(status().isUnauthorized());
    }
}
