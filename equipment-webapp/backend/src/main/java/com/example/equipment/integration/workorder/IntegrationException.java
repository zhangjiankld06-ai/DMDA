package com.example.equipment.integration.workorder;

public class IntegrationException extends RuntimeException {

    public enum Code {
        NOT_FOUND,
        CONFLICT,
        TIMEOUT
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
