package com.thirdprd.payment.customer.auth;

import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.common.exception.AccountConflictException;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.common.exception.ResourceNotFoundException;
import com.thirdprd.payment.common.exception.UnauthorizedException;
import com.thirdprd.payment.config.security.JwtService;
import com.thirdprd.payment.config.security.LoginRateLimiterService;
import com.thirdprd.payment.customer.auth.CustomerAuthDtos.CustomerAuthResponse;
import com.thirdprd.payment.customer.auth.CustomerAuthDtos.CustomerLoginRequest;
import com.thirdprd.payment.customer.auth.CustomerAuthDtos.CustomerProfileDto;
import com.thirdprd.payment.customer.auth.CustomerAuthDtos.CustomerRegisterRequest;
import com.thirdprd.payment.customer.entity.Customer;
import com.thirdprd.payment.customer.repository.CustomerRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
public class CustomerAuthService {

    private static final Logger log = LoggerFactory.getLogger(CustomerAuthService.class);
    private static final BCryptPasswordEncoder PASSWORD_ENCODER = new BCryptPasswordEncoder();
    private static final String DUMMY_HASH = "$2a$10$abcdefghijklmnopqrstuvwxyz1234567890abcdefghijklm";

    private final CustomerRepository customerRepository;
    private final GoogleTokenVerifier googleTokenVerifier;
    private final JwtService jwtService;
    private final LoginRateLimiterService fallbackRateLimiter = new LoginRateLimiterService(null, 5, 15);

    @Autowired(required = false)
    private LoginRateLimiterService loginRateLimiterService;

    public CustomerAuthService(
            CustomerRepository customerRepository,
            GoogleTokenVerifier googleTokenVerifier,
            JwtService jwtService) {
        this.customerRepository = customerRepository;
        this.googleTokenVerifier = googleTokenVerifier;
        this.jwtService = jwtService;
    }

    @Transactional
    public CustomerAuthResponse authenticateWithGoogle(String idToken) {
        return authenticateWithGoogle(idToken, null);
    }

    @Transactional
    public CustomerAuthResponse authenticateWithGoogle(String idToken, String expectedNonce) {
        GoogleUserInfo googleUser = googleTokenVerifier.verify(idToken, expectedNonce);
        String sub = googleUser.sub();
        String normalizedEmail = googleUser.email().trim().toLowerCase();

        Optional<Customer> existingBySub = customerRepository.findByGoogleSub(sub);
        Customer customer;

        if (existingBySub.isPresent()) {
            customer = existingBySub.get();
            customer.setEmailVerified(true);
            if (googleUser.name() != null && !googleUser.name().isBlank()) {
                customer.setName(googleUser.name());
            }
            if (googleUser.pictureUrl() != null && !googleUser.pictureUrl().isBlank()) {
                customer.setProfilePictureUrl(googleUser.pictureUrl());
            }
            customer.setUpdatedAt(Instant.now());
            customer = customerRepository.save(customer);
            log.info("Authenticated existing Google customer id={}", customer.getId());
        } else {
            Optional<Customer> existingByEmail = customerRepository.findByEmailIgnoreCase(normalizedEmail);
            if (existingByEmail.isPresent()) {
                Customer colliding = existingByEmail.get();
                boolean hasPasswordAccount = colliding.getPasswordHash() != null
                        || "LOCAL".equalsIgnoreCase(colliding.getAuthProvider());
                if (hasPasswordAccount || (colliding.getGoogleSub() != null && !sub.equals(colliding.getGoogleSub()))) {
                    throw new AccountConflictException(
                            "ACCOUNT_LINKING_REQUIRED",
                            "An account with this email already exists using password sign-in. Please sign in with your email and password."
                    );
                }
            }

            Customer newCustomer = Customer.builder()
                    .email(normalizedEmail)
                    .name(googleUser.name())
                    .googleSub(sub)
                    .authProvider("GOOGLE")
                    .emailVerified(true)
                    .profilePictureUrl(googleUser.pictureUrl())
                    .passwordHash(null)
                    .build();
            try {
                customer = customerRepository.save(newCustomer);
                log.info("Registered new Google customer id={}", customer.getId());
            } catch (DataIntegrityViolationException ex) {
                customer = customerRepository.findByGoogleSub(sub)
                        .orElseThrow(() -> new AccountConflictException(
                                "ACCOUNT_LINKING_REQUIRED",
                                "An account with this email already exists. Please use your original sign-in method."
                        ));
            }
        }

        return issueAuthResponse(customer);
    }

