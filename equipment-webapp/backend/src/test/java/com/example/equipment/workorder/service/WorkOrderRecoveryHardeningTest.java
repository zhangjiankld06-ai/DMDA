package com.example.equipment.workorder.service;

import com.example.equipment.attachment.repository.AttachmentRepository;
import com.example.equipment.integration.workorder.WorkOrderPort;
import com.example.equipment.integration.workorder.dto.CreateWorkOrderRequest;
import com.example.equipment.integration.workorder.dto.TransitionWorkOrderRequest;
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
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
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
import java.util.stream.Stream;

import static com.example.equipment.workorder.model.StandardWorkOrderStatus.ACCEPTED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.CREATED;
import static com.example.equipment.workorder.model.WorkOrderCommandType.ACCEPT;
import static com.example.equipment.workorder.model.WorkOrderCommandType.CREATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkOrderRecoveryHardeningTest {

    private static final String COMMAND_ID = "cmd-hardening";
    private static final String EXTERNAL_ID = "WO-HARDENING";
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
        service = new WorkOrderService(port, commandRepo, mirrorRepo, mappingRepo, attachmentRepo,
                accessService, auditService, recorder, JSON, "SIMULATED", true);
        when(accessService.requireAuthenticated()).thenReturn(EXPERT);
        when(attachmentRepo.existsById(1L)).thenReturn(true);
        when(mappingRepo.findBySourceSystemAndExternalEquipmentCodeAndEnabledTrue("SIMULATED", "DEV-001"))
                .thenReturn(Optional.of(mapping("DEV-001")));
        WorkOrderMirror mirror = new WorkOrderMirror();
        mirror.setDeviceExternalCode("DEV-001");
        when(mirrorRepo.findBySourceSystemAndExternalWorkOrderId("SIMULATED", EXTERNAL_ID))
                .thenReturn(Optional.of(mirror));
        when(recorder.createExecuting(any())).thenAnswer(invocation -> {
            WorkOrderCommand command = invocation.getArgument(0);
            command.setId(1L);
            return command;
        });
        doAnswer(invocation -> invocation.getArgument(1)).when(recorder)
                .recordSuccess(anyString(), any(), any());
    }

    @Test
    void createPersistsWriteAttemptedBeforeCallingTheRemoteWrite() {
        WorkOrderResult written = result(COMMAND_ID, CREATED, TIME, "COR-1");
        when(port.create(any())).thenReturn(written);
        when(port.get(EXTERNAL_ID)).thenReturn(view(EXTERNAL_ID, CREATED, TIME, COMMAND_ID, "COR-1", "SIMULATED", "DEV-001"));

        assertEquals(written, service.create(createArgs()));

        var order = inOrder(recorder, port);
        order.verify(recorder).markWriteAttempted(COMMAND_ID);
        order.verify(port).create(any());
    }

    @Test
    void transitionPersistsWriteAttemptedBeforeCallingTheRemoteWrite() {
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.empty());
        WorkOrderResult written = result(COMMAND_ID, ACCEPTED, TIME, "COR-1");
        when(port.accept(any())).thenReturn(written);
        when(port.get(EXTERNAL_ID)).thenReturn(
                view(EXTERNAL_ID, CREATED, TIME.minusMinutes(1), COMMAND_ID, "COR-OLD", "SIMULATED", "DEV-001"),
                view(EXTERNAL_ID, ACCEPTED, TIME, COMMAND_ID, "COR-1", "SIMULATED", "DEV-001"));

        assertEquals(written, service.transition(ACCEPT, transitionArgs()));

        var order = inOrder(recorder, port);
        order.verify(recorder).markWriteAttempted(COMMAND_ID);
        order.verify(port).accept(any());
    }

    @Test
    void markWriteAttemptedUsesAnIndependentTransaction() throws Exception {
        Transactional transactional = WorkOrderResultRecorder.class
                .getMethod("markWriteAttempted", String.class).getAnnotation(Transactional.class);
        assertNotNull(transactional);
        assertEquals(Propagation.REQUIRES_NEW, transactional.propagation());

        WorkOrderCommand command = command(CREATE, "EXECUTING", EXTERNAL_ID, false);
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(command));
        when(commandRepo.findByIdForUpdate(1L)).thenReturn(Optional.of(command));
        WorkOrderResultRecorder realRecorder = new WorkOrderResultRecorder(
                commandRepo, mirrorRepo, auditService, JSON);
        realRecorder.markWriteAttempted(COMMAND_ID);
        assertTrue(command.getWriteAttempted());
        verify(commandRepo).saveAndFlush(command);
    }

    @Test
    void crashBeforeTheWriteCannotRecoverFromAPreExistingTargetState() {
        WorkOrderCommand executing = command(CREATE, "EXECUTING", EXTERNAL_ID, false);
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(executing));
        when(recorder.lock(1L)).thenReturn(executing);
        when(port.get(EXTERNAL_ID)).thenReturn(view(
                EXTERNAL_ID, CREATED, TIME, COMMAND_ID, "COR-REMOTE", "SIMULATED", "DEV-001"));

        assertTrue(service.recover(COMMAND_ID).isEmpty());

        assertEquals("EXECUTING", executing.getStatus());
        verify(recorder, never()).recordSuccess(anyString(), any(), any());
    }

    @ParameterizedTest
    @MethodSource("misattributedRemoteViews")
    void recoveryRejectsMismatchedCommandCorrelationSourceOrDevice(WorkOrderView remote) {
        WorkOrderCommand unknown = command(CREATE, "UNKNOWN", EXTERNAL_ID, true);
        unknown.setCorrelationId("COR-EXPECTED");
        when(commandRepo.findByStatusInOrderByCreatedAtAsc(anyCollection())).thenReturn(List.of(unknown));
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(unknown));
        when(recorder.lock(1L)).thenReturn(unknown);
        when(port.get(EXTERNAL_ID)).thenReturn(remote);

        assertTrue(service.recoverUnresolved().isEmpty());

        assertEquals("UNKNOWN", unknown.getStatus());
        verify(recorder, never()).recordSuccess(anyString(), any(), any());
    }

    @Test
    void explicitRecoverChecksPermissionAndDeviceButStartupRecoveryIsInternal() {
        WorkOrderCommand unknown = command(CREATE, "UNKNOWN", EXTERNAL_ID, true);
        when(commandRepo.findByStatusInOrderByCreatedAtAsc(anyCollection())).thenReturn(List.of(unknown));
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(unknown));
        when(recorder.lock(1L)).thenReturn(unknown);
        when(port.get(EXTERNAL_ID)).thenReturn(view(
                EXTERNAL_ID, CREATED, TIME, COMMAND_ID, "COR-REMOTE", "SIMULATED", "DEV-001"));

        assertTrue(service.recover(COMMAND_ID).isPresent());
        verify(accessService).requirePermission("WORK_ORDER_READ");
        verify(accessService).requireEquipmentRead(41L);

        clearInvocations(accessService);
        service.recoverOnStartup();
        verify(accessService, never()).requirePermission(anyString());
        verify(accessService, never()).requireEquipmentRead(any());
    }

    @Test
    void automaticRecoveryDefaultsToEnabled() {
        Value configured = Arrays.stream(WorkOrderService.class.getConstructors())
                .findFirst().orElseThrow().getParameters()[10].getAnnotation(Value.class);
        assertNotNull(configured);
        assertEquals("${workorder.recovery.enabled:true}", configured.value());
    }

    @Test
    void twoConcurrentRecoveriesReturnTheSamePersistedSnapshot() throws Exception {
        WorkOrderCommand unknown = command(ACCEPT, "UNKNOWN", EXTERNAL_ID, true);
        when(commandRepo.findByCommandId(COMMAND_ID)).thenReturn(Optional.of(unknown));
        when(recorder.lock(1L)).thenReturn(unknown);
        when(port.get(EXTERNAL_ID)).thenReturn(
                view(EXTERNAL_ID, ACCEPTED, TIME, COMMAND_ID, "COR-ONE", "SIMULATED", "DEV-001"),
                view(EXTERNAL_ID, ACCEPTED, TIME.plusMinutes(1), COMMAND_ID, "COR-TWO", "SIMULATED", "DEV-001"));
        doAnswer(invocation -> {
            WorkOrderResult candidate = invocation.getArgument(1);
            synchronized (unknown) {
                if (unknown.getResultJson() == null) {
                    unknown.setResultJson(json(candidate));
                    unknown.setStatus("SUCCEEDED");
                }
                return JSON.readValue(unknown.getResultJson(), WorkOrderResult.class);
            }
        }).when(recorder).recordSuccess(anyString(), any(), any());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Callable<Optional<WorkOrderResult>>> tasks = List.of(
                    recoveryTask(ready, start), recoveryTask(ready, start));
            List<Future<Optional<WorkOrderResult>>> futures = new ArrayList<>();
            for (Callable<Optional<WorkOrderResult>> task : tasks) futures.add(executor.submit(task));
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            WorkOrderResult first = futures.get(0).get(10, TimeUnit.SECONDS).orElseThrow();
            WorkOrderResult second = futures.get(1).get(10, TimeUnit.SECONDS).orElseThrow();
            assertEquals(first, second);
            assertEquals(json(first), unknown.getResultJson());
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void recordSuccessRereadsAndReturnsThePersistedFirstSnapshot() {
        WorkOrderCommand working = command(CREATE, "UNKNOWN", EXTERNAL_ID, true);
        WorkOrderCommand persisted = command(CREATE, "SUCCEEDED", EXTERNAL_ID, true);
        WorkOrderResult first = result(COMMAND_ID, CREATED, TIME.minusMinutes(1), "COR-FIRST");
        persisted.setResultJson(json(first));
        when(commandRepo.findByCommandId(COMMAND_ID))
                .thenReturn(Optional.of(working), Optional.of(persisted));
        when(commandRepo.findByIdForUpdate(1L)).thenReturn(Optional.of(working));
        when(mirrorRepo.findBySourceSystemAndExternalWorkOrderIdForUpdate("SIMULATED", EXTERNAL_ID))
                .thenReturn(Optional.empty());
        WorkOrderResultRecorder realRecorder = new WorkOrderResultRecorder(
                commandRepo, mirrorRepo, auditService, JSON);
        WorkOrderResult temporary = result(COMMAND_ID, CREATED, TIME.plusMinutes(1), "COR-TEMPORARY");

        WorkOrderResult returned = realRecorder.recordSuccess(COMMAND_ID, temporary,
                view(EXTERNAL_ID, CREATED, TIME, COMMAND_ID, "COR-TEMPORARY", "SIMULATED", "DEV-001"));

        assertEquals(first, returned);
        verify(commandRepo).saveAndFlush(working);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Authorization: Bearer raw-authorization-value",
            "Bearer raw-bearer-value",
            "{\"token\":\"raw-json-token\"}",
            "token=raw-form-token&x=1",
            "{\"password\":\"raw-json-password\"}",
            "password=raw-form-password",
            "{\"secret\":\"raw-json-secret\"}",
            "Cookie: session=raw-cookie-value",
            "{\"apiKey\":\"raw-api-key\"}",
            "accessKey=raw-access-key"
    })
    void sensitiveErrorMessagesAreConservativelyRedacted(String message) {
        String sanitized = WorkOrderAuditSanitizer.sanitizeMessage(message);
        assertEquals("[REDACTED SENSITIVE MESSAGE]", sanitized);
        assertFalse(sanitized.contains("raw-"));
    }

    @Test
    void nonSensitiveErrorMessageIsPreserved() {
        assertEquals("rate limited", WorkOrderAuditSanitizer.sanitizeMessage("rate limited"));
    }

    @Test
    void simulatedViewReflectsTheLatestActuallyExecutedCommand() {
        SimulatedWorkOrderAdapter simulated = new SimulatedWorkOrderAdapter();
        CreateWorkOrderRequest create = new CreateWorkOrderRequest(
                "cmd-create", "SIMULATED", "DEV-001", "title", "description", "INSPECTION", "MECHANICAL",
                START, END, List.of("1"));
        WorkOrderResult created = simulated.create(create);
        TransitionWorkOrderRequest accept = new TransitionWorkOrderRequest(
                "cmd-accept", created.externalWorkOrderId(), "CREATED", Map.of());
        WorkOrderResult accepted = simulated.accept(accept);

        WorkOrderView current = simulated.get(created.externalWorkOrderId());

        assertEquals("cmd-accept", current.commandId());
        assertEquals(accepted.correlationId(), current.correlationId());
        assertEquals(created.observedAt(), current.createdAt());
    }

    private Callable<Optional<WorkOrderResult>> recoveryTask(CountDownLatch ready, CountDownLatch start) {
        return () -> {
            ready.countDown();
            assertTrue(start.await(10, TimeUnit.SECONDS));
            return service.recover(COMMAND_ID);
        };
    }

    private static Stream<WorkOrderView> misattributedRemoteViews() {
        return Stream.of(
                view(EXTERNAL_ID, CREATED, TIME, "other-command", "COR-EXPECTED", "SIMULATED", "DEV-001"),
                view(EXTERNAL_ID, CREATED, TIME, COMMAND_ID, "COR-OTHER", "SIMULATED", "DEV-001"),
                view(EXTERNAL_ID, CREATED, TIME, COMMAND_ID, "COR-EXPECTED", "OTHER", "DEV-001"),
                view(EXTERNAL_ID, CREATED, TIME, COMMAND_ID, "COR-EXPECTED", "SIMULATED", "DEV-OTHER"));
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

    private static Map<String, Object> transitionArgs() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("commandId", COMMAND_ID);
        args.put("externalWorkOrderId", EXTERNAL_ID);
        args.put("expectedRemoteStatus", "REMOTE_CREATED");
        args.put("parameters", Map.of());
        return args;
    }

    private static WorkOrderCommand command(WorkOrderCommandType type, String status,
                                            String externalId, boolean writeAttempted) {
        WorkOrderCommand command = new WorkOrderCommand();
        command.setId(1L);
        command.setCommandId(COMMAND_ID);
        command.setType(type);
        command.setOperatorId(EXPERT.userId());
        command.setExternalWorkOrderId(externalId);
        command.setPayloadJson(json(type == CREATE ? createArgs() : transitionArgs()));
        command.setStatus(status);
        command.setWriteAttempted(writeAttempted);
        return command;
    }

    private static EquipmentExternalMapping mapping(String code) {
        EquipmentExternalMapping mapping = new EquipmentExternalMapping();
        mapping.setEquipmentId(41L);
        mapping.setSourceSystem("SIMULATED");
        mapping.setExternalEquipmentCode(code);
        mapping.setEnabled(true);
        return mapping;
    }

    private static WorkOrderResult result(String commandId, StandardWorkOrderStatus status,
                                          LocalDateTime observedAt, String correlationId) {
        return new WorkOrderResult(commandId, EXTERNAL_ID, status, "REMOTE_" + status, observedAt, correlationId);
    }

    private static WorkOrderView view(String externalId, StandardWorkOrderStatus status, LocalDateTime observedAt,
                                      String commandId, String correlationId, String sourceSystem, String device) {
        return new WorkOrderView(sourceSystem, externalId, device, "泵检维修", "检查密封", "INSPECTION", "MECHANICAL",
                START, END, List.of("1"), status, "REMOTE_" + status, observedAt, commandId, correlationId, observedAt);
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }
}
