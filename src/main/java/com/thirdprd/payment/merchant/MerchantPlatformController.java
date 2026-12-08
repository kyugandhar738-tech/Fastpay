package com.thirdprd.payment.merchant;

import com.thirdprd.payment.audit.entity.AuditLog;
import com.thirdprd.payment.audit.repository.AuditLogRepository;
import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.common.exception.ResourceNotFoundException;
import com.thirdprd.payment.common.exception.UnauthorizedException;
import com.thirdprd.payment.config.security.JwtService;
import com.thirdprd.payment.config.security.LoginRateLimiterService;
import com.thirdprd.payment.dispute.entity.Dispute;
import com.thirdprd.payment.dispute.repository.DisputeRepository;
import com.thirdprd.payment.invoice.entity.Invoice;
import com.thirdprd.payment.invoice.repository.InvoiceRepository;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.paymentlink.entity.PaymentLink;
import com.thirdprd.payment.paymentlink.repository.PaymentLinkRepository;
import com.thirdprd.payment.settlement.entity.Settlement;
import com.thirdprd.payment.settlement.repository.SettlementRepository;
import com.thirdprd.payment.user.entity.User;
import com.thirdprd.payment.user.repository.UserRepository;
import com.thirdprd.payment.webhook.entity.MerchantWebhook;
import com.thirdprd.payment.webhook.repository.MerchantWebhookRepository;
import com.thirdprd.payment.merchant.entity.MerchantPaymentMethod;
import com.thirdprd.payment.merchant.entity.MerchantApiKey;
import com.thirdprd.payment.merchant.repository.MerchantApiKeyRepository;
import com.thirdprd.payment.merchant.repository.MerchantPaymentMethodRepository;
import com.thirdprd.payment.order.repository.OrderRepository;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.refund.entity.Refund;
import com.thirdprd.payment.refund.repository.RefundRepository;
import com.thirdprd.payment.common.enums.PaymentStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/v1/merchant")
public class MerchantPlatformController {

    private static final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    // Constant-Time Timing Attack Mitigation Hash
    private static final String DUMMY_HASH = "$2a$10$abcdefghijklmnopqrstuvwxyz1234567890abcdefghijklm";
    private static final Set<String> ALLOWED_TEAM_ROLES = Set.of("OWNER", "ADMIN", "FINANCE", "DEVELOPER", "VIEWER", "MEMBER");

    private final LoginRateLimiterService fallbackLoginRateLimiter = new LoginRateLimiterService(null, 5, 15);

    private static final String[][] DEFAULT_NETBANKING_BANKS = {
            {"SBI", "State Bank of India"}, {"HDFC", "HDFC Bank"}, {"ICICI", "ICICI Bank"},
            {"AXIS", "Axis Bank"}, {"KOTAK", "Kotak Mahindra Bank"}, {"PNB", "Punjab National Bank"},
            {"BOB", "Bank of Baroda"}, {"CANARA", "Canara Bank"}, {"UNION", "Union Bank of India"},
            {"IDFC", "IDFC First Bank"}, {"INDUSIND", "IndusInd Bank"}, {"YES", "YES BANK"},
            {"FEDERAL", "Federal Bank"}, {"BOI", "Bank of India"}, {"INDIAN", "Indian Bank"},
            {"CENTRAL", "Central Bank of India"}, {"UCO", "UCO Bank"}, {"AU_SFB", "AU Small Finance Bank"},
            {"RBL", "RBL Bank"}, {"SIB", "South Indian Bank"}
    };

    private final UserRepository userRepository;
    private final AuditLogRepository auditLogRepository;
    private final MerchantWebhookRepository webhookRepository;
    private final DisputeRepository disputeRepository;
    private final SettlementRepository settlementRepository;
    private final InvoiceRepository invoiceRepository;
    private final PaymentLinkRepository paymentLinkRepository;
    private final JwtService jwtService;
    private final MerchantPaymentMethodRepository paymentMethodRepository;
    @Autowired(required = false)
    private MerchantRepository merchantRepository;
    @Autowired(required = false)
    private PaymentRepository paymentRepository;
    @Autowired(required = false)
    private OrderRepository orderRepository;
    @Autowired(required = false)
    private RefundRepository refundRepository;
    @Autowired(required = false)
    private MerchantApiKeyRepository apiKeyRepository;
    @Autowired(required = false)
    private LoginRateLimiterService loginRateLimiterService;
    @Autowired(required = false)
    private com.thirdprd.payment.merchant.repository.MerchantNetbankingBankRepository netbankingBankRepository;
    @Autowired(required = false)
    private com.thirdprd.payment.merchant.repository.MerchantTeamMemberRepository teamMemberRepository;
    @Autowired(required = false)
    private com.thirdprd.payment.settlement.service.SettlementService settlementService;
    @Autowired(required = false)
    private com.thirdprd.payment.dispute.service.DisputeService disputeService;

    @Autowired
    public MerchantPlatformController(
            UserRepository userRepository,
            AuditLogRepository auditLogRepository,
            MerchantWebhookRepository webhookRepository,
            DisputeRepository disputeRepository,
            SettlementRepository settlementRepository,
            InvoiceRepository invoiceRepository,
            PaymentLinkRepository paymentLinkRepository,
            JwtService jwtService,
            @Autowired(required = false) MerchantPaymentMethodRepository paymentMethodRepository
    ) {
        this.userRepository = userRepository;
        this.auditLogRepository = auditLogRepository;
        this.webhookRepository = webhookRepository;
        this.disputeRepository = disputeRepository;
        this.settlementRepository = settlementRepository;
        this.invoiceRepository = invoiceRepository;
        this.paymentLinkRepository = paymentLinkRepository;
        this.jwtService = jwtService;
        this.paymentMethodRepository = paymentMethodRepository;
    }

