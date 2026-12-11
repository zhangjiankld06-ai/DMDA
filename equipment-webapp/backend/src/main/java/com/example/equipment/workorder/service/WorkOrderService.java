package com.example.equipment.workorder.service;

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
import com.example.equipment.workorder.model.StandardWorkOrderStatus;
import com.example.equipment.workorder.model.WorkOrderCommandType;
import com.example.equipment.workorder.repository.WorkOrderCommandRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.example.equipment.integration.workorder.IntegrationException.Code.CONFLICT;
import static com.example.equipment.integration.workorder.IntegrationException.Code.UNAVAILABLE;
import static com.example.equipment.workorder.model.StandardWorkOrderStatus.CLOSED;
import static com.example.equipment.workorder.model.WorkOrderCommandType.CREATE;

/** 工单编排：远程平台是状态权威，本地只保存命令记录、镜像和审计。 */
@Service
public class WorkOrderService {

    private static final Set<String> CREATE_FIELDS = Set.of(
            "commandId", "sourceSystem", "deviceExternalCode", "title", "description",
            "workType", "professional", "plannedStart", "plannedEnd", "attachments");
    private static final Set<String> TRANSITION_FIELDS = Set.of(
            "commandId", "externalWorkOrderId", "expectedRemoteStatus", "parameters");
    private static final Set<String> QUERY_FIELDS = Set.of("deviceExternalCode", "standardStatus");
    private static final Map<WorkOrderCommandType, String> PERMISSIONS = Map.of(
            CREATE, "WORK_ORDER_CREATE",
            WorkOrderCommandType.ACCEPT, "WORK_ORDER_ACCEPT",
            WorkOrderCommandType.PROGRESS, "WORK_ORDER_PROGRESS",
            WorkOrderCommandType.COMPLETE, "WORK_ORDER_COMPLETE",
            WorkOrderCommandType.CLOSE, "WORK_ORDER_CLOSE");

    private final WorkOrderPort port;
    private final WorkOrderCommandRepository commandRepo;
    private final EquipmentExternalMappingRepository mappingRepo;
    private final PlatformAccessService accessService;
    private final PlatformAuditService auditService;
    private final WorkOrderResultRecorder resultRecorder;
    private final WorkOrderStateMachine stateMachine = new WorkOrderStateMachine();
    private final ObjectMapper canonicalMapper;

