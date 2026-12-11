package com.example.equipment.workorder.service;

import com.example.equipment.integration.workorder.dto.WorkOrderResult;
import com.example.equipment.integration.workorder.dto.WorkOrderView;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.workorder.entity.WorkOrderCommand;
import com.example.equipment.workorder.entity.WorkOrderMirror;
import com.example.equipment.workorder.repository.WorkOrderCommandRepository;
import com.example.equipment.workorder.repository.WorkOrderMirrorRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** 在独立事务中认领命令并保存远程结果，外部调用本身不由事务包裹。 */
@Service
public class WorkOrderResultRecorder {

    private static final Set<String> FAILURE_STATUSES = Set.of("FAILED", "UNKNOWN");
    private static final Set<String> RECOVERABLE_STATUSES = Set.of("EXECUTING", "UNKNOWN");

    private final WorkOrderCommandRepository commandRepo;
    private final WorkOrderMirrorRepository mirrorRepo;
    private final PlatformAuditService auditService;
    private final ObjectMapper objectMapper;
    private final ConcurrentMap<String, Object> mirrorLocks = new ConcurrentHashMap<>();

    public WorkOrderResultRecorder(WorkOrderCommandRepository commandRepo,
                                   WorkOrderMirrorRepository mirrorRepo,
                                   PlatformAuditService auditService,
                                   ObjectMapper objectMapper) {
        this.commandRepo = commandRepo;
        this.mirrorRepo = mirrorRepo;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public WorkOrderCommand createExecuting(WorkOrderCommand command) {
        return commandRepo.saveAndFlush(command);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public WorkOrderCommand lock(Long id) {
        return commandRepo.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工单命令不存在：" + id));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markWriteAttempted(String commandId) {
        WorkOrderCommand command = lockedCommand(commandId);
        requireStatus(command, "EXECUTING");
        command.setWriteAttempted(true);
        commandRepo.saveAndFlush(command);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordObservation(String commandId, String remoteStatus) {
        WorkOrderCommand command = lockedCommand(commandId);
        requireStatus(command, "EXECUTING");
        command.setRemoteStatusBefore(remoteStatus);
        commandRepo.save(command);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public WorkOrderResult recordSuccess(String commandId, WorkOrderResult result, WorkOrderView view) {
        WorkOrderCommand command = lockedCommand(commandId);
        if ("SUCCEEDED".equals(command.getStatus())) return snapshotResult(command);
        requireStatus(command, RECOVERABLE_STATUSES);
        Map<String, Object> before = commandSnapshot(command);
        upsertMirror(view);
        command.setStatus("SUCCEEDED");
        command.setExternalWorkOrderId(result.externalWorkOrderId());
        command.setRemoteStatusAfter(result.remoteStatus());
        command.setCorrelationId(result.correlationId());
        command.setCompletedAt(result.observedAt());
        command.setResultJson(toJson(result));
        command.setErrorCode(null);
        command.setErrorMessage(null);
        commandRepo.saveAndFlush(command);
        WorkOrderCommand persisted = commandRepo.findByCommandId(commandId)
                .orElseThrow(() -> new IllegalStateException("成功命令保存后无法重读：" + commandId));
        WorkOrderResult persistedResult = snapshotResult(persisted);
        auditService.audit("workorder", action(command), "work_order", persistedResult.externalWorkOrderId(),
                WorkOrderAuditSanitizer.sanitize(before), WorkOrderAuditSanitizer.sanitize(persistedResult),
                "SUCCESS", null);
        return persistedResult;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void synchronize(WorkOrderView view) {
        WorkOrderMirror existing = mirrorRepo.findBySourceSystemAndExternalWorkOrderId(
                view.sourceSystem(), view.externalWorkOrderId()).orElse(null);
        Map<String, Object> before = mirrorSnapshot(existing);
        boolean updated = upsertMirror(view);
        auditService.audit("workorder", "work_order.sync", "work_order", view.externalWorkOrderId(),
                WorkOrderAuditSanitizer.sanitize(before), WorkOrderAuditSanitizer.sanitize(view),
                updated ? "SUCCESS" : "STALE_IGNORED", null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String commandId, String status, String errorCode, String errorMessage) {
        recordInternal(commandId, status, errorCode, errorMessage, null, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordPostWriteUnknown(String commandId, WorkOrderResult written,
                                       String errorCode, String errorMessage) {
        recordInternal(commandId, "UNKNOWN", errorCode, errorMessage,
                written == null ? null : written.externalWorkOrderId(),
                written == null ? null : written.correlationId());
    }

    private void recordInternal(String commandId, String status, String errorCode, String errorMessage,
                                String externalWorkOrderId, String correlationId) {
        if (!FAILURE_STATUSES.contains(status)) {
            throw new IllegalArgumentException("失败记录状态只允许 FAILED/UNKNOWN");
        }
        WorkOrderCommand command = lockedCommand(commandId);
        if ("SUCCEEDED".equals(command.getStatus())) return;
        Map<String, Object> before = commandSnapshot(command);
        String sanitizedError = WorkOrderAuditSanitizer.sanitizeMessage(errorMessage);
        command.setStatus(status);
        if (externalWorkOrderId != null && !externalWorkOrderId.isBlank()) {
            command.setExternalWorkOrderId(externalWorkOrderId);
        }
        if (correlationId != null && !correlationId.isBlank()) command.setCorrelationId(correlationId);
        command.setErrorCode(errorCode);
        command.setErrorMessage(sanitizedError);
        command.setCompletedAt(LocalDateTime.now());
        commandRepo.save(command);
        String targetId = command.getExternalWorkOrderId() == null ? commandId : command.getExternalWorkOrderId();
        auditService.auditFailure("workorder", action(command), "work_order", targetId,
                WorkOrderAuditSanitizer.sanitize(before), WorkOrderAuditSanitizer.sanitize(commandSnapshot(command)),
                errorCode + ": " + sanitizedError);
    }

    private WorkOrderCommand lockedCommand(String commandId) {
        WorkOrderCommand command = commandRepo.findByCommandId(commandId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工单命令不存在：" + commandId));
        return commandRepo.findByIdForUpdate(command.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工单命令不存在：" + commandId));
    }

    private boolean upsertMirror(WorkOrderView view) {
        String key = view.sourceSystem() + "\n" + view.externalWorkOrderId();
        Object lock = mirrorLocks.computeIfAbsent(key, ignored -> new Object());
        synchronized (lock) {
            WorkOrderMirror mirror = mirrorRepo.findBySourceSystemAndExternalWorkOrderIdForUpdate(
                    view.sourceSystem(), view.externalWorkOrderId()).orElseGet(WorkOrderMirror::new);
            if (mirror.getId() != null && mirror.getLastSyncedAt() != null
                    && !view.observedAt().isAfter(mirror.getLastSyncedAt())) {
                return false;
            }
            mirror.setSourceSystem(view.sourceSystem());
            mirror.setExternalWorkOrderId(view.externalWorkOrderId());
            mirror.setStandardStatus(view.standardStatus());
            mirror.setRemoteStatus(view.remoteStatus());
            mirror.setTitle(view.title());
            mirror.setDeviceExternalCode(view.deviceExternalCode());
            mirror.setSnapshotJson(toJson(view));
            mirror.setLastSyncedAt(view.observedAt());
            mirrorRepo.save(mirror);
            return true;
        }
    }

    private WorkOrderResult snapshotResult(WorkOrderCommand command) {
        if (command.getResultJson() == null || command.getResultJson().isBlank()) {
            throw new IllegalStateException("成功命令缺少结果快照：" + command.getCommandId());
        }
        try {
            return objectMapper.readValue(command.getResultJson(), WorkOrderResult.class);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("成功命令结果快照无法读取：" + command.getCommandId(), error);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalArgumentException("工单快照无法序列化", error);
        }
    }

    private static void requireStatus(WorkOrderCommand command, String expected) {
        if (!expected.equals(command.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "工单命令状态不允许当前操作：" + command.getStatus());
        }
    }

    private static void requireStatus(WorkOrderCommand command, Set<String> allowed) {
        if (!allowed.contains(command.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "工单命令状态不允许当前操作：" + command.getStatus());
        }
    }

    private static String action(WorkOrderCommand command) {
        return "work_order." + command.getType().name().toLowerCase(Locale.ROOT);
    }

    private static Map<String, Object> commandSnapshot(WorkOrderCommand command) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("commandId", command.getCommandId());
        snapshot.put("type", command.getType());
        snapshot.put("status", command.getStatus());
        snapshot.put("externalWorkOrderId", command.getExternalWorkOrderId());
        snapshot.put("remoteStatusBefore", command.getRemoteStatusBefore());
        snapshot.put("remoteStatusAfter", command.getRemoteStatusAfter());
        snapshot.put("correlationId", command.getCorrelationId());
        snapshot.put("errorCode", command.getErrorCode());
        return snapshot;
    }

    private static Map<String, Object> mirrorSnapshot(WorkOrderMirror mirror) {
        if (mirror == null) return null;
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("externalWorkOrderId", mirror.getExternalWorkOrderId());
        snapshot.put("standardStatus", mirror.getStandardStatus());
        snapshot.put("remoteStatus", mirror.getRemoteStatus());
        snapshot.put("version", mirror.getVersion());
        snapshot.put("lastSyncedAt", mirror.getLastSyncedAt());
        return snapshot;
    }
}
