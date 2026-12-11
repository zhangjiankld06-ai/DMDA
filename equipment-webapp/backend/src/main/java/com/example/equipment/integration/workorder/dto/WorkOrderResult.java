package com.example.equipment.integration.workorder.dto;

import com.example.equipment.workorder.model.StandardWorkOrderStatus;

import java.time.LocalDateTime;

public record WorkOrderResult(
        String commandId,
        String externalWorkOrderId,
        StandardWorkOrderStatus standardStatus,
        String remoteStatus,
        LocalDateTime observedAt,
        String correlationId) {
}
