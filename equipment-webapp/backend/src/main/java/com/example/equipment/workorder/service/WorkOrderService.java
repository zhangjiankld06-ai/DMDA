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
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.example.equipment.integration.workorder.IntegrationException.Code.CONFLICT;
import static com.example.equipment.integration.workorder.IntegrationException.Code.UNAVAILABLE;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.CLOSED;
import static com.example.equipment.workorder.model.WorkOrderCommandType.CREATE;

/** 工单编排：远程平台是状态权威，本地只保存命令记录、镜像和审计。 */
@Service
public class WorkOrderService {

    private static final Set<String> CREATE_FIELDS = Set.of(
            "commandId", "agentActionId", "deviceExternalCode", "title", "description", "workType", "professional",
            "plannedStart", "plannedEnd", "attachments");
    private static final Set<String> TRANSITION_FIELDS = Set.of(
            "commandId", "agentActionId", "externalWorkOrderId", "expectedRemoteStatus", "parameters");
    private static final Set<String> QUERY_FIELDS = Set.of("deviceExternalCode", "standardStatus");
    private static final Map<WorkOrderCommandType, String> PERMISSIONS = Map.of(
            CREATE, "WORK_ORDER_CREATE",
            WorkOrderCommandType.ACCEPT, "WORK_ORDER_ACCEPT",
            WorkOrderCommandType.PROGRESS, "WORK_ORDER_PROGRESS",
            WorkOrderCommandType.COMPLETE, "WORK_ORDER_COMPLETE",
            WorkOrderCommandType.CLOSE, "WORK_ORDER_CLOSE");
    private static final Map<WorkOrderCommandType, Set<String>> TRANSITION_PARAMETER_FIELDS = Map.of(
            WorkOrderCommandType.ACCEPT, Set.of("assignee", "comment"),
            WorkOrderCommandType.PROGRESS, Set.of("feedback", "progressPercent", "hours"),
            WorkOrderCommandType.COMPLETE, Set.of("result", "actualFinish", "acceptanceComment"),
            WorkOrderCommandType.CLOSE, Set.of("closeComment"));
    private static final Set<String> STRING_PARAMETERS = Set.of(
            "assignee", "comment", "feedback", "result", "acceptanceComment", "closeComment");
    private static final List<String> UNRESOLVED_STATUSES = List.of("EXECUTING", "UNKNOWN");

    private final WorkOrderPort port;
    private final WorkOrderCommandRepository commandRepo;
    private final WorkOrderMirrorRepository mirrorRepo;
    private final EquipmentExternalMappingRepository mappingRepo;
    private final AttachmentRepository attachmentRepo;
    private final PlatformAccessService accessService;
    private final PlatformAuditService auditService;
    private final WorkOrderResultRecorder resultRecorder;
    private final WorkOrderStateMachine stateMachine = new WorkOrderStateMachine();
    private final ObjectMapper objectMapper;
    private final ObjectMapper canonicalMapper;
    private final String sourceSystem;
    private final boolean recoveryEnabled;

    public WorkOrderService(WorkOrderPort port,
                            WorkOrderCommandRepository commandRepo,
                            WorkOrderMirrorRepository mirrorRepo,
                            EquipmentExternalMappingRepository mappingRepo,
                            AttachmentRepository attachmentRepo,
                            PlatformAccessService accessService,
                            PlatformAuditService auditService,
                            WorkOrderResultRecorder resultRecorder,
                            ObjectMapper objectMapper,
                            @Value("${workorder.source-system:SIMULATED}") String sourceSystem,
                            @Value("${workorder.recovery.enabled:true}") boolean recoveryEnabled) {
        this.port = port;
        this.commandRepo = commandRepo;
        this.mirrorRepo = mirrorRepo;
        this.mappingRepo = mappingRepo;
        this.attachmentRepo = attachmentRepo;
        this.accessService = accessService;
        this.auditService = auditService;
        this.resultRecorder = resultRecorder;
        this.objectMapper = objectMapper;
        this.canonicalMapper = objectMapper.copy().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        if (sourceSystem == null || sourceSystem.isBlank()) {
            throw new IllegalArgumentException("workorder.source-system 不能为空");
        }
        this.sourceSystem = sourceSystem.trim();
        this.recoveryEnabled = recoveryEnabled;
    }

