package com.example.equipment.platform.audit;

import com.example.equipment.platform.identity.PlatformIdentityProvider;
import com.example.equipment.platform.identity.PlatformUser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PlatformAuditService {

    private final PlatformIdentityProvider identityProvider;
    private final PlatformAuditLogRepository repository;
    private final ObjectMapper objectMapper;

    @Transactional
    public void audit(String module, String action, String targetType, String targetId,
                      Object before, Object after, String result, String error) {
        PlatformUser actor = identityProvider.currentUser();
        PlatformAuditLog log = new PlatformAuditLog();
        log.setActorId(actor.userId());
        log.setActorName(actor.displayName());
        log.setActorRolesJson(toJson(actor.roles()));
        log.setModule(module);
        log.setAction(action);
        log.setTargetType(targetType);
        log.setTargetId(targetId);
        log.setBeforeJson(toJson(before));
        log.setAfterJson(toJson(after));
        log.setResult(result);
        log.setError(error);
        log.setRequestId(UUID.randomUUID().toString());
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
