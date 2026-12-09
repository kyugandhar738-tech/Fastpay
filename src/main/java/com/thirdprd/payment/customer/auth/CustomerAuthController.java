package com.thirdprd.payment.customer.auth;

import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.common.exception.UnauthorizedException;
import com.thirdprd.payment.config.security.CustomerPrincipal;
import com.thirdprd.payment.customer.auth.CustomerAuthDtos.CustomerAuthResponse;
import com.thirdprd.payment.customer.auth.CustomerAuthDtos.CustomerLoginRequest;
import com.thirdprd.payment.customer.auth.CustomerAuthDtos.CustomerProfileDto;
import com.thirdprd.payment.customer.auth.CustomerAuthDtos.CustomerRegisterRequest;
import com.thirdprd.payment.customer.auth.CustomerAuthDtos.GoogleAuthRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
public class CustomerAuthController {

    private final CustomerAuthService customerAuthService;

    @Autowired(required = false)
    private GoogleNonceService googleNonceService;

    public CustomerAuthController(CustomerAuthService customerAuthService) {
        this.customerAuthService = customerAuthService;
    }

    @GetMapping("/google/nonce")
    public ResponseEntity<ApiResponse<Map<String, String>>> issueGoogleNonce() {
        GoogleNonceService service = googleNonceService != null ? googleNonceService : new GoogleNonceService();
        return ResponseEntity.ok(ApiResponse.success(Map.of("nonce", service.issueNonce())));
    }

    @PostMapping("/google")
    public ResponseEntity<ApiResponse<CustomerAuthResponse>> authenticateWithGoogle(
            @Valid @RequestBody GoogleAuthRequest request) {
        CustomerAuthResponse response = customerAuthService.authenticateWithGoogle(request.getIdToken(), request.getNonce());
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<CustomerAuthResponse>> register(
            @Valid @RequestBody CustomerRegisterRequest request) {
        CustomerAuthResponse response = customerAuthService.registerWithPassword(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(response));
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<CustomerAuthResponse>> login(
            @Valid @RequestBody CustomerLoginRequest request) {
        CustomerAuthResponse response = customerAuthService.loginWithPassword(request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/me")
    public ResponseEntity<ApiResponse<CustomerProfileDto>> getCurrentCustomer(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof CustomerPrincipal principal)) {
            throw new UnauthorizedException("Customer authentication required");
        }
        return ResponseEntity.ok(ApiResponse.success(customerAuthService.getCustomerProfile(principal.customerId())));
    }
}
