package com.example.equipment.workorder.service;

import com.example.equipment.workorder.model.StandardWorkOrderStatus;
import com.example.equipment.workorder.model.WorkOrderCommandType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Set;
import java.util.stream.Stream;

import static com.example.equipment.workorder.model.StandardWorkOrderStatus.ACCEPTED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.CLOSED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.COMPLETED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.CREATED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.IN_PROGRESS;
import static com.example.equipment.workorder.model.WorkOrderCommandType.ACCEPT;
import static com.example.equipment.workorder.model.WorkOrderCommandType.CLOSE;
import static com.example.equipment.workorder.model.WorkOrderCommandType.COMPLETE;
import static com.example.equipment.workorder.model.WorkOrderCommandType.CREATE;
import static com.example.equipment.workorder.model.WorkOrderCommandType.PROGRESS;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class WorkOrderStateMachineTest {

    private final WorkOrderStateMachine machine = new WorkOrderStateMachine();

    @Test
    void walksTheWholeFlowUsingOnlyObservedRemoteStates() {
        assertDoesNotThrow(() -> machine.requireTransition(ACCEPT, CREATED));
        assertDoesNotThrow(() -> machine.requireTransition(PROGRESS, ACCEPTED));
        assertDoesNotThrow(() -> machine.requireTransition(PROGRESS, IN_PROGRESS));
        assertDoesNotThrow(() -> machine.requireTransition(COMPLETE, IN_PROGRESS));
        assertDoesNotThrow(() -> machine.requireTransition(CLOSE, COMPLETED));
    }

    @Test
    void returnsExactAllowedCurrentStatesAsSets() {
        Set<StandardWorkOrderStatus> acceptStates = machine.allowedCurrent(ACCEPT);

        assertEquals(Set.of(CREATED), acceptStates);
        assertEquals(Set.of(ACCEPTED, IN_PROGRESS), machine.allowedCurrent(PROGRESS));
        assertEquals(Set.of(IN_PROGRESS), machine.allowedCurrent(COMPLETE));
        assertEquals(Set.of(COMPLETED), machine.allowedCurrent(CLOSE));
        assertEquals(Set.of(), machine.allowedCurrent(CREATE));
    }

    @ParameterizedTest
    @MethodSource("illegalTransitions")
    void rejectsIllegalTransitions(WorkOrderCommandType type, StandardWorkOrderStatus observed) {
        assertThrows(IllegalStateException.class, () -> machine.requireTransition(type, observed));
    }

    static Stream<Arguments> illegalTransitions() {
        return Stream.of(
                arguments(ACCEPT, ACCEPTED),
                arguments(ACCEPT, IN_PROGRESS),
                arguments(ACCEPT, COMPLETED),
                arguments(ACCEPT, CLOSED),
                arguments(PROGRESS, CREATED),
                arguments(PROGRESS, COMPLETED),
                arguments(PROGRESS, CLOSED),
                arguments(COMPLETE, CREATED),
                arguments(COMPLETE, ACCEPTED),
                arguments(COMPLETE, COMPLETED),
                arguments(COMPLETE, CLOSED),
                arguments(CLOSE, CREATED),
                arguments(CLOSE, ACCEPTED),
                arguments(CLOSE, IN_PROGRESS),
                arguments(CLOSE, CLOSED)
        );
    }

    @ParameterizedTest
    @EnumSource(WorkOrderCommandType.class)
    void closedWorkOrderRejectsEveryCommand(WorkOrderCommandType type) {
        assertThrows(IllegalStateException.class, () -> machine.requireTransition(type, CLOSED));
    }

    @ParameterizedTest
    @EnumSource(StandardWorkOrderStatus.class)
    void createRejectsEveryExistingRemoteWorkOrder(StandardWorkOrderStatus observed) {
        assertThrows(IllegalStateException.class, () -> machine.requireTransition(CREATE, observed));
    }
}
