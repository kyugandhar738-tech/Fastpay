package com.thirdprd.payment.common.exception;

public class AccountConflictException extends RuntimeException {
    private final String code;

    public AccountConflictException(String code, String message) {
        super(message);
        this.code = code != null ? code : "ACCOUNT_CONFLICT";
    }

    public String getCode() {
        return code;
    }
}
