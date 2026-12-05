package com.example.equipment.platform.audit;

import com.example.equipment.platform.identity.PlatformIdentityProvider;
import com.example.equipment.platform.identity.PlatformUser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class PlatformAuditService {

    private final PlatformIdentityProvider identityProvider;
    private final PlatformAuditLogRepository repository;
    private final ObjectMapper objectMapper;
    private final PlatformRequestContext requestContext;

    @Transactional(propagation = Propagation.REQUIRED)
    public void audit(String module, String action, String targetType, String targetId,
                      Object before, Object after, String result, String error) {
        writeAudit(module, action, targetType, targetId, before, after, result, error);
    }

    /** 业务失败后调用，以独立事务保存失败原因，不随原业务事务回滚。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void auditFailure(String module, String action, String targetType, String targetId,
                             Object before, Object after, String error) {
        writeAudit(module, action, targetType, targetId, before, after, "FAILURE", error);
    }

    private void writeAudit(String module, String action, String targetType, String targetId,
                            Object before, Object after, String result, String error) {
        PlatformUser actor = identityProvider.currentUser();
        boolean anonymous = actor == null || actor.userId() == null || actor.userId().isBlank()
                || "anonymous".equalsIgnoreCase(actor.userId());
        PlatformAuditLog log = new PlatformAuditLog();
        log.setActorId(anonymous ? "anonymous" : actor.userId());
        log.setActorName(anonymous ? "anonymous/system" : actor.displayName());
        log.setActorRolesJson(toJson(anonymous ? java.util.Set.of() : actor.roles()));
        log.setModule(module);
        log.setAction(action);
        log.setTargetType(targetType);
        log.setTargetId(targetId);
        log.setBeforeJson(toJson(before));
        log.setAfterJson(toJson(after));
        log.setResult(result);
        log.setError(error);
        log.setRequestId(requestContext.currentRequestId());
        log.setCreatedAt(LocalDateTime.now());
        repository.save(log);
    }

    private String toJson(Object value) {
        if (value == null) return null;
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("审计内容无法序列化", e);
        }
    }
}
