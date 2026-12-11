package com.example.equipment.integration.workorder.sim;

import com.example.equipment.integration.workorder.IntegrationException;
import com.example.equipment.integration.workorder.IntegrationTimeoutException;
import com.example.equipment.integration.workorder.WorkOrderPort;
import com.example.equipment.integration.workorder.dto.CreateWorkOrderRequest;
import com.example.equipment.integration.workorder.dto.TransitionWorkOrderRequest;
import com.example.equipment.integration.workorder.dto.WorkOrderQuery;
import com.example.equipment.integration.workorder.dto.WorkOrderResult;
import com.example.equipment.integration.workorder.dto.WorkOrderView;
import com.example.equipment.workorder.model.StandardWorkOrderStatus;
import com.example.equipment.workorder.model.WorkOrderCommandType;
import com.example.equipment.workorder.service.WorkOrderStateMachine;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static com.example.equipment.integration.workorder.IntegrationException.Code.CONFLICT;
import static com.example.equipment.integration.workorder.IntegrationException.Code.NOT_FOUND;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.ACCEPTED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.CLOSED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.COMPLETED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.CREATED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.IN_PROGRESS;
import static com.example.equipment.workorder.model.WorkOrderCommandType.ACCEPT;
import static com.example.equipment.workorder.model.WorkOrderCommandType.CLOSE;
import static com.example.equipment.workorder.model.WorkOrderCommandType.COMPLETE;
import static com.example.equipment.workorder.model.WorkOrderCommandType.PROGRESS;

@Component
@ConditionalOnProperty(name = "integration.workorder.mode", havingValue = "simulated", matchIfMissing = true)
public class SimulatedWorkOrderAdapter implements WorkOrderPort {

    private final Map<String, WorkOrderView> workOrders = new ConcurrentHashMap<>();
    private final Map<String, WorkOrderResult> commandResults = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicLong correlationSequence = new AtomicLong();
    private final AtomicReference<IntegrationException.Code> nextFailure = new AtomicReference<>();
    private final WorkOrderStateMachine stateMachine = new WorkOrderStateMachine();

    public void injectNextFailure(IntegrationException.Code code) {
        nextFailure.set(Objects.requireNonNull(code));
    }

    @Override
    public List<WorkOrderView> query(WorkOrderQuery criteria) {
        failIfInjected();
        return workOrders.values().stream()
                .filter(view -> criteria.deviceExternalCode() == null
                        || criteria.deviceExternalCode().equals(view.deviceExternalCode()))
                .filter(view -> criteria.standardStatus() == null || criteria.standardStatus() == view.standardStatus())
                .filter(view -> criteria.commandId() == null || criteria.commandId().equals(view.commandId()))
                .filter(view -> criteria.title() == null || criteria.title().equals(view.title()))
                .filter(view -> criteria.createdFrom() == null || !view.createdAt().isBefore(criteria.createdFrom()))
                .filter(view -> criteria.createdTo() == null || !view.createdAt().isAfter(criteria.createdTo()))
                .sorted(Comparator.comparing(WorkOrderView::externalWorkOrderId))
                .toList();
    }

    @Override
    public WorkOrderView get(String externalWorkOrderId) {
        failIfInjected();
        WorkOrderView view = workOrders.get(externalWorkOrderId);
        if (view == null) throw notFound(externalWorkOrderId);
        return view;
    }

    @Override
    public WorkOrderResult create(CreateWorkOrderRequest request) {
        return commandResults.computeIfAbsent(request.commandId(), ignored -> createNew(request));
    }

    @Override
    public WorkOrderResult accept(TransitionWorkOrderRequest request) {
        return transition(ACCEPT, ACCEPTED, request);
    }

    @Override
    public WorkOrderResult progress(TransitionWorkOrderRequest request) {
        return transition(PROGRESS, IN_PROGRESS, request);
    }

    @Override
    public WorkOrderResult complete(TransitionWorkOrderRequest request) {
        return transition(COMPLETE, COMPLETED, request);
    }

    @Override
    public WorkOrderResult close(TransitionWorkOrderRequest request) {
        return transition(CLOSE, CLOSED, request);
    }

    private WorkOrderResult createNew(CreateWorkOrderRequest request) {
        failIfInjected();
        String externalWorkOrderId = String.format("SIM-%06d", sequence.incrementAndGet());
        LocalDateTime observedAt = LocalDateTime.now();
        String correlationId = nextCorrelationId();
        WorkOrderView view = new WorkOrderView(
                request.sourceSystem(), externalWorkOrderId, request.deviceExternalCode(), request.title(),
                request.description(), request.workType(), request.professional(), request.plannedStart(),
                request.plannedEnd(), request.attachments(), CREATED, CREATED.name(), observedAt,
                request.commandId(), correlationId, observedAt);
        workOrders.put(externalWorkOrderId, view);
        return result(request.commandId(), view);
    }

    private WorkOrderResult transition(WorkOrderCommandType type, StandardWorkOrderStatus targetStatus,
                                       TransitionWorkOrderRequest request) {
        return commandResults.computeIfAbsent(request.commandId(), ignored -> transitionNew(type, targetStatus, request));
    }

    private WorkOrderResult transitionNew(WorkOrderCommandType type, StandardWorkOrderStatus targetStatus,
                                          TransitionWorkOrderRequest request) {
        failIfInjected();
        WorkOrderView updated = workOrders.compute(request.externalWorkOrderId(), (id, current) -> {
            if (current == null) throw notFound(id);
            if (!Objects.equals(current.remoteStatus(), request.expectedRemoteStatus())) {
                throw new IntegrationException(CONFLICT, "Expected remote status " + request.expectedRemoteStatus()
                        + " but observed " + current.remoteStatus());
            }
            try {
                stateMachine.requireTransition(type, current.standardStatus());
            } catch (IllegalStateException error) {
                throw new IntegrationException(CONFLICT, error.getMessage());
            }
            return withStatus(current, targetStatus, request.commandId(), nextCorrelationId());
        });
        return result(request.commandId(), updated);
    }

    private static WorkOrderView withStatus(WorkOrderView current, StandardWorkOrderStatus targetStatus,
                                            String commandId, String correlationId) {
        return new WorkOrderView(
                current.sourceSystem(), current.externalWorkOrderId(), current.deviceExternalCode(), current.title(),
                current.description(), current.workType(), current.professional(), current.plannedStart(),
                current.plannedEnd(), current.attachments(), targetStatus, targetStatus.name(), LocalDateTime.now(),
                commandId, correlationId, current.createdAt());
    }

    private static WorkOrderResult result(String commandId, WorkOrderView view) {
        return new WorkOrderResult(commandId, view.externalWorkOrderId(), view.standardStatus(), view.remoteStatus(),
                view.observedAt(), view.correlationId());
    }

    private String nextCorrelationId() {
        return String.format("SIM-COR-%06d", correlationSequence.incrementAndGet());
    }

    private void failIfInjected() {
        IntegrationException.Code code = nextFailure.getAndSet(null);
        if (code == null) return;
        if (code == IntegrationException.Code.TIMEOUT) throw new IntegrationTimeoutException("Simulated timeout");
        throw new IntegrationException(code, "Simulated failure: " + code);
    }

    private static IntegrationException notFound(String externalId) {
        return new IntegrationException(NOT_FOUND, "Work order not found: " + externalId);
    }
}