    public WorkOrderService(WorkOrderPort port,
                            WorkOrderCommandRepository commandRepo,
                            EquipmentExternalMappingRepository mappingRepo,
                            PlatformAccessService accessService,
                            PlatformAuditService auditService,
                            WorkOrderResultRecorder resultRecorder,
                            ObjectMapper objectMapper) {
        this.port = port;
        this.commandRepo = commandRepo;
        this.mappingRepo = mappingRepo;
        this.accessService = accessService;
        this.auditService = auditService;
        this.resultRecorder = resultRecorder;
        this.canonicalMapper = objectMapper.copy().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    public WorkOrderResult create(Map<String, Object> args) {
        WorkOrderCommand claimed = null;
        try {
            CreateWorkOrderRequest request = createRequest(args);
            PlatformUser operator = accessService.requireAuthenticated();
            accessService.requirePermission(PERMISSIONS.get(CREATE));
            requireDeviceScope(request.sourceSystem(), request.deviceExternalCode());

            ClaimOutcome claim = claim(CREATE, args, operator, null);
            if (claim.replayed() != null) {
                auditReplay(CREATE, claim.replayed());
                return claim.replayed();
            }
            claimed = claim.command();

            WorkOrderResult written = port.create(request);
            requireWriteResult(written, request.commandId(), null);
            WorkOrderView remote = requireView(port.get(written.externalWorkOrderId()), written.externalWorkOrderId());
            if (!request.sourceSystem().equals(remote.sourceSystem())
                    || !request.deviceExternalCode().equals(remote.deviceExternalCode())) {
                throw new IntegrationException(UNAVAILABLE, "远程创建回读的设备或来源系统不一致");
            }
            WorkOrderResult result = authoritativeResult(written, remote);
            resultRecorder.recordSuccess(request.commandId(), result, remote);
            return result;
        } catch (RuntimeException original) {
            if (claimed == null) {
                auditFailure(CREATE, auditCommandId(args), args, original);
            } else {
                recordFailure(claimed.getCommandId(), original);
            }
            throw original;
        }
    }

    public WorkOrderResult transition(WorkOrderCommandType type, Map<String, Object> args) {
        WorkOrderCommand claimed = null;
        try {
            if (type == null || type == CREATE) {
                throw new IllegalArgumentException("流转命令类型必须为 ACCEPT/PROGRESS/COMPLETE/CLOSE");
            }
            TransitionWorkOrderRequest request = transitionRequest(args);
            PlatformUser operator = accessService.requireAuthenticated();
            accessService.requirePermission(PERMISSIONS.get(type));

            ClaimOutcome claim = claim(type, args, operator, request.externalWorkOrderId());
            if (claim.replayed() != null) {
                auditReplay(type, claim.replayed());
                return claim.replayed();
            }
            claimed = claim.command();

            WorkOrderView before = requireView(port.get(request.externalWorkOrderId()), request.externalWorkOrderId());
            requireDeviceScope(before.sourceSystem(), before.deviceExternalCode());
            resultRecorder.recordObservation(request.commandId(), before.remoteStatus());
            requireExpectedAndAllowedState(type, request.expectedRemoteStatus(), before);

            WorkOrderResult written = executeTransition(type, request);
            requireWriteResult(written, request.commandId(), request.externalWorkOrderId());
            WorkOrderView remote = requireView(port.get(request.externalWorkOrderId()), request.externalWorkOrderId());
            WorkOrderResult result = authoritativeResult(written, remote);
            resultRecorder.recordSuccess(request.commandId(), result, remote);
            return result;
        } catch (RuntimeException original) {
            if (claimed == null) {
                auditFailure(type, auditCommandId(args), args, original);
            } else {
                recordFailure(claimed.getCommandId(), original);
            }
            throw original;
        }
    }

    public List<WorkOrderView> query(Map<String, Object> args) {
        try {
            WorkOrderQuery criteria = queryCriteria(args);
            accessService.requirePermission("WORK_ORDER_READ");
            List<WorkOrderView> remote = port.query(criteria).stream()
                    .map(view -> requireView(view, null))
                    .peek(view -> requireDeviceScope(view.sourceSystem(), view.deviceExternalCode()))
                    .toList();
            auditService.audit("workorder", "work_order.query", "work_order", null,
                    null, Map.of("count", remote.size()), "SUCCESS", null);
            return remote;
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
            requireDeviceScope(remote.sourceSystem(), remote.deviceExternalCode());
            resultRecorder.synchronize(remote);
            return remote;
        } catch (RuntimeException original) {
            auditFailure(externalId, Map.of("externalWorkOrderId", externalId == null ? "" : externalId),
                    original, "work_order.sync");
            throw original;
        }
    }

    private ClaimOutcome claim(WorkOrderCommandType type, Map<String, Object> args,
                               PlatformUser operator, String externalWorkOrderId) {
        String commandId = requiredString(args, "commandId", 36);
        WorkOrderCommand existing = commandRepo.findByCommandId(commandId).orElse(null);
        if (existing != null) {
            return new ClaimOutcome(null, replayOrReject(existing));
        }

        WorkOrderCommand command = new WorkOrderCommand();
        command.setCommandId(commandId);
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
            return new ClaimOutcome(null, replayOrReject(raced));
        }
    }

    private WorkOrderResult replayOrReject(WorkOrderCommand existing) {
        WorkOrderCommand current = existing;
        if (!"SUCCEEDED".equals(current.getStatus())) {
            if (current.getId() == null) {
                throw new IllegalStateException("工单命令缺少持久化 ID：" + current.getCommandId());
            }
            current = resultRecorder.lock(current.getId());
        }
        if (!"SUCCEEDED".equals(current.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "命令已处于 " + current.getStatus() + "，禁止自动重放外部写入");
        }
        if (current.getCompletedAt() == null || current.getRemoteStatusAfter() == null
                || current.getCorrelationId() == null || current.getCorrelationId().isBlank()
                || current.getExternalWorkOrderId() == null || current.getExternalWorkOrderId().isBlank()) {
            throw new IllegalStateException("成功工单命令的结果记录不完整：" + current.getCommandId());
        }
        return new WorkOrderResult(current.getCommandId(), current.getExternalWorkOrderId(),
                standardStatus(current.getType()), current.getRemoteStatusAfter(),
                current.getCompletedAt(), current.getCorrelationId());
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

    private void requireExpectedAndAllowedState(WorkOrderCommandType type,
                                                String expectedRemoteStatus,
                                                WorkOrderView current) {
        if (!expectedRemoteStatus.equals(current.remoteStatus())) {
            throw new IntegrationException(CONFLICT, "预期远程状态 " + expectedRemoteStatus
                    + " 与最新状态 " + current.remoteStatus() + " 不一致");
        }
        if (current.standardStatus() == CLOSED) {
            throw new IntegrationException(CONFLICT, "已关闭工单禁止继续写入");
        }
        try {
            stateMachine.requireTransition(type, current.standardStatus());
        } catch (IllegalStateException error) {
            throw new IntegrationException(CONFLICT, error.getMessage());
        }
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

    private void requireDeviceScope(String sourceSystem, String deviceExternalCode) {
        EquipmentExternalMapping mapping = mappingRepo
                .findBySourceSystemAndExternalEquipmentCodeAndEnabledTrue(sourceSystem, deviceExternalCode)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "无权限访问未启用或未映射的设备：" + deviceExternalCode));
        accessService.requireEquipmentRead(mapping.getEquipmentId());
    }

