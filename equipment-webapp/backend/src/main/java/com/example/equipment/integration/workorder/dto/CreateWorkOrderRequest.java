package com.example.equipment.integration.workorder.dto;

import java.time.LocalDateTime;
import java.util.List;

public record CreateWorkOrderRequest(
        String commandId,
        String sourceSystem,
        String deviceExternalCode,
        String title,
        String description,
        String workType,
        String professional,
        LocalDateTime plannedStart,
        LocalDateTime plannedEnd,
        List<String> attachments) {
}
