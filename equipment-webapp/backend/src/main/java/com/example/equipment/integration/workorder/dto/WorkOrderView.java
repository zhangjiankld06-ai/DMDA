package com.example.equipment.integration.workorder.dto;

import com.example.equipment.workorder.model.StandardWorkOrderStatus;

import java.time.LocalDateTime;
import java.util.List;

public record WorkOrderView(
        String sourceSystem,
        String externalWorkOrderId,
        String deviceExternalCode,
        String title,
        String description,
        String workType,
        String professional,
        LocalDateTime plannedStart,
        LocalDateTime plannedEnd,
        List<String> attachments,
        StandardWorkOrderStatus standardStatus,
        String remoteStatus,
        LocalDateTime observedAt,
        String commandId,
        String correlationId,
        LocalDateTime createdAt) {

    public WorkOrderView(String sourceSystem, String externalWorkOrderId, String deviceExternalCode,
                         String title, String description, String workType, String professional,
                         LocalDateTime plannedStart, LocalDateTime plannedEnd, List<String> attachments,
                         StandardWorkOrderStatus standardStatus, String remoteStatus, LocalDateTime observedAt) {
        this(sourceSystem, externalWorkOrderId, deviceExternalCode, title, description, workType, professional,
                plannedStart, plannedEnd, attachments, standardStatus, remoteStatus, observedAt,
                null, null, null);
    }
}
