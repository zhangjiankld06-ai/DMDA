package com.example.equipment.agent;

import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.identity.PlatformUser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class AgentPendingActionService {

    private static final long TTL_MINUTES = 5;

    private final AgentPendingActionRepository repository;
    private final PlatformAccessService accessService;
    private final PlatformAuditService auditService;
    private final ObjectMapper canonicalMapper;

    public AgentPendingActionService(AgentPendingActionRepository repository, ObjectMapper objectMapper,
                                     PlatformAccessService accessService, PlatformAuditService auditService) {
        this.repository = repository;
        this.accessService = accessService;
        this.auditService = auditService;
        this.canonicalMapper = objectMapper.copy().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    @Transactional
    public AgentPendingAction createPending(String sessionId, AgentToolSpec spec, Map<String, Object> args) {
        PlatformUser user = accessService.requireAuthenticated();
        if (!spec.write() || "SERVER_PROPOSAL".equals(spec.confirmationPolicy())) {
            throw new IllegalArgumentException("该工具不使用通用待执行操作：" + spec.name());
        }
        LocalDateTime now = LocalDateTime.now();
        for (AgentPendingAction existing : repository.findBySessionIdAndStatus(sessionId, "PENDING")) {
            if (existing.getExpiresAt().isAfter(now)) {
                throw new IllegalStateException("当前会话已有待确认操作，请先确认或取消：" + existing.getId());
            }
            existing.setStatus("EXPIRED");
            repository.save(existing);
        }

        String argsJson = canonicalJson(args == null ? Map.of() : args);
        AgentPendingAction action = new AgentPendingAction();
        action.setId(UUID.randomUUID().toString());
        action.setSessionId(sessionId);
        action.setUserId(user.userId());
        action.setToolName(spec.name());
        action.setArgsJson(argsJson);
        action.setArgsHash(sha256(argsJson));
        action.setSummary(spec.purpose() + "；参数：" + argsJson);
        action.setStatus("PENDING");
        action.setCreatedAt(now);
        action.setExpiresAt(now.plusMinutes(TTL_MINUTES));
        repository.save(action);
        auditService.audit("agent", spec.name() + ".submit", "pending_action", action.getId(),
                null, Map.of("tool", spec.name(), "args", argsJson), "PENDING_CONFIRMATION", null);
        return action;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AgentPendingAction claim(String sessionId, String actionId, String userId) {
        AgentPendingAction action = lockedAndOwned(sessionId, actionId, userId);
        requirePending(action);
        requireNotExpired(action);
        requireIntactParameters(action);
        AgentToolSpec spec = AgentToolPolicy.of(action.getToolName());
        if ("SERVER_PROPOSAL".equals(spec.confirmationPolicy())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "模板方案必须使用模板确认入口");
        }
        accessService.requirePermission(spec.permission());
        action.setStatus("EXECUTING");
        action.setConsumedAt(LocalDateTime.now());
        repository.save(action);
        return action;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void completeSuccess(String actionId) {
        AgentPendingAction action = requireExecuting(actionId);
        action.setStatus("SUCCEEDED");
        repository.save(action);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void completeFailure(String actionId) {
        AgentPendingAction action = requireExecuting(actionId);
        action.setStatus("FAILED");
        repository.save(action);
    }

    private AgentPendingAction requireExecuting(String actionId) {
        AgentPendingAction action = repository.findByIdForUpdate(actionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "待确认操作不存在"));
        if (!"EXECUTING".equals(action.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "操作不在执行中，不能重复完成");
        }
        return action;
    }

    @Transactional
    public AgentPendingAction cancel(String sessionId, String actionId, String userId) {
        AgentPendingAction action = lockedAndOwned(sessionId, actionId, userId);
        requirePending(action);
        requireNotExpired(action);
        action.setStatus("CANCELLED");
        repository.save(action);
        auditService.audit("agent", action.getToolName() + ".cancel", "pending_action", actionId,
                Map.of("status", "PENDING"), Map.of("status", "CANCELLED"), "CANCELLED", null);
        return action;
    }

    @Transactional
    public void cancelAllForSession(String sessionId, String userId) {
        if (sessionId == null || sessionId.isBlank()) return;
        List<AgentPendingAction> pending = repository.findBySessionIdAndStatus(sessionId, "PENDING");
        for (AgentPendingAction action : pending) {
            if (!action.getUserId().equals(userId)) continue;
            action.setStatus("CANCELLED");
            repository.save(action);
            auditService.audit("agent", action.getToolName() + ".cancel", "pending_action", action.getId(),
                    Map.of("status", "PENDING"), Map.of("status", "CANCELLED", "reason", "NEW_SESSION"),
                    "CANCELLED", null);
        }
    }

    public Map<String, Object> response(AgentPendingAction action) {
        return Map.of(
                "id", action.getId(),
                "sessionId", action.getSessionId(),
                "tool", action.getToolName(),
                "args", readArgs(action),
                "summary", action.getSummary(),
                "expiresAt", action.getExpiresAt());
    }

    public Map<String, Object> readArgs(AgentPendingAction action) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> args = canonicalMapper.readValue(action.getArgsJson(), Map.class);
            return args;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("待确认操作参数无法读取", e);
        }
    }

    private AgentPendingAction lockedAndOwned(String sessionId, String actionId, String userId) {
        AgentPendingAction action = repository.findByIdForUpdate(actionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "待确认操作不存在"));
        if (!action.getSessionId().equals(sessionId) || !action.getUserId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "待确认操作不属于当前会话或用户");
        }
        return action;
    }

    private void requirePending(AgentPendingAction action) {
        if (!"PENDING".equals(action.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "待确认操作已处理或已取消");
        }
    }

    private void requireNotExpired(AgentPendingAction action) {
        if (!action.getExpiresAt().isAfter(LocalDateTime.now())) {
            action.setStatus("EXPIRED");
            repository.save(action);
            throw new ResponseStatusException(HttpStatus.GONE, "待确认操作已过期");
        }
    }

    private void requireIntactParameters(AgentPendingAction action) {
        if (!sha256(action.getArgsJson()).equals(action.getArgsHash())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "待确认操作参数校验失败");
        }
    }

    private String canonicalJson(Object value) {
        try {
            return canonicalMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("工具参数无法规范化", e);
        }
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
