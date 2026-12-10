package com.thirdprd.payment.merchant.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.exception.UnauthorizedException;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.user.entity.User;
import com.thirdprd.payment.user.repository.UserRepository;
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

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MerchantGoogleSsoIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private MerchantRepository merchantRepository;

    @MockBean
    private GoogleTokenVerifier googleTokenVerifier;

    @Test
    void googleNonceEndpointIssuesUniqueServerNonce() throws Exception {
        MvcResult r1 = mockMvc.perform(get("/api/v1/merchant/google/nonce"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.nonce", startsWith("fpn_")))
                .andReturn();

        MvcResult r2 = mockMvc.perform(get("/api/v1/merchant/google/nonce"))
                .andExpect(status().isOk())
                .andReturn();

        String n1 = objectMapper.readTree(r1.getResponse().getContentAsString()).path("data").path("nonce").asText();
        String n2 = objectMapper.readTree(r2.getResponse().getContentAsString()).path("data").path("nonce").asText();
        assertNotEquals(n1, n2);
    }

    @Test
    void googleSignUpCreatesMerchantAndRepeatLoginReusesSingleAccount() throws Exception {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        String googleSub = "google-merchant-sub-" + uid;
        String email = "google.merchant." + uid + "@example.com";

        when(googleTokenVerifier.verify(eq("valid-google-id-token-1"), any()))
                .thenReturn(new GoogleUserInfo(googleSub, email, true, "Meera Nair", "https://lh3.googleusercontent.com/meera"));

        // 1. First sign-up via Google
        MvcResult firstLogin = mockMvc.perform(post("/api/v1/merchant/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "credential", "valid-google-id-token-1",
                                "nonce", "fpn_testnonce1"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.newAccount", is(true)))
                .andExpect(jsonPath("$.data.token", not(blankOrNullString())))
                .andExpect(jsonPath("$.data.merchantId", not(blankOrNullString())))
                .andExpect(jsonPath("$.data.user.email", is(email)))
                .andExpect(jsonPath("$.data.user.name", is("Meera Nair")))
                .andExpect(jsonPath("$.data.user.role", is("OWNER")))
                .andExpect(jsonPath("$.data.user.authProvider", is("GOOGLE")))
                .andReturn();

        JsonNode firstData = objectMapper.readTree(firstLogin.getResponse().getContentAsString()).path("data");
        String fastpayJwt1 = firstData.path("token").asText();
        String merchantId1 = firstData.path("merchantId").asText();
        assertNotEquals("valid-google-id-token-1", fastpayJwt1);

        User savedUser = userRepository.findByGoogleSub(googleSub).orElseThrow();
        assertNull(savedUser.getPasswordHash());
        assertEquals("GOOGLE", savedUser.getAuthProvider());
        assertTrue(savedUser.getEmailVerified());
        assertTrue(merchantRepository.findByEmail(email).isPresent());

        // 2. Access protected Merchant profile & order API with FastPay JWT
        mockMvc.perform(get("/api/v1/merchant/profile")
                        .header("Authorization", "Bearer " + fastpayJwt1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email", is(email)))
                .andExpect(jsonPath("$.data.hasPassword", is(false)))
                .andExpect(jsonPath("$.data.authProvider", is("GOOGLE")));

        // 3. Repeat Google login returns same merchant without duplicating rows
        when(googleTokenVerifier.verify(eq("valid-google-id-token-2"), any()))
                .thenReturn(new GoogleUserInfo(googleSub, email, true, "Meera Nair", "https://lh3.googleusercontent.com/meera2"));

        MvcResult secondLogin = mockMvc.perform(post("/api/v1/merchant/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("credential", "valid-google-id-token-2"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.newAccount", is(false)))
                .andExpect(jsonPath("$.data.merchantId", is(merchantId1)))
                .andReturn();

        String fastpayJwt2 = objectMapper.readTree(secondLogin.getResponse().getContentAsString())
                .path("data").path("token").asText();

        // 4. Password login attempt on Google-only account returns clean 401 (no NPE)
        mockMvc.perform(post("/api/v1/merchant/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", "WrongPass123!"
                        ))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code", is("UNAUTHORIZED")));

        // 5. Google SSO user can delete account with confirmation text (no password set)
        mockMvc.perform(delete("/api/v1/merchant/profile")
                        .header("Authorization", "Bearer " + fastpayJwt2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("confirmText", "DELETE"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted", is(true)));

        assertTrue(userRepository.findByGoogleSub(googleSub).isEmpty());
    }

    @Test
    void existingPasswordMerchantAccountCannotBeSilentlyLinkedByEmail() throws Exception {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        String email = "local.owner." + uid + "@example.com";

        // Register regular password merchant
        mockMvc.perform(post("/api/v1/merchant/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", "SecurePass2026!",
                                "businessName", "Local Pay Co"
                        ))))
                .andExpect(status().isOk());

        // Attempt Google login with same email but new googleSub -> must reject 409
        when(googleTokenVerifier.verify(eq("collision-token"), any()))
                .thenReturn(new GoogleUserInfo("sub-collision-" + uid, email, true, "Collision User", null));

        mockMvc.perform(post("/api/v1/merchant/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("credential", "collision-token"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code", is("ACCOUNT_LINKING_REQUIRED")));

        // Existing password login must continue working unaffected
        mockMvc.perform(post("/api/v1/merchant/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", "SecurePass2026!"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token", not(blankOrNullString())));
    }

    @Test
    void invalidOrUnverifiedGoogleTokensAreRejected() throws Exception {
        when(googleTokenVerifier.verify(eq("bad-token"), any()))
                .thenThrow(new UnauthorizedException("Invalid or expired Google authentication token."));

        mockMvc.perform(post("/api/v1/merchant/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("credential", "bad-token"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code", is("UNAUTHORIZED")));

        when(googleTokenVerifier.verify(eq("unverified-email-token"), any()))
                .thenReturn(new GoogleUserInfo("sub-unverified", "unverified@example.com", false, "Unverified", null));

        mockMvc.perform(post("/api/v1/merchant/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("credential", "unverified-email-token"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code", is("UNAUTHORIZED")));

        // Missing credential returns 400
        mockMvc.perform(post("/api/v1/merchant/google")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code", is("BAD_REQUEST")));
    }
}
