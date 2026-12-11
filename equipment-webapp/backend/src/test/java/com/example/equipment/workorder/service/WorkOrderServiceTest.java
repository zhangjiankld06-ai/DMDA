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
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.example.equipment.integration.workorder.IntegrationException.Code.CONFLICT;
import static com.example.equipment.integration.workorder.IntegrationException.Code.RATE_LIMIT;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkOrderServiceTest {

    private static final String COMMAND_ID = "cmd-1";
    private static final String EXTERNAL_ID = "WO-1";
    private static final LocalDateTime PLANNED_START = LocalDateTime.of(2026, 12, 11, 9, 0);
    private static final LocalDateTime PLANNED_END = LocalDateTime.of(2026, 12, 11, 17, 0);
    private static final LocalDateTime OBSERVED_AT = LocalDateTime.of(2026, 12, 11, 16, 0);
    private static final PlatformUser USER = new PlatformUser(
            "expert-01", "设备专家", Set.of("EXPERT"), Set.of(41L));

    private final WorkOrderPort port = mock(WorkOrderPort.class);
    private final WorkOrderCommandRepository commandRepo = mock(WorkOrderCommandRepository.class);
    private final WorkOrderMirrorRepository mirrorRepo = mock(WorkOrderMirrorRepository.class);
    private final EquipmentExternalMappingRepository mappingRepo = mock(EquipmentExternalMappingRepository.class);
    private final AttachmentRepository attachmentRepo = mock(AttachmentRepository.class);
    private final PlatformAccessService accessService = mock(PlatformAccessService.class);
    private final PlatformAuditService auditService = mock(PlatformAuditService.class);
    private final WorkOrderResultRecorder resultRecorder = mock(WorkOrderResultRecorder.class);
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final WorkOrderService service = new WorkOrderService(
            port, commandRepo, mirrorRepo, mappingRepo, attachmentRepo, accessService, auditService,
            resultRecorder, objectMapper, "SIMULATED", false);

    @BeforeEach
    void setUp() {
        when(accessService.requireAuthenticated()).thenReturn(USER);
        when(mappingRepo.findBySourceSystemAndExternalEquipmentCodeAndEnabledTrue("SIMULATED", "DEV-001"))
                .thenReturn(Optional.of(mapping()));
        when(mappingRepo.findBySourceSystemAndEnabledTrue("SIMULATED")).thenReturn(List.of(mapping()));
        when(attachmentRepo.existsById(1L)).thenReturn(true);
        WorkOrderMirror replayMirror = new WorkOrderMirror();
        replayMirror.setDeviceExternalCode("DEV-001");
        when(mirrorRepo.findBySourceSystemAndExternalWorkOrderId("SIMULATED", EXTERNAL_ID))
                .thenReturn(Optional.of(replayMirror));
        when(resultRecorder.createExecuting(any(WorkOrderCommand.class))).thenAnswer(invocation -> {
            WorkOrderCommand command = invocation.getArgument(0);
            command.setId(100L);
            return command;
        });
        when(resultRecorder.recordSuccess(anyString(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(1));
    }

    @Test
    void createKeepsOuterCommandIdAndReturnsTheReadBackRemoteState() {
        WorkOrderResult writeResult = result(COMMAND_ID, CREATED, OBSERVED_AT.minusMinutes(1));
        WorkOrderView remote = view(CREATED, OBSERVED_AT);
        when(port.create(any())).thenReturn(writeResult);
        when(port.get(EXTERNAL_ID)).thenReturn(remote);

        Map<String, Object> args = createArgs();
        args.put("agentActionId", "action-create");
        WorkOrderResult actual = service.create(args);

        ArgumentCaptor<CreateWorkOrderRequest> request = ArgumentCaptor.forClass(CreateWorkOrderRequest.class);
        verify(port).create(request.capture());
        assertEquals(COMMAND_ID, request.getValue().commandId());
        assertEquals(PLANNED_START, request.getValue().plannedStart());
        assertEquals(PLANNED_END, request.getValue().plannedEnd());
        assertEquals(List.of("1"), request.getValue().attachments());
        assertEquals(new WorkOrderResult(COMMAND_ID, EXTERNAL_ID, CREATED, "REMOTE_CREATED",
                OBSERVED_AT, "COR-cmd-1"), actual);
        verify(port).get(EXTERNAL_ID);
        ArgumentCaptor<WorkOrderCommand> claimed = ArgumentCaptor.forClass(WorkOrderCommand.class);
        verify(resultRecorder).createExecuting(claimed.capture());
        assertEquals("EXECUTING", claimed.getValue().getStatus());
        assertEquals(CREATE, claimed.getValue().getType());
        assertEquals("expert-01", claimed.getValue().getOperatorId());
        assertEquals("action-create", claimed.getValue().getAgentActionId());
        assertTrue(claimed.getValue().getPayloadJson().contains("\"commandId\":\"cmd-1\""));
        verify(resultRecorder).recordSuccess(COMMAND_ID, actual, remote);
        verify(accessService).requirePermission("WORK_ORDER_CREATE");
        verify(accessService).requireEquipmentRead(41L);
    }

    @Test
    void walksEveryTransitionWithRemoteReadsAndIndependentPermissions() {
        when(port.get(EXTERNAL_ID)).thenReturn(
                view(CREATED, OBSERVED_AT),
                view(ACCEPTED, OBSERVED_AT.plusMinutes(1)),
                view(ACCEPTED, OBSERVED_AT.plusMinutes(1)),
                view(IN_PROGRESS, OBSERVED_AT.plusMinutes(2)),
                view(IN_PROGRESS, OBSERVED_AT.plusMinutes(2)),
                view(COMPLETED, OBSERVED_AT.plusMinutes(3)),
                view(COMPLETED, OBSERVED_AT.plusMinutes(3)),
                view(CLOSED, OBSERVED_AT.plusMinutes(4)));
        when(port.accept(any())).thenReturn(result("cmd-accept", ACCEPTED, OBSERVED_AT));
        when(port.progress(any())).thenReturn(result("cmd-progress", IN_PROGRESS, OBSERVED_AT));
        when(port.complete(any())).thenReturn(result("cmd-complete", COMPLETED, OBSERVED_AT));
        when(port.close(any())).thenReturn(result("cmd-close", CLOSED, OBSERVED_AT));

        Map<String, Object> acceptArgs = transitionArgs("cmd-accept", "REMOTE_CREATED");
        acceptArgs.put("agentActionId", "action-accept");
        Map<String, Object> progressArgs = transitionArgs("cmd-progress", "REMOTE_ACCEPTED");
        progressArgs.put("agentActionId", "action-progress");
        Map<String, Object> completeArgs = transitionArgs("cmd-complete", "REMOTE_IN_PROGRESS");
        completeArgs.put("agentActionId", "action-complete");
        Map<String, Object> closeArgs = transitionArgs("cmd-close", "REMOTE_COMPLETED");
        closeArgs.put("agentActionId", "action-close");
        WorkOrderResult accepted = service.transition(ACCEPT, acceptArgs);
        WorkOrderResult running = service.transition(PROGRESS, progressArgs);
        WorkOrderResult completed = service.transition(COMPLETE, completeArgs);
        WorkOrderResult closed = service.transition(CLOSE, closeArgs);

        assertEquals(ACCEPTED, accepted.standardStatus());
        assertEquals(IN_PROGRESS, running.standardStatus());
        assertEquals(COMPLETED, completed.standardStatus());
        assertEquals(CLOSED, closed.standardStatus());
        assertEquals(OBSERVED_AT.plusMinutes(4), closed.observedAt());
        assertEquals("COR-cmd-close", closed.correlationId());
        verify(port, times(8)).get(EXTERNAL_ID);
        verify(port).accept(any());
        verify(port).progress(any());
        verify(port).complete(any());
        verify(port).close(any());
        verify(accessService).requirePermission("WORK_ORDER_ACCEPT");
        verify(accessService).requirePermission("WORK_ORDER_PROGRESS");
        verify(accessService).requirePermission("WORK_ORDER_COMPLETE");
        verify(accessService).requirePermission("WORK_ORDER_CLOSE");
        verify(resultRecorder).recordObservation("cmd-accept", "REMOTE_CREATED");
        verify(resultRecorder).recordObservation("cmd-progress", "REMOTE_ACCEPTED");
        verify(resultRecorder).recordObservation("cmd-complete", "REMOTE_IN_PROGRESS");
        verify(resultRecorder).recordObservation("cmd-close", "REMOTE_COMPLETED");
        ArgumentCaptor<WorkOrderCommand> claimed = ArgumentCaptor.forClass(WorkOrderCommand.class);
        verify(resultRecorder, times(4)).createExecuting(claimed.capture());
        assertEquals(List.of("action-accept", "action-progress", "action-complete", "action-close"),
                claimed.getAllValues().stream().map(WorkOrderCommand::getAgentActionId).toList());
        verify(resultRecorder, times(4)).recordSuccess(anyString(), any(), any());
    }

    @Test
    void queryAndSyncUseRemoteDataAndValidateReadAndDeviceScope() {
        WorkOrderView remote = view(CREATED, OBSERVED_AT);
        when(port.query(any())).thenReturn(List.of(remote));
        when(port.get(EXTERNAL_ID)).thenReturn(remote);

        List<WorkOrderView> queried = service.query(Map.of(
                "deviceExternalCode", "DEV-001", "standardStatus", "CREATED"));
        WorkOrderView synced = service.sync(EXTERNAL_ID);

        assertEquals(List.of(remote), queried);
        assertSame(remote, synced);
        ArgumentCaptor<WorkOrderQuery> criteria = ArgumentCaptor.forClass(WorkOrderQuery.class);
        verify(port).query(criteria.capture());
        assertEquals(new WorkOrderQuery("DEV-001", CREATED), criteria.getValue());
        verify(accessService, times(2)).requirePermission("WORK_ORDER_READ");
        verify(accessService).requireEquipmentRead(41L);
        verify(resultRecorder).synchronize(remote);
        verify(auditService).audit(eq("workorder"), eq("work_order.query"), eq("work_order"),
                isNull(), isNull(), eq(Map.of("count", 1)), eq("SUCCESS"), isNull());
    }

    @ParameterizedTest
    @EnumSource(WorkOrderCommandType.class)
    void successfulReplayReturnsTheFirstResultWithoutAnyRemoteCall(WorkOrderCommandType type) {
        WorkOrderCommand existing = successfulCommand(type);
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(existing));

        WorkOrderResult replayed = type == CREATE
                ? service.create(createArgs())
                : service.transition(type, transitionArgs(COMMAND_ID, "ANY_EXPECTED_STATUS"));

        assertEquals(new WorkOrderResult(COMMAND_ID, EXTERNAL_ID, standardStatus(type), "REMOTE_AFTER",
                OBSERVED_AT, "COR-1"), replayed);
        verifyNoInteractions(port);
        verify(resultRecorder, never()).lock(any());
        verify(resultRecorder, never()).createExecuting(any());
    }

    @Test
    void existingExecutingCommandIsLockedAndNeverWrittenAgain() {
        WorkOrderCommand executing = successfulCommand(ACCEPT);
        executing.setStatus("EXECUTING");
        executing.setCompletedAt(null);
        executing.setCorrelationId(null);
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(executing));
        when(resultRecorder.lock(1L)).thenReturn(executing);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.transition(ACCEPT, transitionArgs(COMMAND_ID, "CREATED")));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        verify(resultRecorder).lock(1L);
        verifyNoInteractions(port);
        verify(resultRecorder, never()).record(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void uniqueClaimRaceRecoversThroughTheLockedFirstCommand() {
        WorkOrderCommand raced = executingCommand(CREATE);
        WorkOrderCommand successful = successfulCommand(CREATE);
        when(commandRepo.findByCommandId(COMMAND_ID))
                .thenReturn(Optional.empty(), Optional.of(raced));
        when(resultRecorder.createExecuting(any())).thenThrow(new DataIntegrityViolationException("duplicate"));
        when(resultRecorder.lock(1L)).thenReturn(successful);

        WorkOrderResult replayed = service.create(createArgs());

        assertEquals(OBSERVED_AT, replayed.observedAt());
        assertEquals("COR-1", replayed.correlationId());
        verify(resultRecorder).lock(1L);
        verifyNoInteractions(port);
    }

    @Test
    void failedAndUnknownCommandsCannotReplayExternalWrites() {
        for (String status : List.of("FAILED", "UNKNOWN")) {
            WorkOrderCommand existing = successfulCommand(CREATE);
            existing.setStatus(status);
            when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(existing));
            when(resultRecorder.lock(1L)).thenReturn(existing);

            ResponseStatusException error = assertThrows(ResponseStatusException.class,
                    () -> service.create(createArgs()), status);

            assertEquals(HttpStatus.CONFLICT, error.getStatusCode(), status);
        }
        verifyNoInteractions(port);
        verify(resultRecorder, never()).createExecuting(any());
    }

    @Test
    void businessFailureIsRecordedAndTheOriginalExceptionIsRethrown() {
        IntegrationException failure = new IntegrationException(RATE_LIMIT, "rate limited");
        when(port.create(any())).thenThrow(failure);

        IntegrationException thrown = assertThrows(IntegrationException.class, () -> service.create(createArgs()));

        assertSame(failure, thrown);
        verify(port, times(1)).create(any());
        verify(port, never()).get(anyString());
        verify(resultRecorder).record(COMMAND_ID, "FAILED", "RATE_LIMIT", "rate limited");
    }

    @Test
    void timeoutIsUnknownAndNeverRetriesCreate() {
        IntegrationTimeoutException timeout = new IntegrationTimeoutException("timeout");
        when(port.create(any())).thenThrow(timeout);

        IntegrationTimeoutException thrown = assertThrows(
                IntegrationTimeoutException.class, () -> service.create(createArgs()));

        assertSame(timeout, thrown);
        verify(port, times(1)).create(any());
        verify(port, never()).get(anyString());
        verify(resultRecorder).record(COMMAND_ID, "UNKNOWN", "TIMEOUT", "timeout");
    }

    @Test
    void recorderFailureDoesNotReplaceTheOriginalIntegrationException() {
        IntegrationTimeoutException timeout = new IntegrationTimeoutException("timeout");
        IllegalStateException recorderFailure = new IllegalStateException("recorder unavailable");
        when(port.create(any())).thenThrow(timeout);
        doThrow(recorderFailure).when(resultRecorder)
                .record(COMMAND_ID, "UNKNOWN", "TIMEOUT", "timeout");

        IntegrationTimeoutException thrown = assertThrows(
                IntegrationTimeoutException.class, () -> service.create(createArgs()));

        assertSame(timeout, thrown);
        assertEquals(List.of(recorderFailure), List.of(thrown.getSuppressed()));
        verify(port, times(1)).create(any());
    }

    @Test
    void staleExpectedStatusConflictsBeforeTheRemoteWrite() {
        when(port.get(EXTERNAL_ID)).thenReturn(view(ACCEPTED, OBSERVED_AT));

        IntegrationException error = assertThrows(IntegrationException.class,
                () -> service.transition(ACCEPT, transitionArgs(COMMAND_ID, "CREATED")));

        assertEquals(CONFLICT, error.code());
        verify(port, never()).accept(any());
        verify(port, times(1)).get(EXTERNAL_ID);
        verify(resultRecorder).record(eq(COMMAND_ID), eq("FAILED"), eq("CONFLICT"), anyString());
    }

    @ParameterizedTest
    @EnumSource(value = WorkOrderCommandType.class, names = {"ACCEPT", "PROGRESS", "COMPLETE", "CLOSE"})
    void closedWorkOrderRejectsEveryFurtherTransition(WorkOrderCommandType type) {
        when(port.get(EXTERNAL_ID)).thenReturn(view(CLOSED, OBSERVED_AT));

        IntegrationException error = assertThrows(IntegrationException.class,
                () -> service.transition(type, transitionArgs(COMMAND_ID, "REMOTE_CLOSED")));

        assertEquals(CONFLICT, error.code());
        verify(port, times(1)).get(EXTERNAL_ID);
        verify(resultRecorder).record(eq(COMMAND_ID), eq("FAILED"), eq("CONFLICT"), anyString());
        verifyNoMoreWriteCalls();
    }

    @Test
    void rejectsUnknownFieldsWrongTypesAndInvalidTimeRangesBeforeClaiming() {
        List<Map<String, Object>> invalid = new ArrayList<>();
        Map<String, Object> unknown = createArgs();
        unknown.put("url", "https://invalid.example");
        invalid.add(unknown);
        Map<String, Object> wrongType = createArgs();
        wrongType.put("plannedStart", 123);
        invalid.add(wrongType);
        Map<String, Object> reversedTime = createArgs();
        reversedTime.put("plannedStart", PLANNED_END.plusDays(1).toString());
        invalid.add(reversedTime);
        Map<String, Object> blankCommand = createArgs();
        blankCommand.put("commandId", " ");
        invalid.add(blankCommand);

        for (Map<String, Object> args : invalid) {
            assertThrows(IllegalArgumentException.class, () -> service.create(args));
        }

        verifyNoInteractions(port, resultRecorder);
        verify(auditService, times(invalid.size())).auditFailure(anyString(), anyString(), anyString(),
                any(), any(), any(), anyString());
    }

    @Test
    void transitionRequiresAStrictTargetAndParameterStructure() {
        Map<String, Object> unknown = transitionArgs(COMMAND_ID, "CREATED");
        unknown.put("unexpected", true);
        assertThrows(IllegalArgumentException.class, () -> service.transition(ACCEPT, unknown));
        assertThrows(IllegalArgumentException.class,
                () -> service.transition(CREATE, transitionArgs(COMMAND_ID, "CREATED")));

        Map<String, Object> blankTarget = transitionArgs(COMMAND_ID, "CREATED");
        blankTarget.put("externalWorkOrderId", " ");
        assertThrows(IllegalArgumentException.class, () -> service.transition(ACCEPT, blankTarget));

        Map<String, Object> wrongParameters = transitionArgs(COMMAND_ID, "CREATED");
        wrongParameters.put("parameters", "not-a-map");
        assertThrows(IllegalArgumentException.class, () -> service.transition(ACCEPT, wrongParameters));

        verifyNoInteractions(port, resultRecorder);
    }

    @Test
    void missingDeviceMappingDeniesTheWriteBeforeClaiming() {
        when(mappingRepo.findBySourceSystemAndExternalEquipmentCodeAndEnabledTrue("SIMULATED", "DEV-001"))
                .thenReturn(Optional.empty());

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.create(createArgs()));

        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verifyNoInteractions(port, resultRecorder);
        verify(auditService).auditFailure(eq("workorder"), eq("work_order.create"), eq("work_order"),
                eq(COMMAND_ID), isNull(), any(), anyString());
    }

    @Test
    void resultRecorderUsesAnIndependentTransactionForFailureAndUnknown() throws Exception {
        Transactional transactional = WorkOrderResultRecorder.class
                .getMethod("record", String.class, String.class, String.class, String.class)
                .getAnnotation(Transactional.class);

        assertNotNull(transactional);
        assertEquals(Propagation.REQUIRES_NEW, transactional.propagation());
    }

    @Test
    void resultRecorderPersistsUnknownAndFailureAudit() {
        WorkOrderCommand command = executingCommand(CREATE);
        command.setExternalWorkOrderId(null);
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(command));
        when(commandRepo.findByIdForUpdate(1L)).thenReturn(Optional.of(command));
        WorkOrderResultRecorder recorder = new WorkOrderResultRecorder(
                commandRepo, mirrorRepo, auditService, objectMapper);

        recorder.record(COMMAND_ID, "UNKNOWN", "TIMEOUT", "timeout");

        ArgumentCaptor<WorkOrderCommand> saved = ArgumentCaptor.forClass(WorkOrderCommand.class);
        verify(commandRepo).save(saved.capture());
        assertEquals("UNKNOWN", saved.getValue().getStatus());
        assertEquals("TIMEOUT", saved.getValue().getErrorCode());
        assertEquals("timeout", saved.getValue().getErrorMessage());
        assertNotNull(saved.getValue().getCompletedAt());
        verify(auditService).auditFailure(eq("workorder"), eq("work_order.create"), eq("work_order"),
                eq(COMMAND_ID), any(), any(), eq("TIMEOUT: timeout"));
    }

    @Test
    void resultRecorderStoresAuthoritativeMirrorAndStableSuccessFields() {
        WorkOrderCommand command = executingCommand(ACCEPT);
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(command));
        when(commandRepo.findByIdForUpdate(1L)).thenReturn(Optional.of(command));
        when(mirrorRepo.findBySourceSystemAndExternalWorkOrderId("SIMULATED", EXTERNAL_ID))
                .thenReturn(Optional.empty());
        when(mirrorRepo.findBySourceSystemAndExternalWorkOrderIdForUpdate("SIMULATED", EXTERNAL_ID))
                .thenReturn(Optional.empty());
        WorkOrderResultRecorder recorder = new WorkOrderResultRecorder(
                commandRepo, mirrorRepo, auditService, objectMapper);
        WorkOrderView remote = view(ACCEPTED, OBSERVED_AT);
        WorkOrderResult result = new WorkOrderResult(
                COMMAND_ID, EXTERNAL_ID, ACCEPTED, "REMOTE_ACCEPTED", OBSERVED_AT, "COR-1");

        recorder.recordObservation(COMMAND_ID, "REMOTE_CREATED");
        recorder.recordSuccess(COMMAND_ID, result, remote);

        ArgumentCaptor<WorkOrderMirror> mirror = ArgumentCaptor.forClass(WorkOrderMirror.class);
        verify(mirrorRepo).save(mirror.capture());
        assertEquals("SIMULATED", mirror.getValue().getSourceSystem());
        assertEquals(EXTERNAL_ID, mirror.getValue().getExternalWorkOrderId());
        assertEquals(ACCEPTED, mirror.getValue().getStandardStatus());
        assertEquals("REMOTE_ACCEPTED", mirror.getValue().getRemoteStatus());
        assertEquals(OBSERVED_AT, mirror.getValue().getLastSyncedAt());
        assertEquals(0L, mirror.getValue().getVersion());
        assertTrue(mirror.getValue().getSnapshotJson().contains("REMOTE_ACCEPTED"));
        assertEquals("SUCCEEDED", command.getStatus());
        assertEquals("REMOTE_CREATED", command.getRemoteStatusBefore());
        assertEquals("REMOTE_ACCEPTED", command.getRemoteStatusAfter());
        assertEquals("COR-1", command.getCorrelationId());
        assertEquals(OBSERVED_AT, command.getCompletedAt());
        assertEquals(json(result), command.getResultJson());
        verify(auditService).audit(eq("workorder"), eq("work_order.accept"), eq("work_order"),
                eq(EXTERNAL_ID), any(), eq(result), eq("SUCCESS"), isNull());
    }

    @Test
    void synchronizeUpdatesTheExistingMirrorFromANewerRemoteView() {
        WorkOrderMirror existing = new WorkOrderMirror();
        existing.setId(1L);
        existing.setSourceSystem("SIMULATED");
        existing.setExternalWorkOrderId(EXTERNAL_ID);
        existing.setStandardStatus(COMPLETED);
        existing.setRemoteStatus("REMOTE_COMPLETED");
        existing.setLastSyncedAt(OBSERVED_AT.minusMinutes(1));
        existing.setVersion(3L);
        when(mirrorRepo.findBySourceSystemAndExternalWorkOrderId("SIMULATED", EXTERNAL_ID))
                .thenReturn(Optional.of(existing));
        when(mirrorRepo.findBySourceSystemAndExternalWorkOrderIdForUpdate("SIMULATED", EXTERNAL_ID))
                .thenReturn(Optional.of(existing));
        WorkOrderResultRecorder recorder = new WorkOrderResultRecorder(
                commandRepo, mirrorRepo, auditService, objectMapper);
        WorkOrderView remote = view(CLOSED, OBSERVED_AT);

        recorder.synchronize(remote);

        assertEquals(CLOSED, existing.getStandardStatus());
        assertEquals("REMOTE_CLOSED", existing.getRemoteStatus());
        assertEquals(3L, existing.getVersion());
        assertEquals(OBSERVED_AT, existing.getLastSyncedAt());
        verify(mirrorRepo).save(existing);
        verify(auditService).audit(eq("workorder"), eq("work_order.sync"), eq("work_order"),
                eq(EXTERNAL_ID), any(), eq(remote), eq("SUCCESS"), isNull());
    }

    private void verifyNoMoreWriteCalls() {
        verify(port, never()).create(any());
        verify(port, never()).accept(any());
        verify(port, never()).progress(any());
        verify(port, never()).complete(any());
        verify(port, never()).close(any());
    }

    private static Map<String, Object> createArgs() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("commandId", COMMAND_ID);
        args.put("deviceExternalCode", "DEV-001");
        args.put("title", "泵检维修");
        args.put("description", "检查密封");
        args.put("workType", "INSPECTION");
        args.put("professional", "MECHANICAL");
        args.put("plannedStart", PLANNED_START.toString());
        args.put("plannedEnd", PLANNED_END.toString());
        args.put("attachments", List.of("1"));
        return args;
    }

    private static Map<String, Object> transitionArgs(String commandId, String expectedStatus) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("commandId", commandId);
        args.put("externalWorkOrderId", EXTERNAL_ID);
        args.put("expectedRemoteStatus", expectedStatus);
        args.put("parameters", Map.of());
        return args;
    }

    private static EquipmentExternalMapping mapping() {
        EquipmentExternalMapping mapping = new EquipmentExternalMapping();
        mapping.setEquipmentId(41L);
        mapping.setSourceSystem("SIMULATED");
        mapping.setExternalEquipmentCode("DEV-001");
        mapping.setEnabled(true);
        return mapping;
    }

    private static WorkOrderResult result(String commandId, StandardWorkOrderStatus status, LocalDateTime observedAt) {
        return new WorkOrderResult(commandId, EXTERNAL_ID, status, "REMOTE_" + status,
                observedAt, "COR-" + commandId);
    }

    private static WorkOrderView view(StandardWorkOrderStatus status, LocalDateTime observedAt) {
        return new WorkOrderView("SIMULATED", EXTERNAL_ID, "DEV-001", "泵检维修", "检查密封",
                "INSPECTION", "MECHANICAL", PLANNED_START, PLANNED_END, List.of("1"),
                status, "REMOTE_" + status, observedAt, COMMAND_ID, "COR-" + COMMAND_ID, observedAt);
    }

    private static WorkOrderCommand successfulCommand(WorkOrderCommandType type) {
        WorkOrderCommand command = executingCommand(type);
        command.setStatus("SUCCEEDED");
        command.setRemoteStatusAfter("REMOTE_AFTER");
        command.setCorrelationId("COR-1");
        command.setCompletedAt(OBSERVED_AT);
        WorkOrderResult snapshot = new WorkOrderResult(COMMAND_ID, EXTERNAL_ID, standardStatus(type),
                "REMOTE_AFTER", OBSERVED_AT, "COR-1");
        command.setResultJson(json(snapshot));
        command.setPayloadJson(json(type == CREATE ? createArgs() : transitionArgs(COMMAND_ID, "ANY_EXPECTED_STATUS")));
        return command;
    }

    private static WorkOrderCommand executingCommand(WorkOrderCommandType type) {
        WorkOrderCommand command = new WorkOrderCommand();
        command.setId(1L);
        command.setCommandId(COMMAND_ID);
        command.setType(type);
        command.setOperatorId(USER.userId());
        command.setExternalWorkOrderId(EXTERNAL_ID);
        command.setPayloadJson("{}");
        command.setStatus("EXECUTING");
        return command;
    }

    private static String json(Object value) {
        try {
            return new ObjectMapper().findAndRegisterModules().writeValueAsString(value);
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private static StandardWorkOrderStatus standardStatus(WorkOrderCommandType type) {
        return switch (type) {
            case CREATE -> CREATED;
            case ACCEPT -> ACCEPTED;
            case PROGRESS -> IN_PROGRESS;
            case COMPLETE -> COMPLETED;
            case CLOSE -> CLOSED;
        };
    }
}
