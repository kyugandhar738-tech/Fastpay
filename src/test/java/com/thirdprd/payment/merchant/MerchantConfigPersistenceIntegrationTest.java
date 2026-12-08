package com.thirdprd.payment.merchant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.config.security.JwtService;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantNetbankingBankRepository;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.merchant.repository.MerchantTeamMemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MerchantConfigPersistenceIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private MerchantNetbankingBankRepository netbankingBankRepository;

    @Autowired
    private MerchantTeamMemberRepository teamMemberRepository;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private ObjectMapper objectMapper;

    private UUID merchantA;
    private UUID merchantB;
    private String jwtA;
    private String jwtB;

    @BeforeEach
    void setUp() {
        teamMemberRepository.deleteAll();
        netbankingBankRepository.deleteAll();

        Merchant a = merchantRepository.save(Merchant.builder()
                .name("Config Store A")
                .email("cfg_a_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());
        Merchant b = merchantRepository.save(Merchant.builder()
                .name("Config Store B")
                .email("cfg_b_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());

        merchantA = a.getId();
        merchantB = b.getId();
        jwtA = jwtService.generateToken(merchantA, a.getEmail(), "OWNER");
        jwtB = jwtService.generateToken(merchantB, b.getEmail(), "OWNER");
    }

    @Test
    void testNetbankingBanksAreDbBackedAndTenantIsolated() throws Exception {
        mockMvc.perform(get("/api/v1/merchant/payment-methods/netbanking/banks")
                        .header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(20)));

        // Merchant A disables SBI in DB
        mockMvc.perform(put("/api/v1/merchant/payment-methods/netbanking/toggle")
                        .header("Authorization", "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code", "SBI", "status", "DISABLED"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status", is("DISABLED")));

        assertEquals("DISABLED", netbankingBankRepository
                .findByMerchantIdAndBankCode(merchantA, "SBI").orElseThrow().getStatus());

        // Merchant B remains unaffected (ENABLED)
        mockMvc.perform(get("/api/v1/merchant/payment-methods/netbanking/banks")
                        .header("Authorization", "Bearer " + jwtB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.code=='SBI')].status", contains("ENABLED")));
    }

    @Test
    void testTeamMembersPersistInPostgreSqlPerMerchant() throws Exception {
        mockMvc.perform(post("/api/v1/merchant/team")
                        .header("Authorization", "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "email", "finance.lead@storea.com",
                                "role", "FINANCE"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.email", is("finance.lead@storea.com")))
                .andExpect(jsonPath("$.data.role", is("FINANCE")))
                .andExpect(jsonPath("$.data.status", is("INVITED")));

        assertEquals(1, teamMemberRepository.findByMerchantIdOrderByCreatedAtAsc(merchantA).size());

        mockMvc.perform(get("/api/v1/merchant/team")
                        .header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].email", is("finance.lead@storea.com")));

        // Merchant B does not see Merchant A's team member
        mockMvc.perform(get("/api/v1/merchant/team")
                        .header("Authorization", "Bearer " + jwtB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.email=='finance.lead@storea.com')]", hasSize(0)));
    }
}