    public WorkOrderResult create(Map<String, Object> args) {
        CreateWorkOrderRequest request;
        try {
            WorkOrderAuditSanitizer.rejectSensitiveKeys(args);
            request = createRequest(args);
            accessService.requireAuthenticated();
            accessService.requirePermission(PERMISSIONS.get(CREATE));
        } catch (RuntimeException original) {
            auditFailure(auditCommandId(args), args, original, action(CREATE));
            throw original;
        }

        ClaimOutcome claim;
        try {
            claim = claim(CREATE, args, null, () -> {
                requireDeviceScope(request.deviceExternalCode());
                requireExistingAttachments(request.attachments());
            });
        } catch (RuntimeException original) {
            auditFailure(auditCommandId(args), args, original, action(CREATE));
            throw original;
        }
        if (claim.replayed() != null) {
            auditReplay(CREATE, claim.replayed());
            return claim.replayed();
        }
        WorkOrderCommand claimed = claim.command();

        try {
            resultRecorder.markWriteAttempted(claimed.getCommandId());
        } catch (RuntimeException original) {
            recordFailure(claimed, original, "FAILED");
            throw original;
        }
        WorkOrderResult written;
        try {
            written = port.create(request);
        } catch (RuntimeException original) {
            recordFailure(claimed, original, original instanceof IntegrationTimeoutException ? "UNKNOWN" : "FAILED");
            throw original;
        }

        try {
            requireWriteResult(written, request.commandId(), null);
            WorkOrderView remote = requireView(port.get(written.externalWorkOrderId()), written.externalWorkOrderId());
            if (!sourceSystem.equals(remote.sourceSystem())
                    || !request.deviceExternalCode().equals(remote.deviceExternalCode())) {
                throw new IntegrationException(UNAVAILABLE, "远程创建回读的设备或来源系统不一致");
            }
            requireTargetState(CREATE, remote);
            WorkOrderResult result = authoritativeResult(written, remote);
            return resultRecorder.recordSuccess(request.commandId(), result, remote);
        } catch (RuntimeException original) {
            recordPostWriteUnknown(claimed, written, original);
            throw original;
        }
    }

    public WorkOrderResult transition(WorkOrderCommandType type, Map<String, Object> args) {
        TransitionWorkOrderRequest request;
        try {
            if (type == null || type == CREATE) {
                throw new IllegalArgumentException("流转命令类型必须为 ACCEPT/PROGRESS/COMPLETE/CLOSE");
            }
            WorkOrderAuditSanitizer.rejectSensitiveKeys(args);
            request = transitionRequest(type, args);
            accessService.requireAuthenticated();
            accessService.requirePermission(PERMISSIONS.get(type));
        } catch (RuntimeException original) {
            auditFailure(auditCommandId(args), args, original, action(type));
            throw original;
        }

        ClaimOutcome claim;
        try {
            claim = claim(type, args, request.externalWorkOrderId(), () -> { });
        } catch (RuntimeException original) {
            auditFailure(auditCommandId(args), args, original, action(type));
            throw original;
        }
        if (claim.replayed() != null) {
            auditReplay(type, claim.replayed());
            return claim.replayed();
        }
        WorkOrderCommand claimed = claim.command();

        try {
            WorkOrderView before = requireView(port.get(request.externalWorkOrderId()), request.externalWorkOrderId());
            requireDeviceScope(before.deviceExternalCode());
            resultRecorder.recordObservation(request.commandId(), before.remoteStatus());
            requireExpectedAndAllowedState(type, request.expectedRemoteStatus(), before);
        } catch (RuntimeException original) {
            recordFailure(claimed, original, "FAILED");
            throw original;
        }

        try {
            resultRecorder.markWriteAttempted(claimed.getCommandId());
        } catch (RuntimeException original) {
            recordFailure(claimed, original, "FAILED");
            throw original;
        }
        WorkOrderResult written;
        try {
            written = executeTransition(type, request);
        } catch (RuntimeException original) {
            recordFailure(claimed, original, original instanceof IntegrationTimeoutException ? "UNKNOWN" : "FAILED");
            throw original;
        }

        try {
            requireWriteResult(written, request.commandId(), request.externalWorkOrderId());
            WorkOrderView remote = requireView(port.get(request.externalWorkOrderId()), request.externalWorkOrderId());
            requireTargetState(type, remote);
            WorkOrderResult result = authoritativeResult(written, remote);
            return resultRecorder.recordSuccess(request.commandId(), result, remote);
        } catch (RuntimeException original) {
            recordPostWriteUnknown(claimed, written, original);
            throw original;
        }
    }

