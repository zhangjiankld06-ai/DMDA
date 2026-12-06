package com.example.equipment.analysis.service;

import java.util.Map;

public interface ModelGateway {

    Map<String, Object> generateAdvice(String prompt);

    default String modelVersion() {
        return null;
    }

    final class UnavailableException extends RuntimeException {
        public UnavailableException(String message) {
            super(message);
        }

        public UnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    final class OutputRejectedException extends IllegalStateException {
        public OutputRejectedException(String message) {
            super(message);
        }

        public OutputRejectedException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
