package com.thirdprd.payment.common.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class ApiResponse<T> {

    private boolean success;
    private T data;
    private ErrorDetails error;
    private Instant timestamp;

    public ApiResponse() {
    }

    public ApiResponse(boolean success, T data, ErrorDetails error, Instant timestamp) {
        this.success = success;
        this.data = data;
        this.error = error;
        this.timestamp = timestamp;
    }

    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(true, data, null, Instant.now());
    }

    public static <T> ApiResponse<T> error(String code, String message) {
        return new ApiResponse<>(false, null, new ErrorDetails(code, message), Instant.now());
    }

    public boolean isSuccess() {
        return success;
    }

    public void setSuccess(boolean success) {
        this.success = success;
    }

    public T getData() {
        return data;
    }

    public void setData(T data) {
        this.data = data;
    }

    public ErrorDetails getError() {
        return error;
    }

    public void setError(ErrorDetails error) {
        this.error = error;
    }

    public Instant getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(Instant timestamp) {
        this.timestamp = timestamp;
    }

    public static class ErrorDetails {
        private String code;
        private String message;
        private String description;

        public ErrorDetails() {
        }

        public ErrorDetails(String code, String description) {
            this.code = code;
            this.message = description;
            this.description = description;
        }

        public String getCode() {
            return code;
        }

        public void setCode(String code) {
            this.code = code;
        }

        public String getMessage() {
            return message != null ? message : description;
        }

        public void setMessage(String message) {
            this.message = message;
            if (this.description == null) {
                this.description = message;
            }
        }

        public String getDescription() {
            return description != null ? description : message;
        }

        public void setDescription(String description) {
            this.description = description;
            if (this.message == null) {
                this.message = description;
            }
        }
    }
}
