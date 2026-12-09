package com.thirdprd.payment.customer.auth;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public final class CustomerAuthDtos {

    private CustomerAuthDtos() {
    }

    public static class GoogleAuthRequest {
        @NotBlank(message = "Google ID token credential is required")
        @JsonAlias({"credential", "id_token"})
        private String idToken;

        private String nonce;

        public GoogleAuthRequest() {
        }

        public GoogleAuthRequest(String idToken) {
            this.idToken = idToken;
        }

        public GoogleAuthRequest(String idToken, String nonce) {
            this.idToken = idToken;
            this.nonce = nonce;
        }

        public String getIdToken() {
            return idToken;
        }

        public void setIdToken(String idToken) {
            this.idToken = idToken;
        }

        public String getNonce() {
            return nonce;
        }

        public void setNonce(String nonce) {
            this.nonce = nonce;
        }
    }

    public static class CustomerLoginRequest {
        @NotBlank(message = "Email is required")
        @Email(message = "Valid email is required")
        private String email;

        @NotBlank(message = "Password is required")
        private String password;

        public CustomerLoginRequest() {
        }

        public CustomerLoginRequest(String email, String password) {
            this.email = email;
            this.password = password;
        }

        public String getEmail() {
            return email;
        }

        public void setEmail(String email) {
            this.email = email;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }

    public static class CustomerRegisterRequest {
        @Size(max = 120, message = "Name must not exceed 120 characters")
        private String name;

        @NotBlank(message = "Email is required")
        @Email(message = "Valid email is required")
        private String email;

        @NotBlank(message = "Password is required")
        @Size(min = 8, max = 100, message = "Password must be between 8 and 100 characters")
        private String password;

        public CustomerRegisterRequest() {
        }

        public CustomerRegisterRequest(String name, String email, String password) {
            this.name = name;
            this.email = email;
            this.password = password;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getEmail() {
            return email;
        }

        public void setEmail(String email) {
            this.email = email;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }

    public record CustomerProfileDto(
            UUID id,
            String name,
            String email,
            String authProvider,
            boolean emailVerified,
            String profilePictureUrl,
            String role
    ) {
    }

    public record CustomerAuthResponse(
            String token,
            String tokenType,
            String role,
            CustomerProfileDto customer
    ) {
    }
}
