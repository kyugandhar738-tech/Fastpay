package com.thirdprd.payment.payment.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public class CreatePaymentRequest {

    @NotNull(message = "order_id is required")
    private UUID orderId;

    @NotBlank(message = "method is required (e.g., CARD, UPI, NETBANKING)")
    private String method;

    private String vpa;

    private String upiFlow; // "intent" or "collect"

    private String currency;

    private Long amount;

    private String bank;

    private Boolean confirm;

    private Map<String, Object> notes;

    @JsonIgnore
    private final Map<String, Object> unknownProperties = new LinkedHashMap<>();

    public CreatePaymentRequest() {
    }

    public CreatePaymentRequest(UUID orderId, String method, String vpa, String upiFlow, Map<String, Object> notes) {
        this(orderId, method, vpa, upiFlow, null, null, null, null, notes);
    }

    public CreatePaymentRequest(UUID orderId, String method, String vpa, String upiFlow, String currency,
            Map<String, Object> notes) {
        this(orderId, method, vpa, upiFlow, currency, null, null, null, notes);
    }

    public CreatePaymentRequest(UUID orderId, String method, String vpa, String upiFlow, String currency, Long amount,
            String bank, Boolean confirm, Map<String, Object> notes) {
        this.orderId = orderId;
        this.method = method;
        this.vpa = vpa;
        this.upiFlow = upiFlow;
        this.currency = currency;
        this.amount = amount;
        this.bank = bank;
        this.confirm = confirm;
        this.notes = notes;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public void setOrderId(UUID orderId) {
        this.orderId = orderId;
    }

    public String getMethod() {
        return method;
    }

    public void setMethod(String method) {
        this.method = method;
    }

    public String getVpa() {
        return vpa;
    }

    public void setVpa(String vpa) {
        this.vpa = vpa;
    }

    public String getUpiFlow() {
        return upiFlow;
    }

    public void setUpiFlow(String upiFlow) {
        this.upiFlow = upiFlow;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public Long getAmount() {
        return amount;
    }

    public void setAmount(Long amount) {
        this.amount = amount;
    }

    public String getBank() {
        return bank;
    }

    public void setBank(String bank) {
        this.bank = bank;
    }

    public Boolean getConfirm() {
        return confirm;
    }

    public void setConfirm(Boolean confirm) {
        this.confirm = confirm;
    }

    public Map<String, Object> getNotes() {
        return notes;
    }

    public void setNotes(Map<String, Object> notes) {
        this.notes = notes;
    }

    @JsonAnySetter
    public void captureUnknownProperty(String key, Object value) {
        if (key != null) {
            unknownProperties.put(key, value);
        }
    }

    @JsonIgnore
    public Map<String, Object> getUnknownProperties() {
        return unknownProperties;
    }

    @JsonIgnore
    @AssertTrue(message = "Unknown or unsupported JSON fields are not permitted")
    public boolean isValidRequestSchema() {
        return unknownProperties.isEmpty();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static class Builder {
        private UUID orderId;
        private String method;
        private String vpa;
        private String upiFlow;
        private String currency;
        private Long amount;
        private String bank;
        private Boolean confirm;
        private Map<String, Object> notes;

        public Builder orderId(UUID orderId) {
            this.orderId = orderId;
            return this;
        }

        public Builder method(String method) {
            this.method = method;
            return this;
        }

        public Builder vpa(String vpa) {
            this.vpa = vpa;
            return this;
        }

        public Builder upiFlow(String upiFlow) {
            this.upiFlow = upiFlow;
            return this;
        }

        public Builder currency(String currency) {
            this.currency = currency;
            return this;
        }

        public Builder amount(Long amount) {
            this.amount = amount;
            return this;
        }

        public Builder bank(String bank) {
            this.bank = bank;
            return this;
        }

        public Builder confirm(Boolean confirm) {
            this.confirm = confirm;
            return this;
        }

        public Builder notes(Map<String, Object> notes) {
            this.notes = notes;
            return this;
        }

        public CreatePaymentRequest build() {
            return new CreatePaymentRequest(orderId, method, vpa, upiFlow, currency, amount, bank, confirm, notes);
        }
    }
}
