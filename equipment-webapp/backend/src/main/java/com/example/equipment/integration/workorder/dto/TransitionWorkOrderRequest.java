package com.example.equipment.integration.workorder.dto;

import java.util.Map;

public record TransitionWorkOrderRequest(
        String commandId,
        String externalWorkOrderId,
        String expectedRemoteStatus,
        Map<String, Object> parameters) {
}