    private CreateWorkOrderRequest createRequest(Map<String, Object> args) {
        requireFields(args, CREATE_FIELDS);
        LocalDateTime plannedStart = requiredTime(args, "plannedStart");
        LocalDateTime plannedEnd = requiredTime(args, "plannedEnd");
        if (plannedStart.isAfter(plannedEnd)) {
            throw new IllegalArgumentException("计划开始时间不得晚于计划结束时间");
        }
        return new CreateWorkOrderRequest(
                requiredString(args, "commandId", 36),
                requiredString(args, "sourceSystem", 64),
                requiredString(args, "deviceExternalCode", 128),
                requiredString(args, "title", 500),
                requiredString(args, "description", 4000),
                requiredString(args, "workType", 64),
                requiredString(args, "professional", 64),
                plannedStart,
                plannedEnd,
                stringList(args.get("attachments")));
    }

    private TransitionWorkOrderRequest transitionRequest(Map<String, Object> args) {
        requireFields(args, TRANSITION_FIELDS);
        Object parameters = args.get("parameters");
        if (!(parameters instanceof Map<?, ?> parameterMap)) {
            throw new IllegalArgumentException("parameters 必须为对象");
        }
        Map<String, Object> copiedParameters = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : parameterMap.entrySet()) {
            if (!(entry.getKey() instanceof String key) || key.isBlank()) {
                throw new IllegalArgumentException("parameters 的字段名必须为非空字符串");
            }
            copiedParameters.put(key, entry.getValue());
        }
        return new TransitionWorkOrderRequest(
                requiredString(args, "commandId", 36),
                requiredString(args, "externalWorkOrderId", 128),
                requiredString(args, "expectedRemoteStatus", 128),
                Map.copyOf(copiedParameters));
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

    private String canonicalJson(Object value) {
        try {
            return canonicalMapper.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalArgumentException("工单参数无法规范化", error);
        }
    }

    private void recordFailure(String commandId, RuntimeException original) {
        String status = original instanceof IntegrationTimeoutException ? "UNKNOWN" : "FAILED";
        String message = original.getMessage() == null ? original.getClass().getSimpleName() : original.getMessage();
        try {
            resultRecorder.record(commandId, status, errorCode(original), message);
        } catch (RuntimeException recorderError) {
            original.addSuppressed(recorderError);
        }
    }

    private void auditFailure(WorkOrderCommandType type, String commandId,
                              Map<String, Object> args, RuntimeException original) {
        auditFailure(commandId, args, original, action(type));
    }

    private void auditFailure(String targetId, Map<String, Object> args,
                              RuntimeException original, String action) {
        try {
            auditService.auditFailure("workorder", action, "work_order", targetId,
                    null, args, original.getMessage() == null ? original.getClass().getSimpleName() : original.getMessage());
        } catch (RuntimeException auditError) {
            original.addSuppressed(auditError);
        }
    }

    private void auditReplay(WorkOrderCommandType type, WorkOrderResult result) {
        auditService.audit("workorder", action(type), "work_order", result.externalWorkOrderId(),
                null, Map.of("replayed", true, "result", result), "SUCCESS", null);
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
        if (error instanceof IllegalStateException) return "CONFLICT";
        return "UNAVAILABLE";
    }

    private static String auditCommandId(Map<String, Object> args) {
        if (args == null || !(args.get("commandId") instanceof String value) || value.isBlank()) return null;
        return value.trim();
    }

    private static String action(WorkOrderCommandType type) {
        return "work_order." + (type == null ? "transition" : type.name().toLowerCase(Locale.ROOT));
    }

    private static StandardWorkOrderStatus standardStatus(WorkOrderCommandType type) {
        return switch (type) {
            case CREATE -> StandardWorkOrderStatus.CREATED;
            case ACCEPT -> StandardWorkOrderStatus.ACCEPTED;
            case PROGRESS -> StandardWorkOrderStatus.IN_PROGRESS;
            case COMPLETE -> StandardWorkOrderStatus.COMPLETED;
            case CLOSE -> StandardWorkOrderStatus.CLOSED;
        };
    }

    private record ClaimOutcome(WorkOrderCommand command, WorkOrderResult replayed) {
    }
}
