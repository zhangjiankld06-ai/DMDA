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

/** 在独立事务中认领命令并保存远程结果，外部调用本身不由事务包裹。 */
@Service
public class WorkOrderResultRecorder {

    private static final Set<String> FAILURE_STATUSES = Set.of("FAILED", "UNKNOWN");

    private final WorkOrderCommandRepository commandRepo;
    private final WorkOrderMirrorRepository mirrorRepo;
    private final PlatformAuditService auditService;
    private final ObjectMapper objectMapper;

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
    public void recordObservation(String commandId, String remoteStatus) {
        WorkOrderCommand command = lockedExecuting(commandId);
        command.setRemoteStatusBefore(remoteStatus);
        commandRepo.save(command);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordSuccess(String commandId, WorkOrderResult result, WorkOrderView view) {
        WorkOrderCommand command = lockedExecuting(commandId);
        Map<String, Object> before = commandSnapshot(command);
        upsertMirror(view);
        command.setStatus("SUCCEEDED");
        command.setExternalWorkOrderId(result.externalWorkOrderId());
        command.setRemoteStatusAfter(result.remoteStatus());
        command.setCorrelationId(result.correlationId());
        command.setCompletedAt(result.observedAt());
        command.setErrorCode(null);
        command.setErrorMessage(null);
        commandRepo.save(command);
        auditService.audit("workorder", action(command), "work_order", result.externalWorkOrderId(),
                before, result, "SUCCESS", null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void synchronize(WorkOrderView view) {
        WorkOrderMirror existing = mirrorRepo.findBySourceSystemAndExternalWorkOrderId(
                view.sourceSystem(), view.externalWorkOrderId()).orElse(null);
        Map<String, Object> before = mirrorSnapshot(existing);
        upsertMirror(view);
        auditService.audit("workorder", "work_order.sync", "work_order", view.externalWorkOrderId(),
                before, view, "SUCCESS", null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String commandId, String status, String errorCode, String errorMessage) {
        if (!FAILURE_STATUSES.contains(status)) {
            throw new IllegalArgumentException("失败记录状态只允许 FAILED/UNKNOWN");
        }
        WorkOrderCommand command = commandRepo.findByCommandId(commandId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工单命令不存在：" + commandId));
        command = commandRepo.findByIdForUpdate(command.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工单命令不存在：" + commandId));
        if ("SUCCEEDED".equals(command.getStatus())) {
            return;
        }
        Map<String, Object> before = commandSnapshot(command);
        String sanitizedError = sanitizeError(errorMessage);
        command.setStatus(status);
        command.setErrorCode(errorCode);
        command.setErrorMessage(sanitizedError);
        command.setCompletedAt(LocalDateTime.now());
        commandRepo.save(command);
        String targetId = command.getExternalWorkOrderId() == null ? commandId : command.getExternalWorkOrderId();
        auditService.auditFailure("workorder", action(command), "work_order", targetId,
                before, commandSnapshot(command), sanitizedError);
    }

    private WorkOrderCommand lockedExecuting(String commandId) {
        WorkOrderCommand command = commandRepo.findByCommandId(commandId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工单命令不存在：" + commandId));
        command = commandRepo.findByIdForUpdate(command.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工单命令不存在：" + commandId));
        if (!"EXECUTING".equals(command.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "工单命令已结束：" + commandId);
        }
        return command;
    }

    private void upsertMirror(WorkOrderView view) {
        WorkOrderMirror mirror = mirrorRepo.findBySourceSystemAndExternalWorkOrderId(
                view.sourceSystem(), view.externalWorkOrderId()).orElseGet(WorkOrderMirror::new);
        if (mirror.getId() != null) {
            mirror.setVersion((mirror.getVersion() == null ? 0L : mirror.getVersion()) + 1);
        } else {
            mirror.setVersion(0L);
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
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("工单快照无法序列化", e);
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
        return snapshot;
    }

    private static Map<String, Object> mirrorSnapshot(WorkOrderMirror mirror) {
        if (mirror == null) return null;
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("externalWorkOrderId", mirror.getExternalWorkOrderId());
        snapshot.put("standardStatus", mirror.getStandardStatus());
        snapshot.put("remoteStatus", mirror.getRemoteStatus());
        snapshot.put("version", mirror.getVersion());
        return snapshot;
    }

    private static String sanitizeError(String message) {
        if (message == null || message.isBlank()) return "未知外部错误";
        String sanitized = message.replaceAll(
                "(?i)(authorization|cookie|token|password)\\s*[:=]\\s*[^,;\\s]+", "$1=[REDACTED]");
        return sanitized.length() <= 4000 ? sanitized : sanitized.substring(0, 4000);
    }
}
