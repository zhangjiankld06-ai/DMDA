package com.example.equipment.integration.workorder.dto;

import com.example.equipment.workorder.model.StandardWorkOrderStatus;

public record WorkOrderQuery(
        String deviceExternalCode,
        StandardWorkOrderStatus standardStatus) {
}
