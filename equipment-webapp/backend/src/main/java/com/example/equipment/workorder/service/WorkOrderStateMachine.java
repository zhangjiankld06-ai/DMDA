package com.example.equipment.workorder.service;

import com.example.equipment.workorder.model.StandardWorkOrderStatus;
import com.example.equipment.workorder.model.WorkOrderCommandType;

import java.util.Map;
import java.util.Set;

import static com.example.equipment.workorder.model.StandardWorkOrderStatus.ACCEPTED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.COMPLETED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.CREATED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.IN_PROGRESS;
import static com.example.equipment.workorder.model.WorkOrderCommandType.ACCEPT;
import static com.example.equipment.workorder.model.WorkOrderCommandType.CLOSE;
import static com.example.equipment.workorder.model.WorkOrderCommandType.COMPLETE;
import static com.example.equipment.workorder.model.WorkOrderCommandType.PROGRESS;

public class WorkOrderStateMachine {

    private static final Map<WorkOrderCommandType, Set<StandardWorkOrderStatus>> ALLOWED_CURRENT = Map.of(
            ACCEPT, Set.of(CREATED),
            PROGRESS, Set.of(ACCEPTED, IN_PROGRESS),
            COMPLETE, Set.of(IN_PROGRESS),
            CLOSE, Set.of(COMPLETED)
    );

    public Set<StandardWorkOrderStatus> allowedCurrent(WorkOrderCommandType type) {
        return ALLOWED_CURRENT.getOrDefault(type, Set.of());
    }

    public void requireTransition(WorkOrderCommandType type, StandardWorkOrderStatus observed) {
        if (!allowedCurrent(type).contains(observed)) {
            throw new IllegalStateException(
                    "Command " + type + " is not allowed for observed work order status " + observed);
        }
    }
}