    private List<com.thirdprd.payment.merchant.entity.MerchantNetbankingBank> ensureMerchantBanksSeeded(UUID merchantId) {
        if (netbankingBankRepository == null) {
            return List.of();
        }
        List<com.thirdprd.payment.merchant.entity.MerchantNetbankingBank> existing =
                netbankingBankRepository.findByMerchantIdOrderByBankCodeAsc(merchantId);
        if (!existing.isEmpty()) {
            return existing;
        }
        List<com.thirdprd.payment.merchant.entity.MerchantNetbankingBank> seeded = new ArrayList<>();
        for (String[] pair : DEFAULT_NETBANKING_BANKS) {
            com.thirdprd.payment.merchant.entity.MerchantNetbankingBank row = new com.thirdprd.payment.merchant.entity.MerchantNetbankingBank();
            row.setMerchantId(merchantId);
            row.setBankCode(pair[0]);
            row.setBankName(pair[1]);
            row.setStatus("ENABLED");
            seeded.add(row);
        }
        try {
            return netbankingBankRepository.saveAll(seeded);
        } catch (Exception e) {
            return netbankingBankRepository.findByMerchantIdOrderByBankCodeAsc(merchantId);
        }
    }

    // =========================================================================
    // PART A: PROFESSIONAL MERCHANT LOGIN & AUTHENTICATION
    // =========================================================================

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<Map<String, Object>>> login(@RequestBody Map<String, String> request) {
        String email = request.get("email");
        String password = request.get("password");

        if (email == null || email.isBlank() || password == null || password.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResponse.error("UNAUTHORIZED", "Invalid email or password"));
        }

        String normalizedEmail = email.trim().toLowerCase();
        LoginRateLimiterService rateLimiter = loginRateLimiterService != null
                ? loginRateLimiterService : fallbackLoginRateLimiter;

        // 1. Distributed Redis-backed Rate Limiting / Lockout Check
        if (rateLimiter.isLockedOut(normalizedEmail)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(ApiResponse.error("RATE_LIMIT_EXCEEDED", "Too many failed attempts. Account temporarily locked for 15 minutes."));
        }

        // 2. User Lookup & Constant-Time Validation
        Optional<User> userOpt = userRepository.findByEmail(normalizedEmail);
        boolean passwordMatches = false;

        if (userOpt.isPresent()) {
            passwordMatches = passwordEncoder.matches(password, userOpt.get().getPasswordHash());
        } else {
            // Constant-Time Timing Defense against Email Enumeration
            passwordEncoder.matches(password, DUMMY_HASH);
        }

