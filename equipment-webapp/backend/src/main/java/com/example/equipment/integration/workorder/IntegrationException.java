package com.example.equipment.integration.workorder;

public class IntegrationException extends RuntimeException {

    public enum Code {
        AUTH_EXPIRED,
        PERMISSION_DENIED,
        VALIDATION,
        RATE_LIMIT,
        NOT_FOUND,
        CONFLICT,
        TIMEOUT,
        UNAVAILABLE
    }

    private final Code code;

    public IntegrationException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
