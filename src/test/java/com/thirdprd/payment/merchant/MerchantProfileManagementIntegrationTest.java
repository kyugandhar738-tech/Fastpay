package com.thirdprd.payment.merchant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MerchantProfileManagementIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Test
    void fullProfileEditChangePassword2FaSessionsLogoutAndDeleteLifecycle() throws Exception {
        String email = "profile_owner_" + UUID.randomUUID() + "@fastpay.test";
        String initialPass = "InitialPass2026!";

        // 1. Register merchant
        MvcResult regRes = mockMvc.perform(post("/api/v1/merchant/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", initialPass,
                                "businessName", "Nimbus Retail"
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        String token1 = objectMapper.readTree(regRes.getResponse().getContentAsString())
                .path("data").path("token").asText();

        // 2. GET /profile returns registered details + active session
        mockMvc.perform(get("/api/v1/merchant/profile")
                        .header("Authorization", "Bearer " + token1)
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0)"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email", is(email)))
                .andExpect(jsonPath("$.data.name", is("Nimbus Retail")))
                .andExpect(jsonPath("$.data.twoFactorEnabled", is(false)))
                .andExpect(jsonPath("$.data.sessions", hasSize(1)));

        // 3. PUT /profile updates name, phone, businessName, jobTitle
        mockMvc.perform(put("/api/v1/merchant/profile")
                        .header("Authorization", "Bearer " + token1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Rohan Verma",
                                "phone", "+91 98111 22333",
                                "businessName", "Nimbus Commerce Pvt Ltd",
                                "jobTitle", "Founder & CEO"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name", is("Rohan Verma")))
                .andExpect(jsonPath("$.data.initials", is("RV")))
                .andExpect(jsonPath("$.data.phone", is("+91 98111 22333")))
                .andExpect(jsonPath("$.data.businessName", is("Nimbus Commerce Pvt Ltd")))
                .andExpect(jsonPath("$.data.jobTitle", is("Founder & CEO")));

        // 4. Change Password: wrong current password -> 401, valid -> 200 & new password works on login
        mockMvc.perform(post("/api/v1/merchant/profile/change-password")
                        .header("Authorization", "Bearer " + token1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "WrongPass!",
                                "newPassword", "UpdatedPass2026!",
                                "confirmPassword", "UpdatedPass2026!"
                        ))))
                .andExpect(status().isUnauthorized());

        String newPass = "UpdatedPass2026!";
        mockMvc.perform(post("/api/v1/merchant/profile/change-password")
                        .header("Authorization", "Bearer " + token1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", initialPass,
                                "newPassword", newPass,
                                "confirmPassword", newPass
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.message", is("Password updated successfully")));

        // 5. Toggle 2FA on -> GET confirms persisted true -> toggle off
        mockMvc.perform(post("/api/v1/merchant/profile/2fa")
                        .header("Authorization", "Bearer " + token1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("enabled", true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.twoFactorEnabled", is(true)));

        mockMvc.perform(get("/api/v1/merchant/profile")
                        .header("Authorization", "Bearer " + token1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.twoFactorEnabled", is(true)));

        // 6. Second login with NEW password creates distinct second session, revoke-all clears token1
        // Wait briefly so JWT exp/iat differs if within same second? Or add distinct role claim? Even if same second, JWT with same iat differs?
        // Actually JWT iat is epoch seconds; use Thread.sleep(1050) to guarantee a distinct session token
        Thread.sleep(1050);
        MvcResult login2 = mockMvc.perform(post("/api/v1/merchant/login")
                        .header("User-Agent", "Mozilla/5.0 (iPhone)")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", newPass
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        String token2 = objectMapper.readTree(login2.getResponse().getContentAsString())
                .path("data").path("token").asText();
        assertNotEquals(token1, token2);

        MvcResult sessionsRes = mockMvc.perform(get("/api/v1/merchant/profile")
                        .header("Authorization", "Bearer " + token2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessions", hasSize(2)))
                .andReturn();

        JsonNode sessions = objectMapper.readTree(sessionsRes.getResponse().getContentAsString())
                .path("data").path("sessions");
        assertTrue(sessions.isArray());

        // Revoke All other sessions using token2
        mockMvc.perform(delete("/api/v1/merchant/profile/sessions")
                        .header("Authorization", "Bearer " + token2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.revokedCount", is(1)));

        // Revoked token1 is now rejected on authenticated calls
        mockMvc.perform(get("/api/v1/merchant/profile")
                        .header("Authorization", "Bearer " + token1))
                .andExpect(status().isUnauthorized());

        // 7. Delete account requires correct password and removes user
        mockMvc.perform(delete("/api/v1/merchant/profile")
                        .header("Authorization", "Bearer " + token2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("password", "WrongPassword"))))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(delete("/api/v1/merchant/profile")
                        .header("Authorization", "Bearer " + token2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("password", newPass))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted", is(true)));

        assertTrue(userRepository.findByEmail(email).isEmpty());

        // Deleted token is immediately rejected and login fails
        mockMvc.perform(get("/api/v1/merchant/profile")
                        .header("Authorization", "Bearer " + token2))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logoutEndpointRevokesActiveToken() throws Exception {
        String email = "logout_owner_" + UUID.randomUUID() + "@fastpay.test";
        MvcResult regRes = mockMvc.perform(post("/api/v1/merchant/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", email,
                                "password", "LogoutPass2026!",
                                "businessName", "Logout Test Co"
                        ))))
                .andExpect(status().isOk())
                .andReturn();

        String token = objectMapper.readTree(regRes.getResponse().getContentAsString())
                .path("data").path("token").asText();

        mockMvc.perform(post("/api/v1/merchant/logout")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.loggedOut", is(true)));

        mockMvc.perform(get("/api/v1/merchant/profile")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }
}
