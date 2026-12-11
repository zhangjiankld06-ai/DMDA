package com.example.equipment.integration.workorder;

public class IntegrationTimeoutException extends IntegrationException {

    public IntegrationTimeoutException(String message) {
        super(Code.TIMEOUT, message);
    }
}
