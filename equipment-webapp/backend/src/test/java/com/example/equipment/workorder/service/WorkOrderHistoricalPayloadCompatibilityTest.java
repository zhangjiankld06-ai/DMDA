package com.example.equipment.workorder.service;

import com.example.equipment.attachment.repository.AttachmentRepository;
import com.example.equipment.integration.workorder.WorkOrderPort;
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
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.example.equipment.workorder.model.StandardWorkOrderStatus.ACCEPTED;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.CREATED;
import static com.example.equipment.workorder.model.WorkOrderCommandType.ACCEPT;
import static com.example.equipment.workorder.model.WorkOrderCommandType.CREATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkOrderHistoricalPayloadCompatibilityTest {

    private static final String CREATE_COMMAND = "cmd-legacy-create";
    private static final String TRANSITION_COMMAND = "cmd-legacy-transition";
    private static final String EXTERNAL_ID = "WO-LEGACY";
    private static final String LEGACY_SOURCE = "LEGACY_SOURCE";
    private static final String LEGACY_DEVICE = "DEV-LEGACY";
    private static final LocalDateTime START = LocalDateTime.of(2026, 12, 11, 9, 0);
    private static final LocalDateTime END = LocalDateTime.of(2026, 12, 11, 17, 0);
    private static final LocalDateTime TIME = LocalDateTime.of(2026, 12, 11, 16, 0);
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
                accessService, auditService, recorder, JSON, "SIMULATED", false);
        when(accessService.requireAuthenticated()).thenReturn(new PlatformUser(
                "expert-01", "设备专家", Set.of("EXPERT"), Set.of(41L)));
        when(attachmentRepo.existsById(1L)).thenReturn(true);
        when(mappingRepo.findBySourceSystemAndExternalEquipmentCodeAndEnabledTrue(LEGACY_SOURCE, LEGACY_DEVICE))
                .thenReturn(Optional.of(mapping()));
    }

    @Test
    void real51b4b39CreatePayloadRecoversAndReplaysUsingItsHistoricalSource() {
        WorkOrderCommand command = command(CREATE_COMMAND, CREATE, "UNKNOWN", legacyCreatePayload());
        when(commandRepo.findByCommandId(CREATE_COMMAND)).thenReturn(Optional.of(command));
        when(recorder.lock(1L)).thenReturn(command);
        WorkOrderView remote = view(CREATED, CREATE_COMMAND, "COR-LEGACY");
        when(port.get(EXTERNAL_ID)).thenReturn(remote);
        stubSnapshotPersistence(command);

        Optional<WorkOrderResult> recovered = service.recover(CREATE_COMMAND);
        WorkOrderResult replayed = service.create(newCreateArgs(CREATE_COMMAND));

        WorkOrderResult expected = new WorkOrderResult(CREATE_COMMAND, EXTERNAL_ID, CREATED,
                "REMOTE_CREATED", TIME, "COR-LEGACY");
        assertEquals(expected, recovered.orElseThrow());
        assertEquals(expected, replayed);
        assertEquals(json(expected), command.getResultJson());
        verify(mappingRepo, times(2)).findBySourceSystemAndExternalEquipmentCodeAndEnabledTrue(
                LEGACY_SOURCE, LEGACY_DEVICE);
        verify(accessService, times(2)).requireEquipmentRead(41L);
        verify(port, times(1)).get(EXTERNAL_ID);
        verify(port, never()).create(any());
    }

    @Test
    void real51b4b39TransitionPayloadIgnoresExtraStoredParametersDuringRecoverAndReplay() {
        WorkOrderCommand command = command(TRANSITION_COMMAND, ACCEPT, "UNKNOWN", legacyTransitionPayload());
        when(commandRepo.findByCommandId(TRANSITION_COMMAND)).thenReturn(Optional.of(command));
        when(recorder.lock(1L)).thenReturn(command);
        when(mirrorRepo.findBySourceSystemAndExternalWorkOrderId("SIMULATED", EXTERNAL_ID))
                .thenReturn(Optional.empty());
        when(mirrorRepo.findByExternalWorkOrderId(EXTERNAL_ID)).thenReturn(List.of(historicalMirror()));
        WorkOrderView remote = view(ACCEPTED, TRANSITION_COMMAND, "COR-LEGACY");
        when(port.get(EXTERNAL_ID)).thenReturn(remote);
        stubSnapshotPersistence(command);

        Optional<WorkOrderResult> recovered = service.recover(TRANSITION_COMMAND);
        WorkOrderResult replayed = service.transition(ACCEPT, newTransitionArgs(TRANSITION_COMMAND));

        WorkOrderResult expected = new WorkOrderResult(TRANSITION_COMMAND, EXTERNAL_ID, ACCEPTED,
                "REMOTE_ACCEPTED", TIME, "COR-LEGACY");
        assertEquals(expected, recovered.orElseThrow());
        assertEquals(expected, replayed);
        verify(mappingRepo, times(2)).findBySourceSystemAndExternalEquipmentCodeAndEnabledTrue(
                LEGACY_SOURCE, LEGACY_DEVICE);
        verify(port, times(1)).get(EXTERNAL_ID);
        verify(port, never()).accept(any());
    }

    @Test
    void newRequestsRemainStrictEvenWhenHistoricalPayloadsAreReadable() {
        Map<String, Object> sourceOverride = newCreateArgs("new-create");
        sourceOverride.put("sourceSystem", "OTHER");
        assertThrows(IllegalArgumentException.class, () -> service.create(sourceOverride));

        Map<String, Object> extraParameter = newTransitionArgs("new-transition");
        extraParameter.put("parameters", Map.of("note", "not-allowed"));
        assertThrows(IllegalArgumentException.class, () -> service.transition(ACCEPT, extraParameter));

        verifyNoInteractions(port, recorder);
    }

    @ParameterizedTest
    @ValueSource(strings = {"sourceSystem", "deviceExternalCode"})
    void unreliableLegacySourceOrDeviceStaysUnknownWithoutRemoteAccess(String field) {
        Map<String, Object> payload = legacyCreatePayload();
        payload.put(field, " ");
        WorkOrderCommand command = command(CREATE_COMMAND, CREATE, "UNKNOWN", payload);
        when(commandRepo.findByCommandId(CREATE_COMMAND)).thenReturn(Optional.of(command));
        when(recorder.lock(1L)).thenReturn(command);

        assertTrue(service.recover(CREATE_COMMAND).isEmpty());

        assertEquals("UNKNOWN", command.getStatus());
        verify(port, never()).get(anyString());
        verify(port, never()).query(any());
        verify(recorder, never()).recordSuccess(anyString(), any(), any());
    }

    private void stubSnapshotPersistence(WorkOrderCommand command) {
        doAnswer(invocation -> {
            WorkOrderResult result = invocation.getArgument(1);
            command.setStatus("SUCCEEDED");
            command.setResultJson(json(result));
            return result;
        }).when(recorder).recordSuccess(anyString(), any(), any());
    }

    private static WorkOrderCommand command(String commandId, WorkOrderCommandType type,
                                            String status, Map<String, Object> payload) {
        WorkOrderCommand command = new WorkOrderCommand();
        command.setId(1L);
        command.setCommandId(commandId);
        command.setType(type);
        command.setOperatorId("expert-01");
        command.setExternalWorkOrderId(EXTERNAL_ID);
        command.setPayloadJson(json(payload));
        command.setStatus(status);
        command.setWriteAttempted(true);
        command.setCorrelationId("COR-LEGACY");
        return command;
    }

    private static Map<String, Object> legacyCreatePayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("commandId", CREATE_COMMAND);
        payload.put("sourceSystem", LEGACY_SOURCE);
        payload.put("deviceExternalCode", LEGACY_DEVICE);
        payload.put("title", "历史泵检维修");
        payload.put("description", "51b4b39 格式");
        payload.put("workType", "INSPECTION");
        payload.put("professional", "MECHANICAL");
        payload.put("plannedStart", START.toString());
        payload.put("plannedEnd", END.toString());
        payload.put("attachments", List.of("attachment-1"));
        return payload;
    }

    private static Map<String, Object> legacyTransitionPayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("commandId", TRANSITION_COMMAND);
        payload.put("externalWorkOrderId", EXTERNAL_ID);
        payload.put("expectedRemoteStatus", "REMOTE_CREATED");
        payload.put("parameters", Map.of("note", "legacy-note", "legacyExtra", 1));
        return payload;
    }

    private static Map<String, Object> newCreateArgs(String commandId) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("commandId", commandId);
        args.put("deviceExternalCode", "DEV-CURRENT");
        args.put("title", "新请求");
        args.put("description", "严格输入");
        args.put("workType", "INSPECTION");
        args.put("professional", "MECHANICAL");
        args.put("plannedStart", START.toString());
        args.put("plannedEnd", END.toString());
        args.put("attachments", List.of("1"));
        return args;
    }

    private static Map<String, Object> newTransitionArgs(String commandId) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("commandId", commandId);
        args.put("externalWorkOrderId", EXTERNAL_ID);
        args.put("expectedRemoteStatus", "REMOTE_CREATED");
        args.put("parameters", Map.of());
        return args;
    }

    private static EquipmentExternalMapping mapping() {
        EquipmentExternalMapping mapping = new EquipmentExternalMapping();
        mapping.setEquipmentId(41L);
        mapping.setSourceSystem(LEGACY_SOURCE);
        mapping.setExternalEquipmentCode(LEGACY_DEVICE);
        mapping.setEnabled(true);
        return mapping;
    }

    private static WorkOrderMirror historicalMirror() {
        WorkOrderMirror mirror = new WorkOrderMirror();
        mirror.setSourceSystem(LEGACY_SOURCE);
        mirror.setExternalWorkOrderId(EXTERNAL_ID);
        mirror.setDeviceExternalCode(LEGACY_DEVICE);
        return mirror;
    }

    private static WorkOrderView view(StandardWorkOrderStatus status, String commandId, String correlationId) {
        return new WorkOrderView(LEGACY_SOURCE, EXTERNAL_ID, LEGACY_DEVICE, "历史泵检维修", "历史描述",
                "INSPECTION", "MECHANICAL", START, END, List.of("attachment-1"), status,
                "REMOTE_" + status, TIME, commandId, correlationId, TIME);
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }
}
