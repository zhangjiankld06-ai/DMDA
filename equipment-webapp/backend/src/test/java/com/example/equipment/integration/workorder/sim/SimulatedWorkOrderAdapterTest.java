package com.example.equipment.integration.workorder.sim;

import com.example.equipment.integration.workorder.IntegrationException;
import com.example.equipment.integration.workorder.IntegrationTimeoutException;
import com.example.equipment.integration.workorder.dto.CreateWorkOrderRequest;
import com.example.equipment.integration.workorder.dto.TransitionWorkOrderRequest;
import com.example.equipment.integration.workorder.dto.WorkOrderQuery;
import com.example.equipment.integration.workorder.dto.WorkOrderResult;
import com.example.equipment.integration.workorder.dto.WorkOrderView;
import com.example.equipment.workorder.model.WorkOrderCommandType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.example.equipment.integration.workorder.IntegrationException.Code.AUTH_EXPIRED;
import static com.example.equipment.integration.workorder.IntegrationException.Code.CONFLICT;
import static com.example.equipment.integration.workorder.IntegrationException.Code.NOT_FOUND;
import static com.example.equipment.integration.workorder.IntegrationException.Code.PERMISSION_DENIED;
import static com.example.equipment.integration.workorder.IntegrationException.Code.RATE_LIMIT;
import static com.example.equipment.integration.workorder.IntegrationException.Code.TIMEOUT;
import static com.example.equipment.integration.workorder.IntegrationException.Code.UNAVAILABLE;
import static com.example.equipment.integration.workorder.IntegrationException.Code.VALIDATION;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.ACCEPTED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.CLOSED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.COMPLETED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.CREATED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.IN_PROGRESS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimulatedWorkOrderAdapterTest {

    private static final LocalDateTime PLANNED_START = LocalDateTime.of(2026, 12, 11, 9, 0);
    private static final LocalDateTime PLANNED_END = LocalDateTime.of(2026, 12, 11, 17, 0);

    private final SimulatedWorkOrderAdapter port = new SimulatedWorkOrderAdapter();

    @Test
    void walksTheWholeFlowAndReturnsTheCurrentRemoteView() {
        WorkOrderResult created = port.create(createRequest("cmd-1"));
        WorkOrderResult accepted = port.accept(transition("cmd-2", created.externalWorkOrderId(), "CREATED"));
        WorkOrderResult running = port.progress(transition("cmd-3", created.externalWorkOrderId(), "ACCEPTED"));
        WorkOrderResult completed = port.complete(transition("cmd-4", created.externalWorkOrderId(), "IN_PROGRESS"));
        WorkOrderResult closed = port.close(transition("cmd-5", created.externalWorkOrderId(), "COMPLETED"));

        assertEquals("SIM-000001", created.externalWorkOrderId());
        assertEquals(CREATED, created.standardStatus());
        assertEquals(ACCEPTED, accepted.standardStatus());
        assertEquals(IN_PROGRESS, running.standardStatus());
        assertEquals(COMPLETED, completed.standardStatus());
        assertEquals(CLOSED, closed.standardStatus());
        assertEquals("CLOSED", closed.remoteStatus());
        assertNotNull(closed.observedAt());
        assertEquals(
                List.of("SIM-COR-000001", "SIM-COR-000002", "SIM-COR-000003",
                        "SIM-COR-000004", "SIM-COR-000005"),
                List.of(created.correlationId(), accepted.correlationId(), running.correlationId(),
                        completed.correlationId(), closed.correlationId()));

        WorkOrderView view = port.get(created.externalWorkOrderId());
        assertEquals("SIMULATED", view.sourceSystem());
        assertEquals("SIM-000001", view.externalWorkOrderId());
        assertEquals("DEV-001", view.deviceExternalCode());
        assertEquals("title-cmd-1", view.title());
        assertEquals("description-cmd-1", view.description());
        assertEquals("INSPECTION", view.workType());
        assertEquals("MECHANICAL", view.professional());
        assertEquals(PLANNED_START, view.plannedStart());
        assertEquals(PLANNED_END, view.plannedEnd());
        assertEquals(List.of("attachment-1"), view.attachments());
        assertEquals(CLOSED, view.standardStatus());
        assertEquals("CLOSED", view.remoteStatus());
        assertEquals(closed.observedAt(), view.observedAt());

        IntegrationException error = assertThrows(IntegrationException.class,
                () -> port.progress(transition("cmd-6", created.externalWorkOrderId(), "CLOSED")));
        assertEquals(CONFLICT, error.code());
    }

    @Test
    void queryFiltersByDeviceAndStandardStatus() {
        WorkOrderResult first = port.create(createRequest("cmd-1", "DEV-A", "first"));
        WorkOrderResult second = port.create(createRequest("cmd-2", "DEV-A", "second"));
        port.create(createRequest("cmd-3", "DEV-B", "third"));
        port.accept(transition("cmd-4", second.externalWorkOrderId(), "CREATED"));

        assertEquals(List.of("SIM-000001", "SIM-000002", "SIM-000003"),
                ids(port.query(new WorkOrderQuery(null, null))));
        assertEquals(List.of("SIM-000001", "SIM-000002"),
                ids(port.query(new WorkOrderQuery("DEV-A", null))));
        assertEquals(List.of("SIM-000002"),
                ids(port.query(new WorkOrderQuery(null, ACCEPTED))));
        assertEquals(List.of("SIM-000002"),
                ids(port.query(new WorkOrderQuery("DEV-A", ACCEPTED))));
        assertEquals(List.of(),
                ids(port.query(new WorkOrderQuery("DEV-B", ACCEPTED))));
        assertEquals("SIM-000001", first.externalWorkOrderId());
    }

    @Test
    void missingWorkOrderReturnsStandardNotFoundErrors() {
        IntegrationException getError = assertThrows(IntegrationException.class,
                () -> port.get("SIM-999999"));
        IntegrationException transitionError = assertThrows(IntegrationException.class,
                () -> port.accept(transition("cmd-1", "SIM-999999", "CREATED")));

        assertEquals(NOT_FOUND, getError.code());
        assertEquals(NOT_FOUND, transitionError.code());
    }

    @Test
    void illegalTransitionReturnsConflictWithoutChangingRemoteState() {
        WorkOrderResult created = port.create(createRequest("cmd-1"));

        IntegrationException error = assertThrows(IntegrationException.class,
                () -> port.complete(transition("cmd-2", created.externalWorkOrderId(), "CREATED")));

        assertEquals(CONFLICT, error.code());
        assertEquals(CREATED, port.get(created.externalWorkOrderId()).standardStatus());
    }

    @Test
    void staleExpectedRemoteStatusReturnsConflictBeforeWriting() {
        WorkOrderResult created = port.create(createRequest("cmd-1"));

        IntegrationException error = assertThrows(IntegrationException.class,
                () -> port.accept(transition("cmd-2", created.externalWorkOrderId(), "ACCEPTED")));

        assertEquals(CONFLICT, error.code());
        assertEquals(CREATED, port.get(created.externalWorkOrderId()).standardStatus());
    }

    @Test
    void repeatedCreateCommandReturnsTheFirstResultWithoutCreatingAgain() {
        WorkOrderResult first = port.create(createRequest("cmd-1", "DEV-A", "first"));

        WorkOrderResult duplicate = port.create(createRequest("cmd-1", "DEV-B", "second"));

        assertEquals(first, duplicate);
        assertEquals(1, port.query(new WorkOrderQuery(null, null)).size());
        WorkOrderView view = port.get(first.externalWorkOrderId());
        assertEquals("DEV-A", view.deviceExternalCode());
        assertEquals("first", view.title());
    }

    @ParameterizedTest
    @EnumSource(value = WorkOrderCommandType.class, names = {"ACCEPT", "PROGRESS", "COMPLETE", "CLOSE"})
    void replayedTransitionReturnsTheFirstResultWithoutChangingStateOrObservedAt(WorkOrderCommandType type) {
        String externalId = prepareFor(type);
        TransitionWorkOrderRequest request = transition(
                "cmd-replay", externalId, port.get(externalId).remoteStatus());

        WorkOrderResult first = execute(type, request);
        WorkOrderView afterFirst = port.get(externalId);
        WorkOrderResult replayed = execute(type, request);

        assertEquals(first, replayed);
        assertEquals(afterFirst, port.get(externalId));
    }

    @ParameterizedTest
    @EnumSource(value = WorkOrderCommandType.class, names = {"ACCEPT", "PROGRESS", "COMPLETE", "CLOSE"})
    void concurrentTransitionReplaysExecuteOnlyOnce(WorkOrderCommandType type) throws Exception {
        String externalId = prepareFor(type);
        TransitionWorkOrderRequest request = transition(
                "cmd-concurrent", externalId, port.get(externalId).remoteStatus());

        List<WorkOrderResult> results = runConcurrently(Collections.nCopies(
                16, (Callable<WorkOrderResult>) () -> execute(type, request)));

        assertEquals(1, results.stream().distinct().count());
        WorkOrderView current = port.get(externalId);
        assertEquals(results.get(0).standardStatus(), current.standardStatus());
        assertEquals(results.get(0).observedAt(), current.observedAt());
    }

    @Test
    void commandIdIsGloballyIdempotentAcrossDifferentWriteOperations() {
        WorkOrderResult created = port.create(createRequest("cmd-shared"));
        WorkOrderView afterCreate = port.get(created.externalWorkOrderId());

        WorkOrderResult replayed = port.accept(transition(
                "cmd-shared", created.externalWorkOrderId(), "CREATED"));

        assertEquals(created, replayed);
        assertEquals(afterCreate, port.get(created.externalWorkOrderId()));
    }

    @Test
    void concurrentCreateWithTheSameCommandCreatesOnlyOneWorkOrder() throws Exception {
        List<CreateWorkOrderRequest> requests = IntStream.range(0, 16)
                .mapToObj(index -> createRequest("cmd-shared"))
                .toList();

        List<WorkOrderResult> results = createConcurrently(requests);

        assertEquals(1, results.stream().distinct().count());
        assertEquals("SIM-000001", results.get(0).externalWorkOrderId());
        assertEquals(1, port.query(new WorkOrderQuery(null, null)).size());
    }

    @Test
    void concurrentDistinctCreateCommandsReceiveUniqueSequentialIds() throws Exception {
        List<CreateWorkOrderRequest> requests = IntStream.rangeClosed(1, 16)
                .mapToObj(index -> createRequest("cmd-" + index))
                .toList();

        List<WorkOrderResult> results = createConcurrently(requests);

        Set<String> expectedIds = IntStream.rangeClosed(1, 16)
                .mapToObj(index -> String.format("SIM-%06d", index))
                .collect(Collectors.toSet());
        Set<String> actualIds = results.stream()
                .map(WorkOrderResult::externalWorkOrderId)
                .collect(Collectors.toSet());
        assertEquals(expectedIds, actualIds);
        assertEquals(16, port.query(new WorkOrderQuery(null, null)).size());
    }

    @Test
    void exposesEveryStandardIntegrationErrorCode() {
        assertEquals(
                List.of(AUTH_EXPIRED, PERMISSION_DENIED, VALIDATION, RATE_LIMIT,
                        NOT_FOUND, CONFLICT, TIMEOUT, UNAVAILABLE),
                List.of(IntegrationException.Code.values()));
    }

    @ParameterizedTest
    @EnumSource(value = IntegrationException.Code.class,
            names = {"AUTH_EXPIRED", "PERMISSION_DENIED", "RATE_LIMIT"})
    void injectedBusinessFailuresUseTheirStandardCodeAndOnlyFireOnce(IntegrationException.Code expectedCode) {
        CreateWorkOrderRequest request = createRequest("cmd-" + expectedCode);
        port.injectNextFailure(expectedCode);

        IntegrationException error = assertThrows(IntegrationException.class, () -> port.create(request));

        assertEquals(expectedCode, error.code());
        assertEquals(List.of(), port.query(new WorkOrderQuery(null, null)));
        WorkOrderResult created = port.create(request);
        assertEquals("SIM-000001", created.externalWorkOrderId());
        assertEquals(1, port.query(new WorkOrderQuery(null, null)).size());
    }

    @Test
    void injectedTimeoutUsesDedicatedExceptionAndOnlyFiresOnce() {
        CreateWorkOrderRequest request = createRequest("cmd-timeout");
        port.injectNextFailure(TIMEOUT);

        IntegrationTimeoutException error = assertThrows(
                IntegrationTimeoutException.class, () -> port.create(request));

        assertEquals(TIMEOUT, error.code());
        assertEquals(List.of(), port.query(new WorkOrderQuery(null, null)));
        WorkOrderResult created = port.create(request);
        assertEquals("SIM-000001", created.externalWorkOrderId());
    }

    @Test
    void timeoutExceptionUsesTheStandardTimeoutCode() {
        IntegrationTimeoutException error = new IntegrationTimeoutException("simulated timeout");

        assertEquals(TIMEOUT, error.code());
        assertEquals("simulated timeout", error.getMessage());
    }

    private String prepareFor(WorkOrderCommandType type) {
        String externalId = port.create(createRequest("setup-create")).externalWorkOrderId();
        switch (type) {
            case ACCEPT -> {
            }
            case PROGRESS -> port.accept(transition("setup-accept", externalId, "CREATED"));
            case COMPLETE -> {
                port.accept(transition("setup-accept", externalId, "CREATED"));
                port.progress(transition("setup-progress", externalId, "ACCEPTED"));
            }
            case CLOSE -> {
                port.accept(transition("setup-accept", externalId, "CREATED"));
                port.progress(transition("setup-progress", externalId, "ACCEPTED"));
                port.complete(transition("setup-complete", externalId, "IN_PROGRESS"));
            }
            default -> throw new IllegalArgumentException("Not a transition type: " + type);
        }
        return externalId;
    }

    private WorkOrderResult execute(WorkOrderCommandType type, TransitionWorkOrderRequest request) {
        return switch (type) {
            case ACCEPT -> port.accept(request);
            case PROGRESS -> port.progress(request);
            case COMPLETE -> port.complete(request);
            case CLOSE -> port.close(request);
            default -> throw new IllegalArgumentException("Not a transition type: " + type);
        };
    }

    private List<WorkOrderResult> createConcurrently(List<CreateWorkOrderRequest> requests) throws Exception {
        List<Callable<WorkOrderResult>> tasks = requests.stream()
                .<Callable<WorkOrderResult>>map(request -> () -> port.create(request))
                .toList();
        return runConcurrently(tasks);
    }

    private List<WorkOrderResult> runConcurrently(List<Callable<WorkOrderResult>> tasks) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<WorkOrderResult>> futures = new ArrayList<>();
            for (Callable<WorkOrderResult> task : tasks) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(10, SECONDS));
                    return task.call();
                }));
            }
            assertTrue(ready.await(10, SECONDS));
            start.countDown();

            List<WorkOrderResult> results = new ArrayList<>();
            for (Future<WorkOrderResult> future : futures) {
                results.add(future.get(10, SECONDS));
            }
            return results;
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, SECONDS));
        }
    }

    private static List<String> ids(List<WorkOrderView> views) {
        return views.stream().map(WorkOrderView::externalWorkOrderId).toList();
    }

    private static CreateWorkOrderRequest createRequest(String commandId) {
        return createRequest(commandId, "DEV-001", "title-" + commandId);
    }

    private static CreateWorkOrderRequest createRequest(String commandId, String deviceCode, String title) {
        return new CreateWorkOrderRequest(
                commandId,
                "SIMULATED",
                deviceCode,
                title,
                "description-" + commandId,
                "INSPECTION",
                "MECHANICAL",
                PLANNED_START,
                PLANNED_END,
                List.of("attachment-1"));
    }

    private static TransitionWorkOrderRequest transition(
            String commandId, String externalWorkOrderId, String expectedRemoteStatus) {
        return new TransitionWorkOrderRequest(
                commandId, externalWorkOrderId, expectedRemoteStatus, Map.of("note", commandId));
    }
}