    @Transactional
    public CustomerAuthResponse registerWithPassword(CustomerRegisterRequest request) {
        if (request == null || request.getEmail() == null || request.getPassword() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Email and password are required");
        }
        String normalizedEmail = request.getEmail().trim().toLowerCase();
        String trimmedPassword = request.getPassword().trim();
        if (trimmedPassword.length() < 8) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Password must be at least 8 characters long");
        }

        Optional<Customer> existing = customerRepository.findByEmailIgnoreCase(normalizedEmail);
        if (existing.isPresent()) {
            throw new AccountConflictException("EMAIL_EXISTS", "A customer account with this email already exists");
        }

        String displayName = (request.getName() != null && !request.getName().isBlank())
                ? request.getName().trim()
                : normalizedEmail.split("@")[0];

        Customer customer = Customer.builder()
                .email(normalizedEmail)
                .name(displayName)
                .passwordHash(PASSWORD_ENCODER.encode(request.getPassword()))
                .authProvider("LOCAL")
                .emailVerified(false)
                .build();

        customer = customerRepository.save(customer);
        log.info("Registered new LOCAL customer id={}", customer.getId());
        return issueAuthResponse(customer);
    }

    public CustomerAuthResponse loginWithPassword(CustomerLoginRequest request) {
        if (request == null || request.getEmail() == null || request.getEmail().isBlank()
                || request.getPassword() == null || request.getPassword().isBlank()) {
            throw new UnauthorizedException("Invalid email or password");
        }

        String normalizedEmail = request.getEmail().trim().toLowerCase();
        String rateKey = "customer:" + normalizedEmail;
        LoginRateLimiterService rateLimiter = loginRateLimiterService != null
                ? loginRateLimiterService : fallbackRateLimiter;

        if (rateLimiter.isLockedOut(rateKey)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    "Too many failed login attempts. Please try again in 15 minutes.");
        }

        Optional<Customer> customerOpt = customerRepository.findByEmailIgnoreCase(normalizedEmail);
        boolean matches = false;
        if (customerOpt.isPresent() && customerOpt.get().getPasswordHash() != null) {
            matches = PASSWORD_ENCODER.matches(request.getPassword(), customerOpt.get().getPasswordHash());
        } else {
            PASSWORD_ENCODER.matches(request.getPassword(), DUMMY_HASH);
        }

        if (!matches) {
            rateLimiter.recordFailedAttempt(rateKey);
            throw new UnauthorizedException("Invalid email or password");
        }

        rateLimiter.reset(rateKey);
        Customer customer = customerOpt.get();
        return issueAuthResponse(customer);
    }

    public CustomerProfileDto getCustomerProfile(UUID customerId) {
        Customer customer = customerRepository.findById(customerId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer", customerId));
        return toProfileDto(customer);
    }

    private CustomerAuthResponse issueAuthResponse(Customer customer) {
        String token = jwtService.generateCustomerToken(
                customer.getId(),
                customer.getEmail(),
                customer.getName(),
                customer.getAuthProvider()
        );
        return new CustomerAuthResponse(token, "Bearer", "CUSTOMER", toProfileDto(customer));
    }

    private CustomerProfileDto toProfileDto(Customer customer) {
        return new CustomerProfileDto(
                customer.getId(),
                customer.getName(),
                customer.getEmail(),
                customer.getAuthProvider(),
                Boolean.TRUE.equals(customer.getEmailVerified()),
                customer.getProfilePictureUrl(),
                "CUSTOMER"
        );
    }
}
