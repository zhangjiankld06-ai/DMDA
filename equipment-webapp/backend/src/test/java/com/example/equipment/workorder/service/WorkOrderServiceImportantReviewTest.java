package com.example.equipment.workorder.service;

import com.example.equipment.attachment.repository.AttachmentRepository;
import com.example.equipment.integration.workorder.IntegrationException;
import com.example.equipment.integration.workorder.IntegrationTimeoutException;
import com.example.equipment.integration.workorder.WorkOrderPort;
import com.example.equipment.integration.workorder.dto.CreateWorkOrderRequest;
import com.example.equipment.integration.workorder.dto.TransitionWorkOrderRequest;
import com.example.equipment.integration.workorder.dto.WorkOrderQuery;
import com.example.equipment.integration.workorder.dto.WorkOrderResult;
import com.example.equipment.integration.workorder.dto.WorkOrderView;
import com.example.equipment.integration.workorder.sim.SimulatedWorkOrderAdapter;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.equipment.EquipmentExternalMapping;
import com.example.equipment.platform.equipment.EquipmentExternalMappingRepository;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.workorder.entity.WorkOrderCommand;
import com.example.equipment.workorder.entity.WorkOrderMirror;
import com.example.equipment.workorder.model.StandardWorkOrderStatus;
import com.example.equipment.workorder.model.WorkOrderCommandType;
import com.example.equipment.workorder.repository.WorkOrderCommandRepository;
import com.example.equipment.workorder.repository.WorkOrderMirrorRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static com.example.equipment.integration.workorder.IntegrationException.Code.CONFLICT;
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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkOrderServiceImportantReviewTest {

    private static final String COMMAND_ID = "cmd-review";
    private static final String EXTERNAL_ID = "WO-REVIEW";
    private static final LocalDateTime START = LocalDateTime.of(2026, 12, 11, 9, 0);
    private static final LocalDateTime END = LocalDateTime.of(2026, 12, 11, 17, 0);
    private static final LocalDateTime TIME = LocalDateTime.of(2026, 12, 11, 16, 0);
    private static final PlatformUser EXPERT = new PlatformUser(
            "expert-01", "设备专家", Set.of("EXPERT"), Set.of(41L));
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private final WorkOrderPort port = mock(WorkOrderPort.class);
    private final WorkOrderCommandRepository commandRepo = mock(WorkOrderCommandRepository.class);
    private final WorkOrderMirrorRepository mirrorRepo = mock(WorkOrderMirrorRepository.class);
    private final EquipmentExternalMappingRepository mappingRepo = mock(EquipmentExternalMappingRepository.class);
    private final AttachmentRepository attachmentRepo = mock(AttachmentRepository.class);
    private final PlatformAccessService accessService = mock(PlatformAccessService.class);
    private final PlatformAuditService auditService = mock(PlatformAuditService.class);
    private final WorkOrderResultRecorder recorder = mock(WorkOrderResultRecorder.class);
    private WorkOrderService service;

    @BeforeEach
    void setUp() {
        service = service(false);
        when(accessService.requireAuthenticated()).thenReturn(EXPERT);
        when(mappingRepo.findBySourceSystemAndExternalEquipmentCodeAndEnabledTrue("SIMULATED", "DEV-001"))
                .thenReturn(Optional.of(mapping(41L, "DEV-001")));
        when(mappingRepo.findBySourceSystemAndEnabledTrue("SIMULATED"))
                .thenReturn(List.of(mapping(41L, "DEV-001")));
        when(attachmentRepo.existsById(1L)).thenReturn(true);
        WorkOrderMirror accessMirror = new WorkOrderMirror();
        accessMirror.setDeviceExternalCode("DEV-001");
        when(mirrorRepo.findBySourceSystemAndExternalWorkOrderId("SIMULATED", EXTERNAL_ID))
                .thenReturn(Optional.of(accessMirror));
        when(recorder.createExecuting(any())).thenAnswer(invocation -> {
            WorkOrderCommand command = invocation.getArgument(0);
            command.setId(1L);
            return command;
        });
        when(recorder.recordSuccess(anyString(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(1));
    }

    @Test
    void preWriteReadFailureIsFailedEvenWhenItIsATimeout() {
        IntegrationTimeoutException timeout = new IntegrationTimeoutException("pre-write read timeout");
        when(port.get(EXTERNAL_ID)).thenThrow(timeout);

        IntegrationTimeoutException thrown = assertThrows(IntegrationTimeoutException.class,
                () -> service.transition(ACCEPT, transitionArgs(ACCEPT, COMMAND_ID)));

        assertSame(timeout, thrown);
        verify(recorder).record(COMMAND_ID, "FAILED", "TIMEOUT", "pre-write read timeout");
        verify(recorder, never()).recordPostWriteUnknown(anyString(), any(), anyString(), anyString());
        verify(port, never()).accept(any());
    }

    @Test
    void createReadBackFailureIsUnknownAndPreservesTheExternalId() {
        WorkOrderResult written = result(COMMAND_ID, CREATED, TIME, "COR-WRITE");
        IllegalStateException readFailure = new IllegalStateException("read-back unavailable");
        when(port.create(any())).thenReturn(written);
        when(port.get(EXTERNAL_ID)).thenThrow(readFailure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> service.create(createArgs()));

        assertSame(readFailure, thrown);
        verify(recorder).recordPostWriteUnknown(COMMAND_ID, written, "UNAVAILABLE", "read-back unavailable");
        verify(recorder, never()).record(anyString(), anyString(), anyString(), anyString());
        verify(recorder, never()).recordSuccess(anyString(), any(), any());
        verify(port, times(1)).create(any());
    }

    @Test
    void wrongTransitionReadBackBecomesUnknownThenRecoveryStoresAnImmutableReplaySnapshot() {
        AtomicReference<WorkOrderCommand> stored = new AtomicReference<>();
        when(commandRepo.findByCommandId(COMMAND_ID)).thenAnswer(invocation -> Optional.ofNullable(stored.get()));
        doAnswer(invocation -> {
            WorkOrderCommand command = invocation.getArgument(0);
            command.setId(1L);
            stored.set(command);
            return command;
        }).when(recorder).createExecuting(any());
        when(recorder.lock(1L)).thenAnswer(invocation -> stored.get());
        WorkOrderResult written = result(COMMAND_ID, ACCEPTED, TIME.minusMinutes(1), "COR-ACCEPT");
        when(port.accept(any())).thenReturn(written);
        when(port.get(EXTERNAL_ID)).thenReturn(
                view(CREATED, TIME.minusMinutes(2), "COR-OLD"),
                view(CREATED, TIME, "COR-BAD"),
                view(ACCEPTED, TIME.plusMinutes(1), "COR-ACCEPT"));
        doAnswer(invocation -> {
            stored.get().setStatus("UNKNOWN");
            stored.get().setExternalWorkOrderId(EXTERNAL_ID);
            return null;
        }).when(recorder).recordPostWriteUnknown(anyString(), any(), anyString(), anyString());
        doAnswer(invocation -> {
            WorkOrderResult result = invocation.getArgument(1);
            stored.get().setStatus("SUCCEEDED");
            stored.get().setResultJson(json(result));
            return result;
        }).when(recorder).recordSuccess(anyString(), any(), any());
        doAnswer(invocation -> {
            stored.get().setWriteAttempted(true);
            return null;
        }).when(recorder).markWriteAttempted(COMMAND_ID);

        IntegrationException conflict = assertThrows(IntegrationException.class,
                () -> service.transition(ACCEPT, transitionArgs(ACCEPT, COMMAND_ID)));
        Optional<WorkOrderResult> recovered = service.recover(COMMAND_ID);
        stored.get().setRemoteStatusAfter("REMOTE_MUTATED_LATER");
        WorkOrderResult replayed = service.transition(ACCEPT, transitionArgs(ACCEPT, COMMAND_ID));

        assertEquals(CONFLICT, conflict.code());
        assertTrue(recovered.isPresent());
        WorkOrderResult expected = new WorkOrderResult(
                COMMAND_ID, EXTERNAL_ID, ACCEPTED, "REMOTE_ACCEPTED", TIME.plusMinutes(1), "COR-ACCEPT");
        assertEquals(expected, recovered.orElseThrow());
        assertEquals(expected, replayed);
        assertEquals(json(expected), stored.get().getResultJson());
        verify(port, times(1)).accept(any());
        verify(port, times(3)).get(EXTERNAL_ID);
        verify(recorder, never()).record(eq(COMMAND_ID), eq("FAILED"), anyString(), anyString());
    }

    @Test
    void recoveryWithoutExternalIdUsesCommandDeviceTitleAndTimeForAUniqueMatch() {
        WorkOrderCommand unknown = command(CREATE, "UNKNOWN", null);
        unknown.setCreatedAt(TIME);
        unknown.setPayloadJson(json(createArgs()));
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(unknown));
        when(recorder.lock(1L)).thenReturn(unknown);
        WorkOrderView remote = view(CREATED, TIME.plusSeconds(30), "COR-REMOTE");
        when(port.query(any())).thenReturn(List.of(remote));

        Optional<WorkOrderResult> recovered = service.recover(COMMAND_ID);

        assertTrue(recovered.isPresent());
        assertEquals(EXTERNAL_ID, recovered.orElseThrow().externalWorkOrderId());
        assertEquals("COR-REMOTE", recovered.orElseThrow().correlationId());
        ArgumentCaptor<WorkOrderQuery> query = ArgumentCaptor.forClass(WorkOrderQuery.class);
        verify(port).query(query.capture());
        assertEquals(COMMAND_ID, query.getValue().commandId());
        assertEquals("DEV-001", query.getValue().deviceExternalCode());
        assertEquals("泵检维修", query.getValue().title());
        assertNotNull(query.getValue().createdFrom());
        assertNotNull(query.getValue().createdTo());
        verify(recorder).recordSuccess(eq(COMMAND_ID), any(), eq(remote));
        verify(port, never()).create(any());
    }

    @Test
    void recoveryWithoutAUniqueMatchStaysUnknownAndNeverCreates() {
        WorkOrderCommand unknown = command(CREATE, "UNKNOWN", null);
        unknown.setCreatedAt(TIME);
        unknown.setPayloadJson(json(createArgs()));
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(unknown));
        when(recorder.lock(1L)).thenReturn(unknown);
        when(port.query(any())).thenReturn(List.of());

        assertTrue(service.recover(COMMAND_ID).isEmpty());
        when(port.query(any())).thenReturn(List.of(
                view(CREATED, TIME, "COR-A"), view(CREATED, TIME, "COR-B")));
        assertTrue(service.recover(COMMAND_ID).isEmpty());

        assertEquals("UNKNOWN", unknown.getStatus());
        verify(recorder, never()).recordSuccess(anyString(), any(), any());
        verify(recorder, never()).record(anyString(), anyString(), anyString(), anyString());
        verify(port, never()).create(any());
    }

    @Test
    void recoverUnresolvedExplicitlyScansExecutingAndUnknown() {
        WorkOrderCommand executing = command(CREATE, "EXECUTING", EXTERNAL_ID);
        WorkOrderCommand unknown = command(CREATE, "UNKNOWN", "WO-2");
        unknown.setId(2L);
        unknown.setCommandId("cmd-2");
        when(commandRepo.findByStatusInOrderByCreatedAtAsc(anyCollection()))
                .thenReturn(List.of(executing, unknown));
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(executing));
        when(commandRepo.findByCommandId("cmd-2")).thenReturn(Optional.of(unknown));
        when(recorder.lock(1L)).thenReturn(executing);
        when(recorder.lock(2L)).thenReturn(unknown);
        when(port.get(EXTERNAL_ID)).thenReturn(view(CREATED, TIME, "COR-1"));
        WorkOrderView second = new WorkOrderView("SIMULATED", "WO-2", "DEV-001", "second", "description",
                "INSPECTION", "MECHANICAL", START, END, List.of("1"), CREATED, "REMOTE_CREATED",
                TIME, "cmd-2", "COR-2", TIME);
        when(port.get("WO-2")).thenReturn(second);

        List<WorkOrderResult> recovered = service.recoverUnresolved();
        service.recoverOnStartup();

        assertEquals(2, recovered.size());
        ArgumentCaptor<Collection<String>> statuses = ArgumentCaptor.forClass(Collection.class);
        verify(commandRepo).findByStatusInOrderByCreatedAtAsc(statuses.capture());
        assertEquals(Set.of("EXECUTING", "UNKNOWN"), Set.copyOf(statuses.getValue()));
        verify(recorder).recordSuccess(eq(COMMAND_ID), any(), any());
        verify(recorder).recordSuccess(eq("cmd-2"), any(), eq(second));
    }

    @Test
    void applicationReadyRecoveryCanBeEnabledButIsOffInTheDefaultFixture() {
        service.recoverOnStartup();
        verify(commandRepo, never()).findByStatusInOrderByCreatedAtAsc(anyCollection());

        WorkOrderService enabled = service(true);
        when(commandRepo.findByStatusInOrderByCreatedAtAsc(anyCollection())).thenReturn(List.of());
        enabled.recoverOnStartup();
        verify(commandRepo).findByStatusInOrderByCreatedAtAsc(anyCollection());
    }

    @Test
    void replayAuthorizesTheFirstPayloadInsteadOfTheReplacementDevice() {
        WorkOrderCommand successful = command(CREATE, "SUCCEEDED", EXTERNAL_ID);
        successful.setPayloadJson(json(createArgs()));
        WorkOrderResult first = result(COMMAND_ID, CREATED, TIME, "COR-FIRST");
        successful.setResultJson(json(first));
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(successful));
        Map<String, Object> replacement = createArgs();
        replacement.put("deviceExternalCode", "DEV-002");

        WorkOrderResult replayed = service.create(replacement);

        assertEquals(first, replayed);
        verify(accessService).requirePermission("WORK_ORDER_CREATE");
        verify(mappingRepo).findBySourceSystemAndExternalEquipmentCodeAndEnabledTrue("SIMULATED", "DEV-001");
        verify(mappingRepo, never()).findBySourceSystemAndExternalEquipmentCodeAndEnabledTrue("SIMULATED", "DEV-002");
        verify(accessService).requireEquipmentRead(41L);
        verifyNoInteractions(port);
    }

    @Test
    void nonAdminQueryConstrainsAllowedDevicesAndRejectsCrossDeviceBeforeRemoteAccess() {
        ResponseStatusException denied = assertThrows(ResponseStatusException.class,
                () -> service.query(Map.of("deviceExternalCode", "DEV-002")));
        assertEquals(HttpStatus.FORBIDDEN, denied.getStatusCode());
        verifyNoInteractions(port);

        when(port.query(any())).thenReturn(List.of(view(CREATED, TIME, "COR-1")));
        assertEquals(1, service.query(Map.of()).size());
        ArgumentCaptor<WorkOrderQuery> query = ArgumentCaptor.forClass(WorkOrderQuery.class);
        verify(port).query(query.capture());
        assertEquals("DEV-001", query.getValue().deviceExternalCode());
    }

    @ParameterizedTest
    @EnumSource(value = WorkOrderCommandType.class, names = {"ACCEPT", "PROGRESS", "COMPLETE", "CLOSE"})
    void transitionRejectsUnknownNestedParameters(WorkOrderCommandType type) {
        Map<String, Object> args = transitionArgs(type, COMMAND_ID);
        args.put("parameters", Map.of("note", "not-whitelisted"));

        assertThrows(IllegalArgumentException.class, () -> service.transition(type, args));

        verifyNoInteractions(port, recorder);
    }

    @ParameterizedTest
    @MethodSource("validTransitionParameters")
    void transitionAcceptsOnlyTheDocumentedNestedFields(WorkOrderCommandType type, Map<String, Object> parameters) {
        StandardWorkOrderStatus before = beforeStatus(type);
        StandardWorkOrderStatus after = targetStatus(type);
        when(port.get(EXTERNAL_ID)).thenReturn(
                view(before, TIME, "COR-BEFORE"), view(after, TIME.plusMinutes(1), "COR-AFTER"));
        WorkOrderResult written = result(COMMAND_ID, after, TIME, "COR-AFTER");
        stubWrite(type, written);
        Map<String, Object> args = transitionArgs(type, COMMAND_ID);
        args.put("parameters", parameters);

        WorkOrderResult result = service.transition(type, args);

        assertEquals(after, result.standardStatus());
        assertEquals(parameters, capturedWrite(type).parameters());
    }

    @Test
    void sensitiveKeysAreRejectedAtAnyDepth() {
        Map<String, Object> args = transitionArgs(ACCEPT, COMMAND_ID);
        args.put("parameters", Map.of("assignee", Map.of("nestedAuthorization", "secret")));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.transition(ACCEPT, args));

        assertTrue(error.getMessage().contains("nestedAuthorization"));
        verifyNoInteractions(port, recorder);
    }

    @Test
    void attachmentsMustExistAndCallerCannotOverrideSourceSystem() {
        Map<String, Object> missingAttachment = createArgs();
        missingAttachment.put("attachments", List.of("2"));
        assertThrows(IllegalArgumentException.class, () -> service.create(missingAttachment));

        Map<String, Object> overriddenSource = createArgs();
        overriddenSource.put("sourceSystem", "OTHER");
        assertThrows(IllegalArgumentException.class, () -> service.create(overriddenSource));

        verifyNoInteractions(port, recorder);
    }

    @Test
    void createUsesTheServerConfiguredSourceSystemAndValidatesAttachments() {
        when(port.create(any())).thenReturn(result(COMMAND_ID, CREATED, TIME, "COR-1"));
        when(port.get(EXTERNAL_ID)).thenReturn(view(CREATED, TIME.plusMinutes(1), "COR-1"));

        service.create(createArgs());

        ArgumentCaptor<CreateWorkOrderRequest> request = ArgumentCaptor.forClass(CreateWorkOrderRequest.class);
        verify(port).create(request.capture());
        assertEquals("SIMULATED", request.getValue().sourceSystem());
        assertEquals(List.of("1"), request.getValue().attachments());
        verify(attachmentRepo).existsById(1L);
    }

    @Test
    void failureAuditRecursivelyRedactsSensitiveValuesAndIncludesErrorCode() {
        Map<String, Object> args = createArgs();
        args.put("metadata", new LinkedHashMap<>(Map.of(
                "token", "raw-secret", "nested", Map.of("password", "raw-password"))));

        assertThrows(IllegalArgumentException.class, () -> service.create(args));

        ArgumentCaptor<Object> after = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<String> error = ArgumentCaptor.forClass(String.class);
        verify(auditService).auditFailure(eq("workorder"), eq("work_order.create"), eq("work_order"),
                eq(COMMAND_ID), isNull(), after.capture(), error.capture());
        assertNotSame(args, after.getValue());
        String audited = json(after.getValue());
        assertFalse(audited.contains("raw-secret"));
        assertFalse(audited.contains("raw-password"));
        assertTrue(audited.contains("[REDACTED]"));
        assertTrue(error.getValue().startsWith("VALIDATION:"));
    }

    @Test
    void postWriteUnknownRecorderPreservesExternalIdAndCorrelation() {
        WorkOrderCommand command = command(CREATE, "EXECUTING", null);
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(command));
        when(commandRepo.findByIdForUpdate(1L)).thenReturn(Optional.of(command));
        WorkOrderResultRecorder realRecorder = new WorkOrderResultRecorder(
                commandRepo, mirrorRepo, auditService, JSON);
        WorkOrderResult written = result(COMMAND_ID, CREATED, TIME, "COR-WRITE");

        realRecorder.recordPostWriteUnknown(COMMAND_ID, written, "UNAVAILABLE", "read failed");

        assertEquals("UNKNOWN", command.getStatus());
        assertEquals(EXTERNAL_ID, command.getExternalWorkOrderId());
        assertEquals("COR-WRITE", command.getCorrelationId());
        verify(auditService).auditFailure(anyString(), anyString(), anyString(), anyString(),
                any(), any(), eq("UNAVAILABLE: read failed"));
    }

    @Test
    void staleRemoteSnapshotCannotOverwriteANewerMirror() {
        WorkOrderMirror existing = mirror(TIME.plusMinutes(5));
        when(mirrorRepo.findBySourceSystemAndExternalWorkOrderIdForUpdate("SIMULATED", EXTERNAL_ID))
                .thenReturn(Optional.of(existing));
        WorkOrderResultRecorder realRecorder = new WorkOrderResultRecorder(
                commandRepo, mirrorRepo, auditService, JSON);

        realRecorder.synchronize(view(CREATED, TIME, "COR-OLD"));

        assertEquals(COMPLETED, existing.getStandardStatus());
        assertEquals("REMOTE_COMPLETED", existing.getRemoteStatus());
        verify(mirrorRepo, never()).save(any());
    }

    @Test
    void concurrentFirstSynchronizationInsertsOnlyOneMirrorInTheSameJvm() throws Exception {
        AtomicReference<WorkOrderMirror> stored = new AtomicReference<>();
        when(mirrorRepo.findBySourceSystemAndExternalWorkOrderId(anyString(), anyString()))
                .thenAnswer(invocation -> Optional.ofNullable(stored.get()));
        when(mirrorRepo.findBySourceSystemAndExternalWorkOrderIdForUpdate(anyString(), anyString()))
                .thenAnswer(invocation -> Optional.ofNullable(stored.get()));
        when(mirrorRepo.save(any())).thenAnswer(invocation -> {
            WorkOrderMirror mirror = invocation.getArgument(0);
            if (mirror.getId() == null) mirror.setId(1L);
            stored.set(mirror);
            return mirror;
        });
        WorkOrderResultRecorder realRecorder = new WorkOrderResultRecorder(
                commandRepo, mirrorRepo, auditService, JSON);
        WorkOrderView remote = view(CREATED, TIME, "COR-1");
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Callable<Void>> tasks = List.of(
                    synchronizationTask(realRecorder, remote, ready, start),
                    synchronizationTask(realRecorder, remote, ready, start));
            List<Future<Void>> futures = new ArrayList<>();
            for (Callable<Void> task : tasks) futures.add(executor.submit(task));
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            for (Future<Void> future : futures) future.get(10, TimeUnit.SECONDS);
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }

        assertNotNull(stored.get());
        verify(mirrorRepo, times(1)).save(any());
    }

    @Test
    void simulatedDataRetainsRecoveryCommandAndCorrelationInformation() {
        SimulatedWorkOrderAdapter simulated = new SimulatedWorkOrderAdapter();
        CreateWorkOrderRequest request = new CreateWorkOrderRequest(
                COMMAND_ID, "SIMULATED", "DEV-001", "title", "description", "INSPECTION", "MECHANICAL",
                START, END, List.of("1"));

        WorkOrderResult created = simulated.create(request);
        WorkOrderView view = simulated.get(created.externalWorkOrderId());
        List<WorkOrderView> matched = simulated.query(new WorkOrderQuery(
                "DEV-001", CREATED, COMMAND_ID, "title", null, null));

        assertEquals(COMMAND_ID, view.commandId());
        assertEquals(created.correlationId(), view.correlationId());
        assertEquals(created.observedAt(), view.createdAt());
        assertEquals(List.of(view), matched);
    }

    private WorkOrderService service(boolean recoveryEnabled) {
        return new WorkOrderService(port, commandRepo, mirrorRepo, mappingRepo, attachmentRepo,
                accessService, auditService, recorder, JSON, "SIMULATED", recoveryEnabled);
    }

    private Callable<Void> synchronizationTask(WorkOrderResultRecorder recorder, WorkOrderView remote,
                                                CountDownLatch ready, CountDownLatch start) {
        return () -> {
            ready.countDown();
            assertTrue(start.await(10, TimeUnit.SECONDS));
            recorder.synchronize(remote);
            return null;
        };
    }

    private void stubWrite(WorkOrderCommandType type, WorkOrderResult result) {
        switch (type) {
            case ACCEPT -> when(port.accept(any())).thenReturn(result);
            case PROGRESS -> when(port.progress(any())).thenReturn(result);
            case COMPLETE -> when(port.complete(any())).thenReturn(result);
            case CLOSE -> when(port.close(any())).thenReturn(result);
            case CREATE -> throw new IllegalArgumentException("not a transition");
        }
    }

    private TransitionWorkOrderRequest capturedWrite(WorkOrderCommandType type) {
        ArgumentCaptor<TransitionWorkOrderRequest> request = ArgumentCaptor.forClass(TransitionWorkOrderRequest.class);
        switch (type) {
            case ACCEPT -> verify(port).accept(request.capture());
            case PROGRESS -> verify(port).progress(request.capture());
            case COMPLETE -> verify(port).complete(request.capture());
            case CLOSE -> verify(port).close(request.capture());
            case CREATE -> throw new IllegalArgumentException("not a transition");
        }
        return request.getValue();
    }

    private static Stream<Arguments> validTransitionParameters() {
        return Stream.of(
                Arguments.of(ACCEPT, Map.of("assignee", "user-2", "comment", "accept")),
                Arguments.of(PROGRESS, Map.of("feedback", "working", "progressPercent", 50, "hours", 1.5)),
                Arguments.of(COMPLETE, Map.of("result", "done", "actualFinish", END.toString(),
                        "acceptanceComment", "ok")),
                Arguments.of(CLOSE, Map.of("closeComment", "closed")));
    }

    private static StandardWorkOrderStatus beforeStatus(WorkOrderCommandType type) {
        return switch (type) {
            case ACCEPT -> CREATED;
            case PROGRESS -> ACCEPTED;
            case COMPLETE -> IN_PROGRESS;
            case CLOSE -> COMPLETED;
            case CREATE -> throw new IllegalArgumentException("not a transition");
        };
    }

    private static StandardWorkOrderStatus targetStatus(WorkOrderCommandType type) {
        return switch (type) {
            case ACCEPT -> ACCEPTED;
            case PROGRESS -> IN_PROGRESS;
            case COMPLETE -> COMPLETED;
            case CLOSE -> CLOSED;
            case CREATE -> throw new IllegalArgumentException("not a transition");
        };
    }

    private static Map<String, Object> createArgs() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("commandId", COMMAND_ID);
        args.put("deviceExternalCode", "DEV-001");
        args.put("title", "泵检维修");
        args.put("description", "检查密封");
        args.put("workType", "INSPECTION");
        args.put("professional", "MECHANICAL");
        args.put("plannedStart", START.toString());
        args.put("plannedEnd", END.toString());
        args.put("attachments", List.of("1"));
        return args;
    }

    private static Map<String, Object> transitionArgs(WorkOrderCommandType type, String commandId) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("commandId", commandId);
        args.put("externalWorkOrderId", EXTERNAL_ID);
        args.put("expectedRemoteStatus", "REMOTE_" + beforeStatus(type));
        args.put("parameters", Map.of());
        return args;
    }

    private static WorkOrderResult result(String commandId, StandardWorkOrderStatus status,
                                          LocalDateTime observedAt, String correlationId) {
        return new WorkOrderResult(commandId, EXTERNAL_ID, status, "REMOTE_" + status, observedAt, correlationId);
    }

    private static WorkOrderView view(StandardWorkOrderStatus status, LocalDateTime observedAt, String correlationId) {
        return new WorkOrderView("SIMULATED", EXTERNAL_ID, "DEV-001", "泵检维修", "检查密封",
                "INSPECTION", "MECHANICAL", START, END, List.of("1"), status, "REMOTE_" + status,
                observedAt, COMMAND_ID, correlationId, observedAt);
    }

    private static WorkOrderCommand command(WorkOrderCommandType type, String status, String externalId) {
        WorkOrderCommand command = new WorkOrderCommand();
        command.setId(1L);
        command.setCommandId(COMMAND_ID);
        command.setType(type);
        command.setOperatorId(EXPERT.userId());
        command.setExternalWorkOrderId(externalId);
        command.setPayloadJson(json(type == CREATE ? createArgs() : transitionArgs(type, COMMAND_ID)));
        command.setStatus(status);
        command.setWriteAttempted(true);
        return command;
    }

    private static EquipmentExternalMapping mapping(Long equipmentId, String code) {
        EquipmentExternalMapping mapping = new EquipmentExternalMapping();
        mapping.setEquipmentId(equipmentId);
        mapping.setSourceSystem("SIMULATED");
        mapping.setExternalEquipmentCode(code);
        mapping.setEnabled(true);
        return mapping;
    }

    private static WorkOrderMirror mirror(LocalDateTime lastSyncedAt) {
        WorkOrderMirror mirror = new WorkOrderMirror();
        mirror.setId(1L);
        mirror.setSourceSystem("SIMULATED");
        mirror.setExternalWorkOrderId(EXTERNAL_ID);
        mirror.setStandardStatus(COMPLETED);
        mirror.setRemoteStatus("REMOTE_COMPLETED");
        mirror.setLastSyncedAt(lastSyncedAt);
        mirror.setVersion(3L);
        return mirror;
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }
}
