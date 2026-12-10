package com.thirdprd.payment.merchant;

import com.thirdprd.payment.audit.entity.AuditLog;
import com.thirdprd.payment.audit.repository.AuditLogRepository;
import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.common.exception.AccountConflictException;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.common.exception.ResourceNotFoundException;
import com.thirdprd.payment.common.exception.ServiceUnavailableException;
import com.thirdprd.payment.common.exception.UnauthorizedException;
import com.thirdprd.payment.config.security.JwtService;
import com.thirdprd.payment.config.security.LoginRateLimiterService;
import com.thirdprd.payment.dispute.entity.Dispute;
import com.thirdprd.payment.dispute.repository.DisputeRepository;
import com.thirdprd.payment.invoice.entity.Invoice;
import com.thirdprd.payment.invoice.repository.InvoiceRepository;
import com.thirdprd.payment.merchant.auth.GoogleNonceService;
import com.thirdprd.payment.merchant.auth.GoogleTokenVerifier;
import com.thirdprd.payment.merchant.auth.GoogleUserInfo;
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
    @Autowired(required = false)
    private com.thirdprd.payment.merchant.repository.MerchantSessionRepository merchantSessionRepository;
    @Autowired(required = false)
    private GoogleTokenVerifier googleTokenVerifier;
    @Autowired(required = false)
    private GoogleNonceService googleNonceService;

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

        if (userOpt.isPresent() && userOpt.get().getPasswordHash() != null) {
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
        recordOrTouchSession(merchantId, user.getId(), token);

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

    @GetMapping("/google/nonce")
    public ResponseEntity<ApiResponse<Map<String, String>>> getGoogleNonce() {
        if (googleNonceService == null) {
            throw new ServiceUnavailableException("Google Sign-In nonce service is unavailable.");
        }
        return ResponseEntity.ok(ApiResponse.success(Map.of("nonce", googleNonceService.issueNonce())));
    }

    @PostMapping("/google")
    public ResponseEntity<ApiResponse<Map<String, Object>>> loginWithGoogle(
            @RequestBody(required = false) Map<String, String> request) {
        if (googleTokenVerifier == null) {
            throw new ServiceUnavailableException("Google Sign-In is not configured on this server.");
        }
        String credential = request != null
                ? (request.get("credential") != null ? request.get("credential") : request.get("idToken"))
                : null;
        if (credential == null || credential.isBlank()) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.error("BAD_REQUEST", "Google ID token credential is required"));
        }
        String nonce = request != null ? request.get("nonce") : null;

        GoogleUserInfo verified = googleTokenVerifier.verify(credential.trim(), nonce);
        if (!verified.emailVerified()) {
            throw new UnauthorizedException("Google account email address is not verified.");
        }

        String normalizedEmail = verified.email().trim().toLowerCase(Locale.ROOT);
        Optional<User> bySub = userRepository.findByGoogleSub(verified.sub());

        User user;
        boolean isNewAccount = false;
        if (bySub.isPresent()) {
            user = bySub.get();
            if (Boolean.FALSE.equals(user.getIsActive())) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(ApiResponse.error("ACCOUNT_DISABLED", "This user account has been disabled"));
            }
            user.setEmailVerified(true);
            if ((user.getName() == null || user.getName().isBlank())
                    && verified.name() != null && !verified.name().isBlank()) {
                user.setName(verified.name().trim());
            }
            if (verified.pictureUrl() != null && !verified.pictureUrl().isBlank()) {
                user.setProfilePictureUrl(verified.pictureUrl().trim());
            }
            user.setUpdatedAt(Instant.now());
            user = userRepository.save(user);
        } else {
            Optional<User> byEmail = userRepository.findByEmail(normalizedEmail);
            if (byEmail.isPresent()) {
                throw new AccountConflictException(
                        "ACCOUNT_LINKING_REQUIRED",
                        "An existing merchant account already uses " + normalizedEmail
                                + ". Please sign in with your registered email and password."
                );
            }
            String displayName = (verified.name() != null && !verified.name().isBlank())
                    ? verified.name().trim()
                    : normalizedEmail.substring(0, normalizedEmail.indexOf('@'));
            User newUser = User.builder()
                    .email(normalizedEmail)
                    .passwordHash(null)
                    .name(displayName)
                    .role("OWNER")
                    .jobTitle("Owner")
                    .googleSub(verified.sub())
                    .authProvider("GOOGLE")
                    .emailVerified(true)
                    .profilePictureUrl(verified.pictureUrl())
                    .isActive(true)
                    .twoFactorEnabled(false)
                    .build();
            newUser.setPasswordUpdatedAt(null);
            user = userRepository.save(newUser);
            isNewAccount = true;
        }

        UUID merchantId = resolveOrCreateMerchantId(user.getEmail(), user.getName());
        String token = jwtService.generateToken(merchantId, user.getEmail(), user.getRole());
        recordOrTouchSession(merchantId, user.getId(), token);

        logAuditAction(
                merchantId,
                user.getId(),
                user.getName(),
                isNewAccount ? "ACTION_GOOGLE_REGISTER" : "ACTION_GOOGLE_LOGIN",
                "USER",
                user.getId().toString()
        );

        Map<String, Object> userPayload = new LinkedHashMap<>();
        userPayload.put("id", user.getId().toString());
        userPayload.put("email", user.getEmail());
        userPayload.put("name", user.getName());
        userPayload.put("role", user.getRole());
        userPayload.put("authProvider", user.getAuthProvider());
        userPayload.put("emailVerified", Boolean.TRUE.equals(user.getEmailVerified()));
        if (user.getProfilePictureUrl() != null) {
            userPayload.put("pictureUrl", user.getProfilePictureUrl());
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", token);
        data.put("merchantId", merchantId.toString());
        data.put("newAccount", isNewAccount);
        data.put("user", userPayload);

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
        recordOrTouchSession(merchantUuid, user.getId(), token);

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
    // PART B2: MERCHANT PROFILE, PASSWORD, 2FA, SESSIONS, LOGOUT & ACCOUNT DELETE
    // =========================================================================

    @GetMapping("/profile")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getProfile(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        String token = extractBearerToken(authHeader);
        User user = resolveAuthenticatedUser(token, merchantId).orElse(null);
        Merchant merchant = merchantRepository != null ? merchantRepository.findById(merchantId).orElse(null) : null;

        if (token != null && user != null) {
            recordOrTouchSession(merchantId, user.getId(), token);
        }

        return ResponseEntity.ok(ApiResponse.success(buildProfilePayload(merchantId, user, merchant, token)));
    }

    @RequestMapping(value = "/profile", method = {RequestMethod.PUT, RequestMethod.PATCH})
    public ResponseEntity<ApiResponse<Map<String, Object>>> updateProfile(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> request) {
        UUID merchantId = extractMerchantId(authHeader);
        String token = extractBearerToken(authHeader);
        User user = resolveAuthenticatedUser(token, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("User", merchantId));

        String rawName = request.get("name") != null ? String.valueOf(request.get("name")).trim() : null;
        if (rawName != null) {
            if (rawName.isBlank()) {
                return ResponseEntity.badRequest().body(ApiResponse.error("BAD_REQUEST", "Name cannot be empty"));
            }
            user.setName(rawName);
        }

        if (request.containsKey("phone")) {
            String phone = request.get("phone") != null ? String.valueOf(request.get("phone")).trim() : null;
            user.setPhone(phone != null && !phone.isBlank() ? phone : null);
        }

        if (request.containsKey("jobTitle")) {
            String jobTitle = request.get("jobTitle") != null ? String.valueOf(request.get("jobTitle")).trim() : null;
            if (jobTitle != null && !jobTitle.isBlank()) {
                user.setJobTitle(jobTitle);
            }
        }

        user.setUpdatedAt(Instant.now());
        user = userRepository.save(user);

        Merchant merchant = merchantRepository != null ? merchantRepository.findById(merchantId).orElse(null) : null;
        if (merchant != null && request.get("businessName") != null) {
            String businessName = String.valueOf(request.get("businessName")).trim();
            if (!businessName.isBlank()) {
                merchant.setName(businessName);
                merchant = merchantRepository.save(merchant);
            }
        }

        logAuditAction(merchantId, user.getId(), user.getName(), "ACTION_PROFILE_UPDATED", "USER", user.getId().toString());
        return ResponseEntity.ok(ApiResponse.success(buildProfilePayload(merchantId, user, merchant, token)));
    }

    @PostMapping("/profile/change-password")
    public ResponseEntity<ApiResponse<Map<String, Object>>> changePassword(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, String> request) {
        UUID merchantId = extractMerchantId(authHeader);
        String token = extractBearerToken(authHeader);
        User user = resolveAuthenticatedUser(token, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("User", merchantId));

        String currentPassword = request != null ? request.get("currentPassword") : null;
        String newPassword = request != null ? request.get("newPassword") : null;
        String confirmPassword = request != null ? request.get("confirmPassword") : null;
        boolean hasExistingPassword = user.getPasswordHash() != null && !user.getPasswordHash().isBlank();

        if (newPassword == null || newPassword.isBlank()) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.error("BAD_REQUEST", "New password is required"));
        }
        if (hasExistingPassword) {
            if (currentPassword == null || currentPassword.isBlank()) {
                return ResponseEntity.badRequest()
                        .body(ApiResponse.error("BAD_REQUEST", "Current password and new password are required"));
            }
            if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(ApiResponse.error("INVALID_PASSWORD", "Current password is incorrect"));
            }
        }
        if (newPassword.trim().length() < 8) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.error("WEAK_PASSWORD", "New password must be at least 8 characters long"));
        }
        if (confirmPassword != null && !newPassword.equals(confirmPassword)) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.error("PASSWORD_MISMATCH", "New password and confirmation do not match"));
        }
        if (hasExistingPassword && passwordEncoder.matches(newPassword, user.getPasswordHash())) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.error("PASSWORD_REUSE", "New password must differ from current password"));
        }

        Instant now = Instant.now();
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setPasswordUpdatedAt(now);
        user.setUpdatedAt(now);
        userRepository.save(user);

        logAuditAction(merchantId, user.getId(), user.getName(), "ACTION_PASSWORD_CHANGED", "USER", user.getId().toString());

        return ResponseEntity.ok(ApiResponse.success(Map.of(
                "message", "Password updated successfully",
                "passwordUpdatedAt", now.toString()
        )));
    }

    @PostMapping("/profile/2fa")
    public ResponseEntity<ApiResponse<Map<String, Object>>> toggleTwoFactorAuth(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> request) {
        UUID merchantId = extractMerchantId(authHeader);
        String token = extractBearerToken(authHeader);
        User user = resolveAuthenticatedUser(token, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("User", merchantId));

        boolean enabled = Boolean.TRUE.equals(request.get("enabled"))
                || "true".equalsIgnoreCase(String.valueOf(request.get("enabled")));
        user.setTwoFactorEnabled(enabled);
        user.setUpdatedAt(Instant.now());
        userRepository.save(user);

        logAuditAction(merchantId, user.getId(), user.getName(),
                enabled ? "ACTION_2FA_ENABLED" : "ACTION_2FA_DISABLED",
                "USER", user.getId().toString());

        return ResponseEntity.ok(ApiResponse.success(Map.of(
                "twoFactorEnabled", enabled,
                "message", enabled ? "Two-factor authentication enabled" : "Two-factor authentication disabled"
        )));
    }

    @DeleteMapping("/profile/sessions/{sessionId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> revokeSession(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @PathVariable UUID sessionId) {
        UUID merchantId = extractMerchantId(authHeader);
        String token = extractBearerToken(authHeader);
        String currentFingerprint = token != null ? fingerprintToken(token) : "";

        if (merchantSessionRepository == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(ApiResponse.error("SERVICE_UNAVAILABLE", "Session persistence unavailable"));
        }

        com.thirdprd.payment.merchant.entity.MerchantSession session = merchantSessionRepository.findById(sessionId)
                .orElseThrow(() -> new ResourceNotFoundException("MerchantSession", sessionId));
        if (!merchantId.equals(session.getMerchantId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error("FORBIDDEN", "Access denied to revoke another merchant's session"));
        }

        boolean wasCurrent = currentFingerprint.equals(session.getTokenFingerprint());
        if (session.getRevokedAt() == null) {
            session.setRevokedAt(Instant.now());
            merchantSessionRepository.save(session);
        }

        logAuditAction(merchantId, merchantId, "Merchant", "ACTION_SESSION_REVOKED", "SESSION", sessionId.toString());
        return ResponseEntity.ok(ApiResponse.success(Map.of(
                "revokedSessionId", sessionId.toString(),
                "revokedCurrentSession", wasCurrent
        )));
    }

    @DeleteMapping("/profile/sessions")
    public ResponseEntity<ApiResponse<Map<String, Object>>> revokeAllOtherSessions(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        String token = extractBearerToken(authHeader);
        String currentFingerprint = token != null ? fingerprintToken(token) : "";

        int revokedCount = 0;
        if (merchantSessionRepository != null) {
            Instant now = Instant.now();
            List<com.thirdprd.payment.merchant.entity.MerchantSession> activeSessions =
                    merchantSessionRepository.findByMerchantIdAndRevokedAtIsNullOrderByLastActiveAtDesc(merchantId);
            for (com.thirdprd.payment.merchant.entity.MerchantSession s : activeSessions) {
                if (!currentFingerprint.equals(s.getTokenFingerprint())) {
                    s.setRevokedAt(now);
                    merchantSessionRepository.save(s);
                    revokedCount++;
                }
            }
        }

        logAuditAction(merchantId, merchantId, "Merchant", "ACTION_ALL_SESSIONS_REVOKED", "SESSION", String.valueOf(revokedCount));
        return ResponseEntity.ok(ApiResponse.success(Map.of(
                "revokedCount", revokedCount,
                "message", revokedCount > 0 ? "All other active sessions revoked" : "No other active sessions to revoke"
        )));
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Map<String, Object>>> logout(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        UUID merchantId = extractMerchantId(authHeader);
        String token = extractBearerToken(authHeader);
        User user = resolveAuthenticatedUser(token, merchantId).orElse(null);

        if (merchantSessionRepository != null && token != null) {
            merchantSessionRepository.findFirstByMerchantIdAndTokenFingerprintAndRevokedAtIsNull(
                            merchantId, fingerprintToken(token))
                    .ifPresent(s -> {
                        s.setRevokedAt(Instant.now());
                        merchantSessionRepository.save(s);
                    });
        }

        logAuditAction(merchantId, user != null ? user.getId() : merchantId,
                user != null ? user.getName() : "Merchant", "ACTION_LOGOUT", "USER", merchantId.toString());

        return ResponseEntity.ok(ApiResponse.success(Map.of(
                "loggedOut", true,
                "message", "Signed out successfully"
        )));
    }

    @DeleteMapping("/profile")
    public ResponseEntity<ApiResponse<Map<String, Object>>> deleteAccount(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody(required = false) Map<String, String> request) {
        UUID merchantId = extractMerchantId(authHeader);
        String token = extractBearerToken(authHeader);
        User user = resolveAuthenticatedUser(token, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("User", merchantId));

        boolean hasExistingPassword = user.getPasswordHash() != null && !user.getPasswordHash().isBlank();
        String password = request != null ? request.get("password") : null;
        String confirmText = request != null ? request.get("confirmText") : null;
        if (hasExistingPassword) {
            if (password == null || password.isBlank()) {
                return ResponseEntity.badRequest()
                        .body(ApiResponse.error("BAD_REQUEST", "Current password is required to delete your account"));
            }
            if (!passwordEncoder.matches(password, user.getPasswordHash())) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(ApiResponse.error("INVALID_PASSWORD", "Incorrect password. Account was not deleted."));
            }
        } else if (!"DELETE".equals(confirmText)) {
            return ResponseEntity.badRequest()
                    .body(ApiResponse.error("BAD_REQUEST", "Confirmation text DELETE is required to delete your Google SSO account"));
        }

        if (merchantSessionRepository != null) {
            Instant now = Instant.now();
            for (com.thirdprd.payment.merchant.entity.MerchantSession s :
                    merchantSessionRepository.findByMerchantIdAndRevokedAtIsNullOrderByLastActiveAtDesc(merchantId)) {
                s.setRevokedAt(now);
                merchantSessionRepository.save(s);
            }
        }

        logAuditAction(merchantId, user.getId(), user.getName(), "ACTION_ACCOUNT_DELETED", "USER", user.getId().toString());
        userRepository.delete(user);

        return ResponseEntity.ok(ApiResponse.success(Map.of(
                "deleted", true,
                "message", "Merchant user account deleted permanently"
        )));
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
        UUID paymentId = parseRequiredUuid(paymentIdObj, "paymentId");
        Long amountPaise = parseOptionalLong(request.get("amount"), "amount");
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
        Long parsedTotal = parseOptionalLong(request.get("total"), "total");
        Long total = parsedTotal != null ? parsedTotal : 5000L;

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
        Long parsedAmount = parseOptionalLong(request.get("amount"), "amount");
        Long amount = parsedAmount != null ? parsedAmount : 10000L;
        if (amount < 100) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(ApiResponse.error("BAD_REQUEST", "Minimum payment link amount is 100 minor units"));
        }
        Integer parsedMaxUses = parseOptionalInt(request.get("maxUses"), "maxUses");
        int maxUses = (parsedMaxUses != null && parsedMaxUses >= 1) ? parsedMaxUses : 1;
        Long parsedExpiresIn = parseOptionalLong(request.get("expiresInSeconds"), "expiresInSeconds");
        long expiresInSec = parsedExpiresIn != null ? parsedExpiresIn : 7L * 24 * 3600;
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

    private String extractBearerToken(String authHeader) {
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring(7).trim();
            return token.isEmpty() ? null : token;
        }
        return null;
    }

    private Optional<User> resolveAuthenticatedUser(String token, UUID merchantId) {
        if (token != null) {
            String email = jwtService.getEmailFromToken(token);
            if (email != null && !email.isBlank()) {
                Optional<User> byEmail = userRepository.findByEmail(email.trim().toLowerCase());
                if (byEmail.isPresent()) {
                    return byEmail;
                }
            }
        }
        if (merchantRepository != null) {
            Optional<Merchant> mOpt = merchantRepository.findById(merchantId);
            if (mOpt.isPresent() && mOpt.get().getEmail() != null) {
                return userRepository.findByEmail(mOpt.get().getEmail().trim().toLowerCase());
            }
        }
        return Optional.empty();
    }

    private String fingerprintToken(String token) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(digest.digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return String.valueOf(token.hashCode());
        }
    }

    private String resolveUserAgentHeader() {
        try {
            if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
                String ua = attrs.getRequest().getHeader("User-Agent");
                return (ua != null && !ua.isBlank()) ? ua.substring(0, Math.min(ua.length(), 480)) : "Web Browser";
            }
        } catch (Exception ignored) {
        }
        return "Web Browser";
    }

    private String summarizeDeviceName(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) return "Browser Session";
        String lower = userAgent.toLowerCase(Locale.ROOT);
        if (lower.contains("iphone")) return "iPhone Safari / App";
        if (lower.contains("android")) return "Android Device";
        if (lower.contains("mac os") || lower.contains("macintosh")) return "Mac Desktop";
        if (lower.contains("windows")) return "Windows Desktop";
        if (lower.contains("linux")) return "Linux Desktop";
        return "Web Browser";
    }

    private void recordOrTouchSession(UUID merchantId, UUID userId, String token) {
        if (merchantSessionRepository == null || token == null || token.isBlank()) {
            return;
        }
        try {
            String fingerprint = fingerprintToken(token);
            String ua = resolveUserAgentHeader();
            com.thirdprd.payment.merchant.entity.MerchantSession session = merchantSessionRepository
                    .findFirstByMerchantIdAndTokenFingerprintAndRevokedAtIsNull(merchantId, fingerprint)
                    .orElseGet(() -> {
                        com.thirdprd.payment.merchant.entity.MerchantSession s =
                                new com.thirdprd.payment.merchant.entity.MerchantSession();
                        s.setMerchantId(merchantId);
                        s.setUserId(userId);
                        s.setTokenFingerprint(fingerprint);
                        s.setDeviceName(summarizeDeviceName(ua));
                        s.setUserAgent(ua);
                        s.setIpAddress(resolveClientIp());
                        s.setCreatedAt(Instant.now());
                        return s;
                    });
            session.setLastActiveAt(Instant.now());
            merchantSessionRepository.save(session);
        } catch (Exception ignored) {
        }
    }

    private Map<String, Object> buildProfilePayload(UUID merchantId, User user, Merchant merchant, String currentToken) {
        String fullName = user != null && user.getName() != null ? user.getName()
                : (merchant != null && merchant.getName() != null ? merchant.getName() : "Merchant User");
        String email = user != null && user.getEmail() != null ? user.getEmail()
                : (merchant != null && merchant.getEmail() != null ? merchant.getEmail() : "");
        String phone = user != null && user.getPhone() != null ? user.getPhone() : "";
        String businessName = merchant != null && merchant.getName() != null ? merchant.getName() : fullName;
        String role = user != null && user.getRole() != null ? user.getRole() : "OWNER";
        String jobTitle = user != null && user.getJobTitle() != null && !user.getJobTitle().isBlank()
                ? user.getJobTitle() : role;
        boolean twoFactorEnabled = user != null && Boolean.TRUE.equals(user.getTwoFactorEnabled());
        boolean hasPassword = user != null && user.getPasswordHash() != null && !user.getPasswordHash().isBlank();
        String authProvider = user != null && user.getAuthProvider() != null ? user.getAuthProvider() : "LOCAL";
        Instant pwdUpdated = user != null ? user.getPasswordUpdatedAt() : Instant.now();

        String[] nameParts = fullName.trim().split("\\s+", 2);
        String firstName = nameParts.length > 0 ? nameParts[0] : fullName;
        String lastName = nameParts.length > 1 ? nameParts[1] : "";
        String initials = buildInitials(fullName);

        String currentFingerprint = currentToken != null ? fingerprintToken(currentToken) : "";
        List<Map<String, Object>> sessionsList = new ArrayList<>();
        if (merchantSessionRepository != null) {
            for (com.thirdprd.payment.merchant.entity.MerchantSession s :
                    merchantSessionRepository.findByMerchantIdAndRevokedAtIsNullOrderByLastActiveAtDesc(merchantId)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", s.getId().toString());
                row.put("deviceName", s.getDeviceName());
                row.put("userAgent", s.getUserAgent() != null ? s.getUserAgent() : "Web Browser");
                row.put("ipAddress", s.getIpAddress() != null ? s.getIpAddress() : "127.0.0.1");
                row.put("lastActiveAt", s.getLastActiveAt().toString());
                row.put("current", currentFingerprint.equals(s.getTokenFingerprint()));
                sessionsList.add(row);
            }
        }

        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("userId", user != null ? user.getId().toString() : merchantId.toString());
        profile.put("merchantId", merchantId.toString());
        profile.put("name", fullName);
        profile.put("firstName", firstName);
        profile.put("lastName", lastName);
        profile.put("initials", initials);
        profile.put("email", email);
        profile.put("phone", phone);
        profile.put("businessName", businessName);
        profile.put("role", role);
        profile.put("jobTitle", jobTitle);
        profile.put("twoFactorEnabled", twoFactorEnabled);
        profile.put("hasPassword", hasPassword);
        profile.put("authProvider", authProvider);
        profile.put("profilePictureUrl", user != null && user.getProfilePictureUrl() != null ? user.getProfilePictureUrl() : "");
        profile.put("passwordUpdatedAt", pwdUpdated != null ? pwdUpdated.toString() : null);
        profile.put("sessions", sessionsList);
        return profile;
    }

    private String buildInitials(String name) {
        if (name == null || name.isBlank()) return "FP";
        String[] parts = name.trim().split("\\s+");
        if (parts.length == 1) {
            return parts[0].substring(0, Math.min(2, parts[0].length())).toUpperCase();
        }
        return (parts[0].substring(0, 1) + parts[parts.length - 1].substring(0, 1)).toUpperCase();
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

    private UUID parseRequiredUuid(Object value, String fieldName) {
        if (value == null || String.valueOf(value).isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, fieldName + " is required");
        }
        try {
            return UUID.fromString(String.valueOf(value).trim());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Invalid UUID format for field '" + fieldName + "'");
        }
    }

    private Long parseOptionalLong(Object value, String fieldName) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number num) {
            return num.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Invalid numeric value for field '" + fieldName + "'");
        }
    }

    private Integer parseOptionalInt(Object value, String fieldName) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number num) {
            return num.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Invalid integer value for field '" + fieldName + "'");
        }
    }
}