    public List<WorkOrderView> query(Map<String, Object> args) {
        try {
            WorkOrderAuditSanitizer.rejectSensitiveKeys(args);
            WorkOrderQuery criteria = queryCriteria(args);
            accessService.requirePermission("WORK_ORDER_READ");
            PlatformUser user = accessService.requireAuthenticated();
            List<WorkOrderView> remote;
            if (user.hasRole("PLATFORM_ADMIN")) {
                remote = new ArrayList<>(port.query(criteria));
                remote.forEach(view -> {
                    requireView(view, null);
                    requireDeviceScope(view.deviceExternalCode());
                });
            } else {
                List<String> allowedDevices = mappingRepo.findBySourceSystemAndEnabledTrue(sourceSystem).stream()
                        .filter(mapping -> user.equipmentIds().contains(mapping.getEquipmentId()))
                        .map(EquipmentExternalMapping::getExternalEquipmentCode)
                        .distinct()
                        .sorted()
                        .toList();
                if (criteria.deviceExternalCode() != null && !allowedDevices.contains(criteria.deviceExternalCode())) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                            "无权限查询设备：" + criteria.deviceExternalCode());
                }
                remote = new ArrayList<>();
                if (criteria.deviceExternalCode() != null) {
                    remote.addAll(port.query(criteria));
                } else {
                    for (String device : allowedDevices) {
                        remote.addAll(port.query(new WorkOrderQuery(device, criteria.standardStatus())));
                    }
                }
                for (WorkOrderView view : remote) {
                    requireView(view, null);
                    if (!allowedDevices.contains(view.deviceExternalCode())) {
                        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "远程查询返回了越权设备");
                    }
                }
            }
            auditService.audit("workorder", "work_order.query", "work_order", null,
                    null, WorkOrderAuditSanitizer.sanitize(Map.of("count", remote.size())), "SUCCESS", null);
            return List.copyOf(remote);
        } catch (RuntimeException original) {
            auditFailure(null, args, original, "work_order.query");
            throw original;
        }
    }

    public WorkOrderView sync(String externalId) {
        try {
            if (externalId == null || externalId.isBlank()) {
                throw new IllegalArgumentException("目标工单 ID 不能为空");
            }
            accessService.requirePermission("WORK_ORDER_READ");
            WorkOrderView remote = requireView(port.get(externalId), externalId);
            requireDeviceScope(remote.deviceExternalCode());
            resultRecorder.synchronize(remote);
            return remote;
        } catch (RuntimeException original) {
            auditFailure(externalId, Map.of("externalWorkOrderId", externalId == null ? "" : externalId),
                    original, "work_order.sync");
            throw original;
        }
    }

    public Optional<WorkOrderResult> recover(String commandId) {
        return recoverWithAudit(commandId, true);
    }

    private Optional<WorkOrderResult> recoverWithAudit(String commandId, boolean explicit) {
        try {
            if (explicit) accessService.requirePermission("WORK_ORDER_READ");
            return recoverInternal(commandId, explicit);
        } catch (RuntimeException original) {
            auditFailure(commandId, Map.of("commandId", commandId == null ? "" : commandId),
                    original, "work_order.recover");
            throw original;
        }
    }

    private Optional<WorkOrderResult> recoverInternal(String commandId, boolean explicit) {
        if (commandId == null || commandId.isBlank()) throw new IllegalArgumentException("commandId 不能为空");
        WorkOrderCommand found = commandRepo.findByCommandId(commandId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工单命令不存在：" + commandId));
        RecoveryContext recovery = recoveryContext(found);
        if (recovery == null) return Optional.empty();
        if (explicit) requireDeviceScope(recovery.sourceSystem(), recovery.deviceExternalCode());
        if ("SUCCEEDED".equals(found.getStatus())) return Optional.of(snapshotResult(found));
        if (!UNRESOLVED_STATUSES.contains(found.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "只有 EXECUTING/UNKNOWN 命令需要恢复");
        }
        WorkOrderCommand command = resultRecorder.lock(found.getId());
        if ("SUCCEEDED".equals(command.getStatus())) return Optional.of(snapshotResult(command));
        if (!UNRESOLVED_STATUSES.contains(command.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "命令状态已变化，不能恢复：" + command.getStatus());
        }
        if (!Boolean.TRUE.equals(command.getWriteAttempted())) return Optional.empty();

        WorkOrderView remote = findRemoteForRecovery(command, recovery);
        if (remote == null || !recoveryAttributionMatches(command, remote, recovery)) return Optional.empty();
        requireTargetState(command.getType(), remote);
        String correlationId = command.getCorrelationId() == null || command.getCorrelationId().isBlank()
                ? remote.correlationId() : command.getCorrelationId();
        WorkOrderResult result = new WorkOrderResult(command.getCommandId(), remote.externalWorkOrderId(),
                remote.standardStatus(), remote.remoteStatus(), remote.observedAt(), correlationId);
        return Optional.of(resultRecorder.recordSuccess(command.getCommandId(), result, remote));
    }

    public List<WorkOrderResult> recoverUnresolved() {
        List<WorkOrderResult> recovered = new ArrayList<>();
        for (WorkOrderCommand command : commandRepo.findByStatusInOrderByCreatedAtAsc(UNRESOLVED_STATUSES)) {
            try {
                recoverWithAudit(command.getCommandId(), false).ifPresent(recovered::add);
            } catch (RuntimeException ignored) {
                // 系统恢复只读核查：单条失败保持 EXECUTING/UNKNOWN，继续扫描其他命令。
            }
        }
        return List.copyOf(recovered);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        if (recoveryEnabled) recoverUnresolved();
    }

    /** 仅供服务端已存储命令的授权、恢复和结果重放使用，不用于构造新的外部写请求。 */
    private RecoveryContext recoveryContext(WorkOrderCommand command) {
        Map<String, Object> stored = readPayload(command);
        if (command.getType() == CREATE) {
            String storedSource = stored.containsKey("sourceSystem")
                    ? storedString(stored, "sourceSystem") : sourceSystem;
            String device = storedString(stored, "deviceExternalCode");
            if (storedSource == null || device == null) return null;
            return new RecoveryContext(storedSource, device, storedString(stored, "title"));
        }
        String externalId = storedString(stored, "externalWorkOrderId");
        if (externalId == null || (command.getExternalWorkOrderId() != null
                && !command.getExternalWorkOrderId().equals(externalId))) return null;

        Optional<WorkOrderMirror> current = mirrorRepo.findBySourceSystemAndExternalWorkOrderId(sourceSystem, externalId);
        if (current.isPresent() && current.get().getDeviceExternalCode() != null
                && !current.get().getDeviceExternalCode().isBlank()) {
            return new RecoveryContext(sourceSystem, current.get().getDeviceExternalCode(), null);
        }
        List<WorkOrderMirror> matches = mirrorRepo.findByExternalWorkOrderId(externalId).stream()
                .filter(mirror -> mirror.getSourceSystem() != null && !mirror.getSourceSystem().isBlank())
                .filter(mirror -> mirror.getDeviceExternalCode() != null && !mirror.getDeviceExternalCode().isBlank())
                .toList();
        if (matches.size() != 1) return null;
        WorkOrderMirror mirror = matches.get(0);
        return new RecoveryContext(mirror.getSourceSystem(), mirror.getDeviceExternalCode(), null);
    }

    private WorkOrderView findRemoteForRecovery(WorkOrderCommand command, RecoveryContext recovery) {
        if (command.getExternalWorkOrderId() != null && !command.getExternalWorkOrderId().isBlank()) {
            return requireView(port.get(command.getExternalWorkOrderId()), command.getExternalWorkOrderId());
        }
        if (command.getType() != CREATE || recovery.title() == null) return null;
        LocalDateTime createdAt = command.getCreatedAt();
        WorkOrderQuery query = new WorkOrderQuery(recovery.deviceExternalCode(), null, command.getCommandId(),
                recovery.title(), createdAt == null ? null : createdAt.minusMinutes(5),
                createdAt == null ? null : createdAt.plusMinutes(5));
        List<WorkOrderView> matches = port.query(query).stream()
                .filter(view -> view != null && command.getCommandId().equals(view.commandId()))
                .filter(view -> recovery.sourceSystem().equals(view.sourceSystem()))
                .filter(view -> recovery.deviceExternalCode().equals(view.deviceExternalCode()))
                .filter(view -> recovery.title().equals(view.title()))
                .map(view -> requireView(view, null))
                .toList();
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private boolean recoveryAttributionMatches(WorkOrderCommand command, WorkOrderView remote,
                                               RecoveryContext recovery) {
        return command.getCommandId().equals(remote.commandId())
                && recovery.sourceSystem().equals(remote.sourceSystem())
                && recovery.deviceExternalCode().equals(remote.deviceExternalCode())
                && remote.correlationId() != null && !remote.correlationId().isBlank()
                && (command.getCorrelationId() == null || command.getCorrelationId().isBlank()
                || command.getCorrelationId().equals(remote.correlationId()));
    }

    private static String storedString(Map<String, Object> stored, String key) {
        if (!(stored.get(key) instanceof String value) || value.isBlank()) return null;
        return value.trim();
    }

    private ClaimOutcome claim(WorkOrderCommandType type, Map<String, Object> args,
                               String externalWorkOrderId, Runnable newCommandValidation) {
        String commandId = requiredString(args, "commandId", 36);
        WorkOrderCommand existing = commandRepo.findByCommandId(commandId).orElse(null);
        if (existing != null) return new ClaimOutcome(null, replayOrReject(existing, type));

        newCommandValidation.run();
        PlatformUser operator = accessService.requireAuthenticated();
        WorkOrderCommand command = new WorkOrderCommand();
        command.setCommandId(commandId);
        if (args.containsKey("agentActionId")) {
            command.setAgentActionId(requiredString(args, "agentActionId", 36));
        }
        command.setType(type);
        command.setOperatorId(operator.userId());
        command.setExternalWorkOrderId(externalWorkOrderId);
        command.setPayloadJson(canonicalJson(args));
        command.setStatus("EXECUTING");
        try {
            return new ClaimOutcome(resultRecorder.createExecuting(command), null);
        } catch (DataIntegrityViolationException duplicate) {
            WorkOrderCommand raced = commandRepo.findByCommandId(commandId)
                    .orElseThrow(() -> new IllegalStateException("工单命令唯一认领后无法读取：" + commandId, duplicate));
            return new ClaimOutcome(null, replayOrReject(raced, type));
        }
    }

    private WorkOrderResult replayOrReject(WorkOrderCommand existing, WorkOrderCommandType requestedType) {
        if (existing.getType() != requestedType) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "commandId 已用于其他命令类型");
        }
        WorkOrderCommand current = existing;
        if (!"SUCCEEDED".equals(current.getStatus())) current = resultRecorder.lock(current.getId());
        if (!"SUCCEEDED".equals(current.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "命令已处于 " + current.getStatus() + "，禁止自动重放外部写入");
        }
        authorizeStoredCommand(current);
        return snapshotResult(current);
    }

    private void authorizeStoredCommand(WorkOrderCommand command) {
        RecoveryContext recovery = recoveryContext(command);
        if (recovery == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "首次命令缺少可靠来源或设备归属，禁止重放");
        }
        requireDeviceScope(recovery.sourceSystem(), recovery.deviceExternalCode());
    }

    private WorkOrderResult snapshotResult(WorkOrderCommand command) {
        if (command.getResultJson() == null || command.getResultJson().isBlank()) {
            throw new IllegalStateException("成功工单命令缺少完整结果快照：" + command.getCommandId());
        }
        try {
            WorkOrderResult result = objectMapper.readValue(command.getResultJson(), WorkOrderResult.class);
            if (!command.getCommandId().equals(result.commandId())
                    || result.externalWorkOrderId() == null || result.externalWorkOrderId().isBlank()
                    || result.standardStatus() == null || result.remoteStatus() == null
                    || result.observedAt() == null || result.correlationId() == null || result.correlationId().isBlank()) {
                throw new IllegalStateException("成功工单命令的结果快照不完整：" + command.getCommandId());
            }
            return result;
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("成功工单命令的结果快照无法读取：" + command.getCommandId(), error);
        }
    }

    private WorkOrderResult executeTransition(WorkOrderCommandType type, TransitionWorkOrderRequest request) {
        return switch (type) {
            case ACCEPT -> port.accept(request);
            case PROGRESS -> port.progress(request);
            case COMPLETE -> port.complete(request);
            case CLOSE -> port.close(request);
            case CREATE -> throw new IllegalArgumentException("CREATE 不是流转命令");
        };
    }

    private void requireExpectedAndAllowedState(WorkOrderCommandType type, String expectedRemoteStatus,
                                                WorkOrderView current) {
        if (!expectedRemoteStatus.equals(current.remoteStatus())) {
            throw new IntegrationException(CONFLICT, "预期远程状态 " + expectedRemoteStatus
                    + " 与最新状态 " + current.remoteStatus() + " 不一致");
        }
        if (current.standardStatus() == CLOSED) throw new IntegrationException(CONFLICT, "已关闭工单禁止继续写入");
        try {
            stateMachine.requireTransition(type, current.standardStatus());
        } catch (IllegalStateException error) {
            throw new IntegrationException(CONFLICT, error.getMessage());
        }
    }

    private static void requireTargetState(WorkOrderCommandType type, WorkOrderView remote) {
        StandardWorkOrderStatus target = targetStatus(type);
        if (remote.standardStatus() != target) {
            throw new IntegrationException(CONFLICT, "远程回读未达到目标状态，预期 " + target
                    + "，实际 " + remote.standardStatus());
        }
    }

    private static StandardWorkOrderStatus targetStatus(WorkOrderCommandType type) {
        return switch (type) {
            case CREATE -> StandardWorkOrderStatus.CREATED;
            case ACCEPT -> StandardWorkOrderStatus.ACCEPTED;
            case PROGRESS -> StandardWorkOrderStatus.IN_PROGRESS;
            case COMPLETE -> StandardWorkOrderStatus.COMPLETED;
            case CLOSE -> StandardWorkOrderStatus.CLOSED;
        };
    }

    private static WorkOrderResult authoritativeResult(WorkOrderResult written, WorkOrderView remote) {
        return new WorkOrderResult(written.commandId(), remote.externalWorkOrderId(), remote.standardStatus(),
                remote.remoteStatus(), remote.observedAt(), written.correlationId());
    }

    private static void requireWriteResult(WorkOrderResult result, String commandId, String expectedExternalId) {
        if (result == null || !commandId.equals(result.commandId())
                || result.externalWorkOrderId() == null || result.externalWorkOrderId().isBlank()
                || result.correlationId() == null || result.correlationId().isBlank()) {
            throw new IntegrationException(UNAVAILABLE, "外部写入结果缺少命令号、目标 ID 或关联号");
        }
        if (expectedExternalId != null && !expectedExternalId.equals(result.externalWorkOrderId())) {
            throw new IntegrationException(UNAVAILABLE, "外部写入结果的目标工单 ID 不一致");
        }
    }

    private static WorkOrderView requireView(WorkOrderView view, String expectedExternalId) {
        if (view == null || view.sourceSystem() == null || view.sourceSystem().isBlank()
                || view.externalWorkOrderId() == null || view.externalWorkOrderId().isBlank()
                || view.deviceExternalCode() == null || view.deviceExternalCode().isBlank()
                || view.standardStatus() == null || view.remoteStatus() == null || view.remoteStatus().isBlank()
                || view.observedAt() == null) {
            throw new IntegrationException(UNAVAILABLE, "远程工单回读结果不完整");
        }
        if (expectedExternalId != null && !expectedExternalId.equals(view.externalWorkOrderId())) {
            throw new IntegrationException(UNAVAILABLE, "远程工单回读的目标 ID 不一致");
        }
        return view;
    }

    private void requireDeviceScope(String deviceExternalCode) {
        requireDeviceScope(sourceSystem, deviceExternalCode);
    }

    private void requireDeviceScope(String expectedSourceSystem, String deviceExternalCode) {
        EquipmentExternalMapping mapping = mappingRepo
                .findBySourceSystemAndExternalEquipmentCodeAndEnabledTrue(expectedSourceSystem, deviceExternalCode)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "无权限访问未启用或未映射的设备：" + deviceExternalCode));
        accessService.requireEquipmentRead(mapping.getEquipmentId());
    }

    private void requireExistingAttachments(List<String> attachments) {
        for (String attachment : attachments) {
            long id;
            try {
                id = Long.parseLong(attachment);
            } catch (NumberFormatException error) {
                throw new IllegalArgumentException("附件 ID 必须为整数：" + attachment, error);
            }
            if (id <= 0 || !attachmentRepo.existsById(id)) {
                throw new IllegalArgumentException("附件不存在：" + attachment);
            }
        }
    }

    private CreateWorkOrderRequest createRequest(Map<String, Object> args) {
        requireFields(args, CREATE_FIELDS);
        LocalDateTime plannedStart = requiredTime(args, "plannedStart");
        LocalDateTime plannedEnd = requiredTime(args, "plannedEnd");
        if (plannedStart.isAfter(plannedEnd)) throw new IllegalArgumentException("计划开始时间不得晚于计划结束时间");
        return new CreateWorkOrderRequest(
                requiredString(args, "commandId", 36), sourceSystem,
                requiredString(args, "deviceExternalCode", 128), requiredString(args, "title", 500),
                requiredString(args, "description", 4000), requiredString(args, "workType", 64),
                requiredString(args, "professional", 64), plannedStart, plannedEnd, stringList(args.get("attachments")));
    }

    private TransitionWorkOrderRequest transitionRequest(WorkOrderCommandType type, Map<String, Object> args) {
        requireFields(args, TRANSITION_FIELDS);
        if (!(args.get("parameters") instanceof Map<?, ?> parameterMap)) {
            throw new IllegalArgumentException("parameters 必须为对象");
        }
        validateTransitionParameters(type, parameterMap);
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameterMap.forEach((key, value) -> parameters.put(String.valueOf(key), value));
        return new TransitionWorkOrderRequest(requiredString(args, "commandId", 36),
                requiredString(args, "externalWorkOrderId", 128),
                requiredString(args, "expectedRemoteStatus", 128), Map.copyOf(parameters));
    }

    private void validateTransitionParameters(WorkOrderCommandType type, Map<?, ?> parameters) {
        Set<String> allowed = TRANSITION_PARAMETER_FIELDS.get(type);
        for (Map.Entry<?, ?> entry : parameters.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !allowed.contains(key)) {
                throw new IllegalArgumentException("未声明的流转参数字段：" + entry.getKey());
            }
            Object value = entry.getValue();
            if (STRING_PARAMETERS.contains(key)) requireParameterString(key, value);
            if ("actualFinish".equals(key)) parseParameterTime(value);
            if ("progressPercent".equals(key)) requireNumber(key, value, 0, 100);
            if ("hours".equals(key)) requireNumber(key, value, 0, Double.MAX_VALUE);
        }
    }

    private static void requireParameterString(String key, Object value) {
        if (!(value instanceof String text) || text.isBlank() || text.length() > 4000) {
            throw new IllegalArgumentException(key + " 必须为长度合法的非空字符串");
        }
    }

    private static void parseParameterTime(Object value) {
        if (!(value instanceof String text)) throw new IllegalArgumentException("actualFinish 必须为 ISO 本地时间");
        try {
            LocalDateTime.parse(text);
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException("actualFinish 必须为 ISO 本地时间", error);
        }
    }

    private static void requireNumber(String key, Object value, double minimum, double maximum) {
        if (!(value instanceof Number number)) throw new IllegalArgumentException(key + " 必须为数字");
        double numberValue = number.doubleValue();
        if (!Double.isFinite(numberValue) || numberValue < minimum || numberValue > maximum) {
            throw new IllegalArgumentException(key + " 超出允许范围");
        }
    }

    private WorkOrderQuery queryCriteria(Map<String, Object> args) {
        requireFields(args, QUERY_FIELDS);
        String deviceCode = args.containsKey("deviceExternalCode")
                ? requiredString(args, "deviceExternalCode", 128) : null;
        StandardWorkOrderStatus status = null;
        if (args.containsKey("standardStatus")) {
            String value = requiredString(args, "standardStatus", 32);
            try {
                status = StandardWorkOrderStatus.valueOf(value);
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("未知标准工单状态：" + value, error);
            }
        }
        return new WorkOrderQuery(deviceCode, status);
    }

    private static void requireFields(Map<String, Object> args, Set<String> allowed) {
        if (args == null) throw new IllegalArgumentException("工单参数不能为空");
        for (String key : args.keySet()) {
            if (!allowed.contains(key)) throw new IllegalArgumentException("未声明的工单参数字段：" + key);
        }
    }

    private static String requiredString(Map<String, Object> args, String key, int maxLength) {
        Object value = args.get(key);
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(key + " 必须为非空字符串");
        }
        String trimmed = text.trim();
        if (trimmed.length() > maxLength) throw new IllegalArgumentException(key + " 长度超过限制");
        return trimmed;
    }

    private static LocalDateTime requiredTime(Map<String, Object> args, String key) {
        String value = requiredString(args, key, 64);
        try {
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException(key + " 必须为 ISO 本地时间", error);
        }
    }

    private static List<String> stringList(Object value) {
        if (value == null) return List.of();
        if (!(value instanceof List<?> values)) throw new IllegalArgumentException("attachments 必须为字符串数组");
        return values.stream().map(item -> {
            if (!(item instanceof String text) || text.isBlank()) {
                throw new IllegalArgumentException("attachments 只能包含非空附件 ID");
            }
            return text.trim();
        }).toList();
    }

    private Map<String, Object> readPayload(WorkOrderCommand command) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> payload = objectMapper.readValue(command.getPayloadJson(), Map.class);
            return payload;
        } catch (Exception error) {
            throw new IllegalStateException("首次命令参数无法读取：" + command.getCommandId(), error);
        }
    }

    private String canonicalJson(Object value) {
        try {
            return canonicalMapper.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalArgumentException("工单参数无法规范化", error);
        }
    }

    private void recordFailure(WorkOrderCommand command, RuntimeException original, String status) {
        String message = original.getMessage() == null ? original.getClass().getSimpleName() : original.getMessage();
        try {
            resultRecorder.record(command.getCommandId(), status, errorCode(original), message);
        } catch (RuntimeException recorderError) {
            original.addSuppressed(recorderError);
        }
    }

    private void recordPostWriteUnknown(WorkOrderCommand command, WorkOrderResult written, RuntimeException original) {
        String message = original.getMessage() == null ? original.getClass().getSimpleName() : original.getMessage();
        try {
            resultRecorder.recordPostWriteUnknown(command.getCommandId(), written, errorCode(original), message);
        } catch (RuntimeException recorderError) {
            original.addSuppressed(recorderError);
        }
    }

    private void auditFailure(String targetId, Map<String, Object> args, RuntimeException original, String action) {
        try {
            String message = original.getMessage() == null ? original.getClass().getSimpleName() : original.getMessage();
            auditService.auditFailure("workorder", action, "work_order", targetId, null,
                    WorkOrderAuditSanitizer.sanitize(args),
                    errorCode(original) + ": " + WorkOrderAuditSanitizer.sanitizeMessage(message));
        } catch (RuntimeException auditError) {
            original.addSuppressed(auditError);
        }
    }

    private void auditReplay(WorkOrderCommandType type, WorkOrderResult result) {
        auditService.audit("workorder", action(type), "work_order", result.externalWorkOrderId(), null,
                WorkOrderAuditSanitizer.sanitize(Map.of("replayed", true, "result", result)), "SUCCESS", null);
    }

    private static String errorCode(RuntimeException error) {
        if (error instanceof IntegrationException integration) return integration.code().name();
        if (error instanceof ResponseStatusException response) {
            if (response.getStatusCode() == HttpStatus.FORBIDDEN) return "PERMISSION_DENIED";
            if (response.getStatusCode() == HttpStatus.CONFLICT) return "CONFLICT";
            if (response.getStatusCode() == HttpStatus.NOT_FOUND) return "NOT_FOUND";
            return "VALIDATION";
        }
        if (error instanceof IllegalArgumentException) return "VALIDATION";
        return "UNAVAILABLE";
    }

    private static String auditCommandId(Map<String, Object> args) {
        if (args == null || !(args.get("commandId") instanceof String value) || value.isBlank()) return null;
        return value.trim();
    }

    private static String action(WorkOrderCommandType type) {
        return "work_order." + (type == null ? "transition" : type.name().toLowerCase(Locale.ROOT));
    }

    private record RecoveryContext(String sourceSystem, String deviceExternalCode, String title) {
    }

    private record ClaimOutcome(WorkOrderCommand command, WorkOrderResult replayed) {
    }
}