        if (!passwordMatches) {
            rateLimiter.recordFailedAttempt(normalizedEmail);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResponse.error("UNAUTHORIZED", "Invalid email or password"));
        }

        User user = userOpt.get();
        if (Boolean.FALSE.equals(user.getIsActive())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error("ACCOUNT_DISABLED", "This user account has been disabled"));
        }

        // Reset failed attempt tracking on successful login
        rateLimiter.reset(normalizedEmail);
        UUID merchantId = resolveOrCreateMerchantId(user.getEmail(), user.getName());

        // Issue HMAC-SHA256 JWT Token
        String token = jwtService.generateToken(merchantId, user.getEmail(), user.getRole());

        // Audit Log Entry
        logAuditAction(merchantId, user.getId(), user.getName(), "ACTION_LOGIN", "USER", user.getId().toString());

        Map<String, Object> data = Map.of(
                "token", token,
                "merchantId", merchantId.toString(),
                "user", Map.of(
                        "id", user.getId().toString(),
                        "email", user.getEmail(),
                        "name", user.getName(),
                        "role", user.getRole()
                )
        );

        return ResponseEntity.ok(ApiResponse.success(data));
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<ApiResponse<Map<String, Object>>> forgotPassword(@RequestBody Map<String, String> request) {
        // Honest Non-Functional Stub Disclaimer
        Map<String, Object> response = Map.of(
                "status", "DEMO_MODE_STUB",
                "message", "Password reset email delivery is disabled in demo mode. Please contact your system administrator."
        );
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    // =========================================================================
    // PART B: ONBOARDING & REGISTRATION
    // =========================================================================

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<Map<String, Object>>> registerMerchant(@RequestBody Map<String, Object> request) {
        String email = (String) request.get("email");
        String password = (String) request.get("password");
        String businessName = (String) request.get("businessName");

        if (email == null || email.isBlank() || password == null || password.isBlank()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(ApiResponse.error("BAD_REQUEST", "Email and password are required"));
        }
        if (password.trim().length() < 8) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(ApiResponse.error("WEAK_PASSWORD", "Password must be at least 8 characters long"));
        }

        String normalizedEmail = email.trim().toLowerCase();
        if (userRepository.findByEmail(normalizedEmail).isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.error("EMAIL_EXISTS", "A user with this email address already exists"));
        }

        // Create & Persist User
        User user = User.builder()
                .email(normalizedEmail)
                .passwordHash(passwordEncoder.encode(password))
                .name(businessName != null ? businessName : "Merchant User")
                .role("OWNER")
                .build();
        user = userRepository.save(user);

        UUID merchantUuid = resolveOrCreateMerchantId(user.getEmail(), user.getName());
        String merchantIdStr = "merch_FP" + merchantUuid.toString().replaceAll("-", "").substring(0, 8);
        String token = jwtService.generateToken(merchantUuid, user.getEmail(), user.getRole());

        logAuditAction(merchantUuid, user.getId(), user.getName(), "ACTION_REGISTER", "MERCHANT", merchantIdStr);

        Map<String, Object> response = Map.of(
                "token", token,
                "merchantId", merchantIdStr,
                "businessName", user.getName(),
                "email", user.getEmail(),
                "kycStatus", "NOT_VERIFIED"
        );

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    // =========================================================================
    // PART C: AUDIT LOGS
    // =========================================================================

    @GetMapping("/logs")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getAuditLogs(@RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        List<AuditLog> dbLogs = auditLogRepository.findTop20ByMerchantIdOrderByCreatedAtDesc(merchantId);

        List<Map<String, Object>> logs = new ArrayList<>();
        for (AuditLog log : dbLogs) {
            logs.add(Map.of(
                    "id", log.getAuditId() != null ? log.getAuditId() : log.getId().toString(),
                    "timestamp", log.getCreatedAt().toString(),
                    "user", log.getUserName() != null ? log.getUserName() : "System",
                    "action", log.getAction(),
                    "resource", log.getResourceType() + " (" + (log.getResourceId() != null ? log.getResourceId() : "--") + ")",
                    "ip", log.getIpAddress() != null ? log.getIpAddress() : "127.0.0.1",
                    "status", "Success"
            ));
        }

        return ResponseEntity.ok(ApiResponse.success(logs));
    }

    // =========================================================================
    // =========================================================================
    // PART D: PAYMENT METHODS (NETBANKING, UPI, CARDS, WALLETS, EMI)
    // =========================================================================

    @GetMapping("/payment-methods")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getPaymentMethods(@RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        List<MerchantPaymentMethod> dbMethods = paymentMethodRepository != null ? paymentMethodRepository.findByMerchantId(merchantId) : Collections.emptyList();

        List<Map<String, Object>> response = new ArrayList<>();
        if (!dbMethods.isEmpty()) {
            for (MerchantPaymentMethod pm : dbMethods) {
                Map<String, Object> map = new HashMap<>();
                map.put("id", pm.getId() != null ? pm.getId().toString() : "");
                map.put("method", pm.getMethod());
                map.put("status", pm.getStatus());
                map.put("configuration", pm.getConfiguration() != null ? pm.getConfiguration() : "{}");
                response.add(map);
            }
        } else {
            String[] defaultMethods = {"UPI", "UPI_QR", "CREDIT_CARD", "DEBIT_CARD", "NET_BANKING", "WALLET", "EMI"};
            for (String method : defaultMethods) {
                Map<String, Object> map = new HashMap<>();
                map.put("method", method);
                map.put("status", "ENABLED");
                map.put("configuration", "{}");
                response.add(map);
            }
        }
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/payment-methods")
    public ResponseEntity<ApiResponse<Map<String, Object>>> configurePaymentMethod(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, String> request) {
        UUID merchantId = extractMerchantId(authHeader);
        String method = request.get("method");
        String status = request.getOrDefault("status", "ENABLED");
        String config = request.getOrDefault("configuration", "{}");

        if (method == null || method.isBlank()) {
            return ResponseEntity.badRequest().body(ApiResponse.error("BAD_REQUEST", "Method name is required"));
        }

        if (paymentMethodRepository != null) {
            MerchantPaymentMethod mpm = paymentMethodRepository.findByMerchantIdAndMethod(merchantId, method)
                    .orElseGet(() -> MerchantPaymentMethod.builder()
                            .merchantId(merchantId)
                            .method(method)
                            .status(status)
                            .configuration(config)
                            .build());
            mpm.setStatus(status);
            mpm.setConfiguration(config);
            paymentMethodRepository.save(mpm);
        }

        Map<String, Object> resp = new HashMap<>();
        resp.put("merchantId", merchantId.toString());
        resp.put("method", method);
        resp.put("status", status);
        resp.put("configuration", config);
        return ResponseEntity.ok(ApiResponse.success(resp));
    }

    @GetMapping("/payment-methods/netbanking/banks")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getNetbankingBanks(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        List<com.thirdprd.payment.merchant.entity.MerchantNetbankingBank> banks = ensureMerchantBanksSeeded(merchantId);
        List<Map<String, Object>> response = new ArrayList<>(banks.size());
        for (com.thirdprd.payment.merchant.entity.MerchantNetbankingBank bank : banks) {
            response.add(Map.of(
                    "code", bank.getBankCode(),
                    "name", bank.getBankName(),
                    "status", bank.getStatus()
            ));
        }
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PutMapping("/payment-methods/netbanking/toggle")
    public ResponseEntity<ApiResponse<Map<String, Object>>> toggleNetbankingBank(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, String> request) {
        UUID merchantId = extractMerchantId(authHeader);
        String code = request.get("code") != null ? request.get("code").trim().toUpperCase() : null;
        String status = request.get("status"); // "ENABLED" or "DISABLED"

        ensureMerchantBanksSeeded(merchantId);
        Optional<com.thirdprd.payment.merchant.entity.MerchantNetbankingBank> bankOpt = (code != null && netbankingBankRepository != null)
                ? netbankingBankRepository.findByMerchantIdAndBankCode(merchantId, code)
                : Optional.empty();
        if (bankOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(ApiResponse.error("NOT_FOUND", "Bank code not found"));
        }

        com.thirdprd.payment.merchant.entity.MerchantNetbankingBank bank = bankOpt.get();
        bank.setStatus(status != null ? status.trim().toUpperCase() : "ENABLED");
        bank.setUpdatedAt(Instant.now());
        bank = netbankingBankRepository.save(bank);

        return ResponseEntity.ok(ApiResponse.success(Map.of(
                "code", bank.getBankCode(),
                "name", bank.getBankName(),
                "status", bank.getStatus()
        )));
    }

    // =========================================================================
    // PART E: WEBHOOKS BACKEND
    // =========================================================================

    @Autowired(required = false)
    private com.thirdprd.payment.webhook.repository.WebhookDeliveryRepository webhookDeliveryRepository;

    @GetMapping("/webhooks")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getWebhooks(@RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        List<MerchantWebhook> list = webhookRepository.findByMerchantId(merchantId);

        List<Map<String, Object>> response = new ArrayList<>();
        for (MerchantWebhook w : list) {
            List<com.thirdprd.payment.webhook.entity.WebhookDelivery> deliveries = webhookDeliveryRepository != null
                    ? webhookDeliveryRepository.findByWebhookIdOrderByCreatedAtDesc(w.getWebhookId())
                    : List.of();
            String lastDelivery = deliveries.isEmpty()
                    ? "Never"
                    : (deliveries.get(0).getDeliveredAt() != null
                        ? deliveries.get(0).getDeliveredAt().toString()
                        : deliveries.get(0).getUpdatedAt().toString());
            long deliveredCount = deliveries.stream().filter(d -> "DELIVERED".equals(d.getStatus())).count();
            String successRate = deliveries.isEmpty()
                    ? "N/A"
                    : Math.round((deliveredCount * 100.0) / deliveries.size()) + "%";

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", w.getWebhookId());
            row.put("url", w.getUrl());
            row.put("secret", maskSecret(w.getSecretEncrypted()));
            row.put("status", w.getStatus());
            row.put("events", List.of("payment.captured", "payment.failed"));
            row.put("lastDelivery", lastDelivery);
            row.put("successRate", successRate);
            row.put("totalDeliveries", deliveries.size());
            response.add(row);
        }

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/webhooks/deliveries")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getWebhookDeliveries(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestParam(value = "webhookId", required = false) String webhookId) {
        UUID merchantId = extractMerchantId(authHeader);
        if (webhookDeliveryRepository == null) {
            return ResponseEntity.ok(ApiResponse.success(List.of()));
        }
        List<com.thirdprd.payment.webhook.entity.WebhookDelivery> list =
                (webhookId != null && !webhookId.isBlank())
                        ? webhookDeliveryRepository.findByWebhookIdOrderByCreatedAtDesc(webhookId).stream()
                                .filter(d -> merchantId.equals(d.getMerchantId()))
                                .toList()
                        : webhookDeliveryRepository.findByMerchantIdOrderByCreatedAtDesc(merchantId);

        List<Map<String, Object>> response = new ArrayList<>();
        for (com.thirdprd.payment.webhook.entity.WebhookDelivery d : list) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", d.getId());
            item.put("webhookId", d.getWebhookId());
            item.put("eventType", d.getEventType());
            item.put("eventId", d.getEventId());
            item.put("targetUrl", d.getTargetUrl());
            item.put("status", d.getStatus());
            item.put("httpStatus", d.getHttpStatus());
            item.put("attemptCount", d.getAttemptCount());
            item.put("lastError", d.getLastError());
            item.put("deliveredAt", d.getDeliveredAt() != null ? d.getDeliveredAt().toString() : null);
            item.put("nextRetryAt", d.getNextRetryAt() != null ? d.getNextRetryAt().toString() : null);
            item.put("createdAt", d.getCreatedAt().toString());
            response.add(item);
        }
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/webhooks")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createWebhook(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, String> request) {
        UUID merchantId = extractMerchantId(authHeader);
        String validatedUrl = com.thirdprd.payment.webhook.service.WebhookUrlValidator.validateAndNormalize(request.get("url"));

        String webhookId = "wh_" + UUID.randomUUID().toString().substring(0, 12);
        String secret = "whsec_" + UUID.randomUUID().toString().replaceAll("-", "");

        MerchantWebhook webhook = MerchantWebhook.builder()
                .webhookId(webhookId)
                .merchantId(merchantId)
                .url(validatedUrl)
                .secretEncrypted(secret)
                .status("ACTIVE")
                .build();
        webhook = webhookRepository.save(webhook);

        Map<String, Object> data = Map.of(
                "id", webhook.getWebhookId(),
                "url", webhook.getUrl(),
                "secret", webhook.getSecretEncrypted(),
                "status", webhook.getStatus()
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(data));
    }

    // =========================================================================
    // PART F: DISPUTES & CHARGEBACKS LIFECYCLE
    // =========================================================================

    @GetMapping("/disputes")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getDisputes(@RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        List<Dispute> list = disputeService != null
                ? disputeService.getDisputes(merchantId)
                : disputeRepository.findByMerchantIdOrderByCreatedAtDesc(merchantId);

        List<Map<String, Object>> response = new ArrayList<>();
        for (Dispute d : list) {
            response.add(toDisputeMap(d));
        }

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/disputes")
    public ResponseEntity<ApiResponse<Map<String, Object>>> openDispute(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> request) {
        UUID merchantId = extractMerchantId(authHeader);
        if (disputeService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ApiResponse.error("SERVICE_UNAVAILABLE", "Dispute service unavailable"));
        }
        Object paymentIdObj = request.get("paymentId");
        if (paymentIdObj == null || String.valueOf(paymentIdObj).isBlank()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(ApiResponse.error("BAD_REQUEST", "paymentId is required"));
        }
        UUID paymentId = UUID.fromString(String.valueOf(paymentIdObj));
        Long amountPaise = request.get("amount") != null ? ((Number) request.get("amount")).longValue() : null;
        String reason = request.get("reason") != null ? String.valueOf(request.get("reason")) : "CUSTOMER_DISPUTE";

        Dispute dispute = disputeService.openDispute(merchantId, paymentId, amountPaise, reason);
        logAuditAction(merchantId, null, "Merchant", "DISPUTE_OPENED", "DISPUTE", dispute.getDisputeId());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(toDisputeMap(dispute)));
    }

    @PostMapping("/disputes/{id}/respond")
    public ResponseEntity<ApiResponse<Map<String, Object>>> respondToDispute(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String id,
            @RequestBody Map<String, String> request) {
        UUID merchantId = extractMerchantId(authHeader);
        String textEvidence = request.get("evidenceText");
        Dispute dispute;
        if (disputeService != null) {
            dispute = disputeService.submitEvidence(merchantId, id, textEvidence != null ? textEvidence : "Evidence submitted");
        } else {
            dispute = disputeRepository.findByMerchantIdAndDisputeId(merchantId, id)
                    .orElseThrow(() -> new ResourceNotFoundException("Dispute", id));
            dispute.setStatus("UNDER_REVIEW");
            dispute.setEvidenceText(textEvidence);
            dispute.setEvidenceSubmittedAt(Instant.now());
            dispute.setUpdatedAt(Instant.now());
            dispute = disputeRepository.save(dispute);
        }

        logAuditAction(merchantId, null, "Merchant", "DISPUTE_RESPONDED", "DISPUTE", id);

        Map<String, Object> response = new LinkedHashMap<>(toDisputeMap(dispute));
        response.put("disputeId", dispute.getDisputeId());
        response.put("evidenceSubmitted", dispute.getEvidenceText() != null ? dispute.getEvidenceText() : "Evidence submitted");
        response.put("updatedAt", dispute.getUpdatedAt().toString());
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/disputes/{id}/resolve")
    public ResponseEntity<ApiResponse<Map<String, Object>>> resolveDispute(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String id,
            @RequestBody Map<String, String> request) {
        UUID merchantId = extractMerchantId(authHeader);
        if (disputeService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ApiResponse.error("SERVICE_UNAVAILABLE", "Dispute service unavailable"));
        }
        String outcome = request.get("outcome");
        String notes = request.get("resolutionNotes");
        Dispute dispute = disputeService.resolveDispute(merchantId, id, outcome, notes);
        logAuditAction(merchantId, null, "Merchant", "DISPUTE_RESOLVED_" + dispute.getStatus(), "DISPUTE", id);
        return ResponseEntity.ok(ApiResponse.success(toDisputeMap(dispute)));
    }

    private Map<String, Object> toDisputeMap(Dispute d) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", d.getDisputeId());
        row.put("disputeId", d.getDisputeId());
        row.put("paymentId", d.getPaymentId().toString());
        row.put("amount", d.getAmount());
        row.put("reason", d.getReason());
        row.put("status", d.getStatus());
        row.put("dueDate", d.getResponseDeadline() != null ? d.getResponseDeadline().toString() : "");
        row.put("evidenceText", d.getEvidenceText() != null ? d.getEvidenceText() : "");
        row.put("evidenceSubmittedAt", d.getEvidenceSubmittedAt() != null ? d.getEvidenceSubmittedAt().toString() : null);
        row.put("resolvedAt", d.getResolvedAt() != null ? d.getResolvedAt().toString() : null);
        row.put("resolutionNotes", d.getResolutionNotes() != null ? d.getResolutionNotes() : "");
        return row;
    }

    // =========================================================================
    // PART G: REAL SETTLEMENTS & PAYOUT ENGINE
    // =========================================================================

    @GetMapping("/settlements")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getSettlements(@RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        List<Settlement> dbSettlements = settlementService != null
                ? settlementService.getMerchantSettlements(merchantId)
                : settlementRepository.findByMerchantIdOrderBySettlementDateDescCreatedAtDesc(merchantId);

        List<Map<String, Object>> response = new ArrayList<>();
        for (Settlement s : dbSettlements) {
            response.add(toSettlementMap(s));
        }

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/settlements/summary")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getSettlementSummary(@RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        if (settlementService == null) {
            return ResponseEntity.ok(ApiResponse.success(Map.of(
                    "merchantId", merchantId.toString(),
                    "unsettledBalancePaise", 0L,
                    "settledTotalPaise", 0L,
                    "settlementCount", 0
            )));
        }
        return ResponseEntity.ok(ApiResponse.success(settlementService.getSettlementSummary(merchantId)));
    }

    @PostMapping("/settlements")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createSettlementPayout(@RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        if (settlementService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ApiResponse.error("SERVICE_UNAVAILABLE", "Settlement service unavailable"));
        }
        Settlement settlement = settlementService.settleMerchantNow(merchantId);
        logAuditAction(merchantId, null, "Merchant", "ACTION_SETTLEMENT_PROCESSED", "SETTLEMENT", settlement.getSettlementId());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(toSettlementMap(settlement)));
    }

    private Map<String, Object> toSettlementMap(Settlement s) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", s.getSettlementId());
        row.put("date", s.getSettlementDate().toString());
        row.put("grossAmount", s.getGrossAmount());
        row.put("fees", s.getFees());
        row.put("gst", s.getGst());
        row.put("refunds", s.getRefunds());
        row.put("adjustments", s.getAdjustments() != null ? s.getAdjustments() : 0L);
        row.put("netAmount", s.getNetAmount());
        row.put("status", s.getStatus());
        row.put("utr", s.getUtr() != null ? s.getUtr() : "");
        return row;
    }

    // =========================================================================
    // PART H: INVOICES, PAYMENT LINKS, TEAM MEMBERS
    // =========================================================================

    @GetMapping("/invoices")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getInvoices(@RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        List<Invoice> list = invoiceRepository.findByMerchantId(merchantId);

        List<Map<String, Object>> response = new ArrayList<>();
        for (Invoice inv : list) {
            response.add(Map.of(
                    "id", inv.getInvoiceId(),
                    "invoiceNumber", inv.getInvoiceNumber(),
                    "amount", inv.getTotal(),
                    "status", inv.getStatus(),
                    "dueDate", inv.getDueDate() != null ? inv.getDueDate().toString() : LocalDate.now().plusDays(7).toString()
            ));
        }

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/invoices")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createInvoice(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> request) {
        UUID merchantId = extractMerchantId(authHeader);
        Long total = request.get("total") != null ? ((Number) request.get("total")).longValue() : 5000L;

        Invoice invoice = Invoice.builder()
                .invoiceId("inv_" + UUID.randomUUID().toString().substring(0, 10))
                .merchantId(merchantId)
                .invoiceNumber("INV-2026-" + (int)(Math.random() * 900 + 100))
                .subtotal(total)
                .total(total)
                .status("ISSUED")
                .dueDate(LocalDate.now().plusDays(7))
                .build();
        invoice = invoiceRepository.save(invoice);

        Map<String, Object> data = Map.of(
                "id", invoice.getInvoiceId(),
                "invoiceNumber", invoice.getInvoiceNumber(),
                "total", invoice.getTotal(),
                "status", invoice.getStatus()
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(data));
    }

    @GetMapping("/links")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getPaymentLinks(@RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        List<PaymentLink> list = paymentLinkRepository.findByMerchantId(merchantId);

        List<Map<String, Object>> response = new ArrayList<>();
        for (PaymentLink link : list) {
            response.add(Map.of(
                    "id", link.getPaymentLinkId(),
                    "shortCode", link.getShortCode(),
                    "amount", link.getAmount(),
                    "description", link.getDescription() != null ? link.getDescription() : "",
                    "status", link.getStatus()
            ));
        }

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/links")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createPaymentLink(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> request) {
        UUID merchantId = extractMerchantId(authHeader);
        Long amount = request.get("amount") != null ? ((Number) request.get("amount")).longValue() : 10000L;
        if (amount < 100) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(ApiResponse.error("BAD_REQUEST", "Minimum payment link amount is 100 minor units"));
        }
        int maxUses = request.get("maxUses") != null ? ((Number) request.get("maxUses")).intValue() : 1;
        if (maxUses < 1) {
            maxUses = 1;
        }
        long expiresInSec = request.get("expiresInSeconds") != null
                ? ((Number) request.get("expiresInSeconds")).longValue()
                : 7L * 24 * 3600;
        String desc = request.get("description") != null ? String.valueOf(request.get("description")) : null;

        String shortCode = "plink_" + UUID.randomUUID().toString().substring(0, 8);
        PaymentLink link = PaymentLink.builder()
                .paymentLinkId("plink_id_" + UUID.randomUUID().toString().substring(0, 8))
                .merchantId(merchantId)
                .amount(amount)
                .description(desc != null ? desc : "FastPay Payment Link")
                .shortCode(shortCode)
                .status("ACTIVE")
                .maxUses(maxUses)
                .expiresAt(Instant.now().plusSeconds(expiresInSec))
                .build();
        link = paymentLinkRepository.save(link);

        Map<String, Object> data = Map.of(
                "id", link.getPaymentLinkId(),
                "shortCode", link.getShortCode(),
                "amount", link.getAmount(),
                "status", link.getStatus(),
                "maxUses", link.getMaxUses(),
                "usedCount", link.getUsedCount(),
                "expiresAt", link.getExpiresAt() != null ? link.getExpiresAt().toString() : ""
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(data));
    }

    @GetMapping("/team")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getTeamMembers(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        List<Map<String, Object>> members = new ArrayList<>();
        if (teamMemberRepository != null) {
            for (com.thirdprd.payment.merchant.entity.MerchantTeamMember m :
                    teamMemberRepository.findByMerchantIdOrderByCreatedAtAsc(merchantId)) {
                members.add(Map.of(
                        "id", m.getId().toString(),
                        "email", m.getEmail(),
                        "name", m.getName(),
                        "role", m.getRole(),
                        "status", m.getStatus()
                ));
            }
        }
        if (members.isEmpty() && merchantRepository != null) {
            merchantRepository.findById(merchantId).ifPresent(m -> members.add(Map.of(
                    "email", m.getEmail(),
                    "name", m.getName(),
                    "role", "OWNER",
                    "status", "ACTIVE"
            )));
        }
        return ResponseEntity.ok(ApiResponse.success(members));
    }

    @PostMapping("/team")
    public ResponseEntity<ApiResponse<Map<String, Object>>> inviteTeamMember(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, String> request) {
        UUID merchantId = extractMerchantId(authHeader);
        String email = request.get("email") != null ? request.get("email").trim().toLowerCase() : null;
        if (email == null || email.isBlank() || !email.contains("@")) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(ApiResponse.error("BAD_REQUEST", "Valid team member email is required"));
        }
        String role = request.get("role") != null && !request.get("role").isBlank()
                ? request.get("role").trim().toUpperCase() : "MEMBER";
        if (!ALLOWED_TEAM_ROLES.contains(role)) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(ApiResponse.error("BAD_REQUEST", "Invalid team member role: " + role));
        }
        String name = request.get("name") != null && !request.get("name").isBlank()
                ? request.get("name").trim() : email.split("@")[0];

        if (teamMemberRepository == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ApiResponse.error("SERVICE_UNAVAILABLE", "Team persistence unavailable"));
        }

        com.thirdprd.payment.merchant.entity.MerchantTeamMember entity =
                teamMemberRepository.findByMerchantIdAndEmail(merchantId, email)
                        .orElseGet(com.thirdprd.payment.merchant.entity.MerchantTeamMember::new);
        entity.setMerchantId(merchantId);
        entity.setEmail(email);
        entity.setName(name);
        entity.setRole(role);
        if (entity.getId() == null) {
            entity.setStatus("INVITED");
            entity.setCreatedAt(Instant.now());
        }
        entity.setUpdatedAt(Instant.now());
        entity = teamMemberRepository.save(entity);
        logAuditAction(merchantId, merchantId, "Merchant", "TEAM_MEMBER_INVITED", "TEAM_MEMBER", entity.getId().toString());

        Map<String, Object> member = Map.of(
                "id", entity.getId().toString(),
                "email", entity.getEmail(),
                "name", entity.getName(),
                "role", entity.getRole(),
                "status", entity.getStatus()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(member));
    }

    @GetMapping("/refunds")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getMerchantRefunds(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        if (refundRepository == null) {
            return ResponseEntity.ok(ApiResponse.success(List.of()));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Refund r : refundRepository.findByMerchantIdOrderByCreatedAtDesc(merchantId)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", r.getId().toString());
            item.put("paymentId", r.getPaymentId().toString());
            item.put("amount", r.getAmount());
            item.put("currency", r.getCurrency());
            item.put("status", r.getStatus().name());
            item.put("reason", r.getReason() != null ? r.getReason() : "");
            item.put("createdAt", r.getCreatedAt() != null ? r.getCreatedAt().toString() : "");
            rows.add(item);
        }
        return ResponseEntity.ok(ApiResponse.success(rows));
    }

    @GetMapping("/dashboard-summary")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getDashboardSummary(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        List<Payment> payments = paymentRepository != null
                ? paymentRepository.findByMerchantIdOrderByCreatedAtDesc(merchantId)
                : List.of();
        List<Refund> refunds = refundRepository != null
                ? refundRepository.findByMerchantIdOrderByCreatedAtDesc(merchantId)
                : List.of();

        long totalVolumePaise = 0L;
        long successVolumePaise = 0L;
        long successCount = 0L;
        Map<String, Long> methodCounts = new LinkedHashMap<>();
        for (Payment p : payments) {
            long amt = p.getAmount() != null ? p.getAmount() : 0L;
            totalVolumePaise += amt;
            if (p.getStatus() == PaymentStatus.SUCCESS || p.getStatus() == PaymentStatus.SETTLED
                    || p.getStatus() == PaymentStatus.SETTLEMENT_PENDING) {
                successVolumePaise += amt;
                successCount++;
            }
            String m = p.getMethod() != null ? p.getMethod().toUpperCase() : "OTHER";
            methodCounts.merge(m, 1L, Long::sum);
        }

        long totalRefundsPaise = refunds.stream()
                .mapToLong(r -> r.getAmount() != null ? r.getAmount() : 0L)
                .sum();

        double successRate = payments.isEmpty() ? 0.0
                : Math.round((successCount * 1000.0) / payments.size()) / 10.0;

        List<Map<String, Object>> recent = new ArrayList<>();
        for (int i = 0; i < Math.min(payments.size(), 10); i++) {
            Payment p = payments.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", p.getId().toString());
            row.put("orderId", p.getOrderId().toString());
            row.put("amount", p.getAmount());
            row.put("currency", p.getCurrency());
            row.put("method", p.getMethod() != null ? p.getMethod() : "UPI");
            row.put("provider", p.getProvider() != null ? p.getProvider() : "");
            row.put("status", p.getStatus().name());
            row.put("createdAt", p.getCreatedAt() != null ? p.getCreatedAt().toString() : "");
            recent.add(row);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalPaymentsCount", payments.size());
        summary.put("totalVolumePaise", totalVolumePaise);
        summary.put("successfulVolumePaise", successVolumePaise);
        summary.put("successRatePercent", successRate);
        summary.put("refundsCount", refunds.size());
        summary.put("refundsVolumePaise", totalRefundsPaise);
        summary.put("methodCounts", methodCounts);
        summary.put("recentPayments", recent);
        return ResponseEntity.ok(ApiResponse.success(summary));
    }

    @GetMapping("/api-keys")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getMerchantApiKeys(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        if (apiKeyRepository == null) {
            return ResponseEntity.ok(ApiResponse.success(List.of()));
        }
        List<Map<String, Object>> keys = new ArrayList<>();
        for (MerchantApiKey k : apiKeyRepository.findByMerchantIdOrderByCreatedAtDesc(merchantId)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", k.getId().toString());
            row.put("keyId", k.getKeyId());
            row.put("isTestMode", Boolean.TRUE.equals(k.getIsTestMode()));
            row.put("createdAt", k.getCreatedAt() != null ? k.getCreatedAt().toString() : "");
            row.put("revokedAt", k.getRevokedAt() != null ? k.getRevokedAt().toString() : null);
            keys.add(row);
        }
        return ResponseEntity.ok(ApiResponse.success(keys));
    }

    @PostMapping("/api-keys")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createMerchantApiKey(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody(required = false) Map<String, Object> request) {
        UUID merchantId = extractMerchantId(authHeader);
        if (apiKeyRepository == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ApiResponse.error("SERVICE_UNAVAILABLE", "API key repository unavailable"));
        }
        boolean isTestMode = request == null || !Boolean.FALSE.equals(request.get("isTestMode"));
        String prefix = isTestMode ? "rzp_test_" : "rzp_live_";
        String keyId = prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String rawSecret = "sec_" + UUID.randomUUID().toString().replace("-", "");

        MerchantApiKey entity = MerchantApiKey.builder()
                .merchantId(merchantId)
                .keyId(keyId)
                .keySecretHash(passwordEncoder.encode(rawSecret))
                .isTestMode(isTestMode)
                .build();
        entity = apiKeyRepository.save(entity);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", entity.getId().toString());
        data.put("keyId", keyId);
        data.put("secret", rawSecret);
        data.put("isTestMode", isTestMode);
        data.put("createdAt", entity.getCreatedAt().toString());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(data));
    }

    @DeleteMapping("/api-keys/{keyId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> revokeMerchantApiKeyDelete(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String keyId) {
        return revokeMerchantApiKey(authHeader, keyId);
    }

    @PostMapping("/api-keys/{keyId}/revoke")
    public ResponseEntity<ApiResponse<Map<String, Object>>> revokeMerchantApiKey(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable String keyId) {
        UUID merchantId = extractMerchantId(authHeader);
        if (apiKeyRepository == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ApiResponse.error("SERVICE_UNAVAILABLE", "API key repository unavailable"));
        }

        Optional<MerchantApiKey> keyOpt = apiKeyRepository.findByKeyId(keyId);
        if (keyOpt.isEmpty()) {
            try {
                keyOpt = apiKeyRepository.findById(UUID.fromString(keyId));
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (keyOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(ApiResponse.error("NOT_FOUND", "API key not found"));
        }

        MerchantApiKey key = keyOpt.get();
        if (!merchantId.equals(key.getMerchantId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error("FORBIDDEN", "Access denied to revoke another merchant's API key"));
        }

        if (key.getRevokedAt() == null) {
            key.setRevokedAt(Instant.now());
            key = apiKeyRepository.save(key);
            logAuditAction(merchantId, merchantId, "Merchant", "ACTION_API_KEY_REVOKED", "API_KEY", key.getKeyId());
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", key.getId().toString());
        data.put("keyId", key.getKeyId());
        data.put("revokedAt", key.getRevokedAt().toString());
        data.put("status", "REVOKED");
        return ResponseEntity.ok(ApiResponse.success(data));
    }

    // =========================================================================
    // HELPER METHODS
    // =========================================================================

    private UUID extractMerchantId(String authHeader) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UUID principalMerchantId) {
            return principalMerchantId;
        }
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring(7).trim();
            if (jwtService.validateToken(token)) {
                String merchantIdStr = jwtService.getMerchantIdFromToken(token);
                if (merchantIdStr != null) {
                    try {
                        return UUID.fromString(merchantIdStr);
                    } catch (IllegalArgumentException ignored) {}
                }
            }
        }
        throw new UnauthorizedException("Valid merchant authentication is required");
    }

    private UUID resolveOrCreateMerchantId(String email, String businessName) {
        if (merchantRepository == null || email == null || email.isBlank()) {
            return UUID.randomUUID();
        }
        return merchantRepository.findByEmail(email)
                .map(Merchant::getId)
                .orElseGet(() -> {
                    Merchant merchant = Merchant.builder()
                            .name(businessName != null && !businessName.isBlank() ? businessName : "FastPay Merchant")
                            .email(email)
                            .status("ACTIVE")
                            .build();
                    return merchantRepository.save(merchant).getId();
                });
    }

    private String maskSecret(String secret) {
        if (secret == null || secret.length() <= 8) {
            return "****";
        }
        return secret.substring(0, 6) + "****" + secret.substring(secret.length() - 4);
    }

    private void logAuditAction(UUID merchantId, UUID userId, String userName, String action, String resourceType, String resourceId) {
        try {
            AuditLog log = AuditLog.builder()
                    .auditId("audit_" + UUID.randomUUID().toString().substring(0, 8))
                    .merchantId(merchantId)
                    .userId(userId)
                    .userName(userName)
                    .action(action)
                    .resourceType(resourceType)
                    .resourceId(resourceId)
                    .ipAddress(resolveClientIp())
                    .build();
            auditLogRepository.save(log);
        } catch (Exception ignored) {}
    }

    private String resolveClientIp() {
        try {
            if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
                jakarta.servlet.http.HttpServletRequest req = attrs.getRequest();
                String forwardedFor = req.getHeader("X-Forwarded-For");
                if (forwardedFor != null && !forwardedFor.isBlank()) {
                    return forwardedFor.split(",")[0].trim();
                }
                if (req.getRemoteAddr() != null && !req.getRemoteAddr().isBlank()) {
                    return req.getRemoteAddr();
                }
            }
        } catch (Exception ignored) {
        }
        return "unknown";
    }
}
