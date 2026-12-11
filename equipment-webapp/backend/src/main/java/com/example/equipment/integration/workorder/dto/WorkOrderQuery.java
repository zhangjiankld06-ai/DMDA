package com.example.equipment.integration.workorder.dto;

import com.example.equipment.workorder.model.StandardWorkOrderStatus;

import java.time.LocalDateTime;

public record WorkOrderQuery(
        String deviceExternalCode,
        StandardWorkOrderStatus standardStatus,
        String commandId,
        String title,
        LocalDateTime createdFrom,
        LocalDateTime createdTo) {

    public WorkOrderQuery(String deviceExternalCode, StandardWorkOrderStatus standardStatus) {
        this(deviceExternalCode, standardStatus, null, null, null, null);
    }
}
