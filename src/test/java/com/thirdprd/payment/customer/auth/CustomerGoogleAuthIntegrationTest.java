package com.thirdprd.payment.customer.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.exception.UnauthorizedException;
import com.thirdprd.payment.config.security.JwtService;
import com.thirdprd.payment.customer.entity.Customer;
import com.thirdprd.payment.customer.repository.CustomerRepository;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CustomerGoogleAuthIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private JwtService jwtService;

    @MockBean
    private GoogleTokenVerifier googleTokenVerifier;

    @BeforeEach
    void setUp() {
        customerRepository.deleteAll();
    }

    @Test
    void newGoogleCustomerRegistrationAndRepeatedLoginWithoutDuplicates() throws Exception {
        String sub = "google-sub-" + UUID.randomUUID();
        MvcResult nonceResult = mockMvc.perform(get("/api/v1/auth/google/nonce"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andReturn();
        String serverNonce = objectMapper.readTree(nonceResult.getResponse().getContentAsString())
                .path("data").path("nonce").asText();
        assertTrue(serverNonce.startsWith("fpn_"));

        when(googleTokenVerifier.verify("valid-google-token-1", serverNonce))
                .thenReturn(new GoogleUserInfo(
                        sub,
                        "priya.patel@gmail.com",
                        true,
                        "Priya Patel",
                        "https://lh3.googleusercontent.com/a/priya"
                ));

        // 1. First Google Sign-In registers new Customer using {"credential": "...", "nonce": "..."}
        MvcResult firstLogin = mockMvc.perform(post("/api/v1/auth/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "credential", "valid-google-token-1",
                                "nonce", serverNonce
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.role", is("CUSTOMER")))
                .andExpect(jsonPath("$.data.customer.email", is("priya.patel@gmail.com")))
                .andExpect(jsonPath("$.data.customer.authProvider", is("GOOGLE")))
                .andExpect(jsonPath("$.data.customer.emailVerified", is(true)))
                .andReturn();

        JsonNode firstJson = objectMapper.readTree(firstLogin.getResponse().getContentAsString());
        String fastPayJwt = firstJson.path("data").path("token").asText();
        String customerId = firstJson.path("data").path("customer").path("id").asText();

        assertFalse(fastPayJwt.isBlank());
        assertNotEquals("valid-google-token-1", fastPayJwt, "Must return FastPay JWT, not Google ID token");
        assertTrue(jwtService.validateToken(fastPayJwt));
        assertTrue(jwtService.isCustomerToken(fastPayJwt));
        assertEquals("CUSTOMER", jwtService.getRoleFromToken(fastPayJwt));
        assertEquals(customerId, jwtService.getCustomerIdFromToken(fastPayJwt));
        assertEquals(1, customerRepository.count());

        // 2. Repeated Google Sign-In reuses same customer without creating duplicate
        when(googleTokenVerifier.verify("valid-google-token-2", null))
                .thenReturn(new GoogleUserInfo(
                        sub,
                        "priya.patel@gmail.com",
                        true,
                        "Priya P.",
                        "https://lh3.googleusercontent.com/a/priya-v2"
                ));

        MvcResult secondLogin = mockMvc.perform(post("/api/v1/auth/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("credential", "valid-google-token-2"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.customer.id", is(customerId)))
                .andExpect(jsonPath("$.data.customer.name", is("Priya P.")))
                .andReturn();

        assertEquals(1, customerRepository.count(), "Repeated Google login must not create duplicate rows");

        // 3. Customer JWT accesses /api/v1/auth/me but is FORBIDDEN from merchant endpoints
        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + fastPayJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id", is(customerId)))
                .andExpect(jsonPath("$.data.role", is("CUSTOMER")));

        mockMvc.perform(get("/api/v1/orders")
                        .header("Authorization", "Bearer " + fastPayJwt))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/merchant/profile")
                        .header("Authorization", "Bearer " + fastPayJwt))
                .andExpect(status().isForbidden());
    }

    @Test
    void invalidExpiredAudienceAndUnverifiedTokensAreRejected() throws Exception {
        when(googleTokenVerifier.verify("invalid-token", null))
                .thenThrow(new UnauthorizedException("Invalid or expired Google authentication token."));
        when(googleTokenVerifier.verify("unverified-token", null))
                .thenThrow(new UnauthorizedException("Google account email address is not verified."));

        mockMvc.perform(post("/api/v1/auth/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("idToken", "invalid-token"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success", is(false)));

        mockMvc.perform(post("/api/v1/auth/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("idToken", "unverified-token"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success", is(false)));

        assertEquals(0, customerRepository.count());
    }

    @Test
    void doesNotSilentlyLinkGoogleToExistingPasswordCustomerAccount() throws Exception {
        String email = "existing_pw_" + UUID.randomUUID() + "@example.com";

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Existing Password User",
                                "email", email,
                                "password", "SecurePass2026!"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.customer.authProvider", is("LOCAL")));

        when(googleTokenVerifier.verify("google-collision-token", null))
                .thenReturn(new GoogleUserInfo(
                        "google-sub-collision-" + UUID.randomUUID(),
                        email,
                        true,
                        "Existing Password User",
                        null
                ));

        mockMvc.perform(post("/api/v1/auth/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("idToken", "google-collision-token"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success", is(false)))
                .andExpect(jsonPath("$.error.code", is("ACCOUNT_LINKING_REQUIRED")));

        Customer preserved = customerRepository.findByEmailIgnoreCase(email).orElseThrow();
        assertNull(preserved.getGoogleSub(), "Password account must not be auto-linked to google_sub");
        assertEquals("LOCAL", preserved.getAuthProvider());

        // Existing password login still works cleanly
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", "SecurePass2026!"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role", is("CUSTOMER")));
    }

    @Test
    void existingMerchantAuthenticationRemainsIsolatedAndFunctional() throws Exception {
        String merchantEmail = "merch_isolated_" + UUID.randomUUID() + "@fastpay.test";

        MvcResult regResult = mockMvc.perform(post("/api/v1/merchant/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", merchantEmail,
                                "password", "MerchantPass2026!",
                                "businessName", "Isolated Merchant Store"
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        String merchantJwt = objectMapper.readTree(regResult.getResponse().getContentAsString())
                .path("data").path("token").asText();

        assertFalse(jwtService.isCustomerToken(merchantJwt));
        assertEquals("OWNER", jwtService.getRoleFromToken(merchantJwt));

        // Merchant login still works
        mockMvc.perform(post("/api/v1/merchant/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", merchantEmail,
                                "password", "MerchantPass2026!"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").isNotEmpty());

        // Merchant token cannot call customer-only /api/v1/auth/me
        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + merchantJwt))
                .andExpect(status().isForbidden());
    }
}
