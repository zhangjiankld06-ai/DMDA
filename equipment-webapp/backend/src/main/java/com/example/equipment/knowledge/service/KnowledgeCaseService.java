package com.example.equipment.knowledge.service;

import com.example.equipment.knowledge.entity.KnowledgeCase;
import com.example.equipment.knowledge.repository.KnowledgeCaseRepository;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.identity.PlatformUser;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class KnowledgeCaseService {

    private final KnowledgeCaseRepository caseRepository;
    private final PlatformAccessService accessService;
    private final PlatformAuditService auditService;

    @Transactional
    public KnowledgeCase saveCase(KnowledgeCase value) {
        if (value == null) throw new IllegalArgumentException("案例内容不能为空");
        try {
            PlatformUser actor = accessService.requireAuthenticated();
            accessService.requirePermission(PlatformAccessService.KNOWLEDGE_WRITE);
            requireNonEmptyEquipmentScope(actor);
            accessService.requireEquipmentRead(value.getEquipmentId());
            if (value.getTitle() == null || value.getTitle().isBlank()) {
                throw new IllegalArgumentException("案例标题不能为空");
            }
            LocalDateTime now = LocalDateTime.now();
            value.setId(null);
            value.setTitle(value.getTitle().trim());
            value.setReviewStatus("PENDING");
            value.setReviewerId(null);
            value.setReviewedAt(null);
            value.setCreatedBy(actor.userId());
            value.setPermissionScope(defaultPermissionScope(actor));
            value.setCreatedAt(now);
            value.setUpdatedAt(now);
            KnowledgeCase saved = caseRepository.save(value);
            auditService.audit("knowledge", "register", "case", targetId(saved.getId()),
                    null, snapshot(saved), "SUCCESS", null);
            return saved;
        } catch (RuntimeException e) {
            auditService.auditFailure("knowledge", "register", "case", targetId(value.getId()),
                    null, snapshot(value), e.getMessage());
            throw e;
        }
    }

    @Transactional
    public KnowledgeCase review(Long caseId) {
        KnowledgeCase value = null;
        try {
            accessService.requirePermission(PlatformAccessService.KNOWLEDGE_REVIEW);
            value = caseRepository.findById(caseId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "知识案例不存在"));
            authorizeExisting(value);
            if (!"PENDING".equals(value.getReviewStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "仅 PENDING 案例可审核");
            }
            Map<String, Object> before = snapshot(value);
            PlatformUser reviewer = accessService.requireAuthenticated();
            value.setReviewStatus("PUBLISHED");
            value.setReviewerId(reviewer.userId());
            value.setReviewedAt(LocalDateTime.now());
            value.setUpdatedAt(LocalDateTime.now());
            KnowledgeCase saved = caseRepository.save(value);
            auditService.audit("knowledge", "review", "case", targetId(caseId),
                    before, snapshot(saved), "SUCCESS", null);
            return saved;
        } catch (RuntimeException e) {
            auditService.auditFailure("knowledge", "review", "case", targetId(caseId),
                    value == null ? null : snapshot(value), null, e.getMessage());
            throw e;
        }
    }

    private void authorizeExisting(KnowledgeCase value) {
        PlatformUser user = accessService.requireAuthenticated();
        accessService.requirePermission(PlatformAccessService.KNOWLEDGE_REVIEW);
        requireNonEmptyEquipmentScope(user);
        accessService.requireEquipmentRead(value.getEquipmentId());
        if (!allowedScopes(user).contains(value.getPermissionScope())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限访问该知识案例");
        }
    }

    private void requireNonEmptyEquipmentScope(PlatformUser user) {
        if (user.equipmentIds().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限：设备范围为空");
        }
    }

    private List<String> allowedScopes(PlatformUser user) {
        return user.hasRole("PLATFORM_ADMIN") ? List.of("EXPERT", "PLATFORM_ADMIN") : List.of("EXPERT");
    }

    private String defaultPermissionScope(PlatformUser user) {
        return user.hasRole("EXPERT") ? "EXPERT" : "PLATFORM_ADMIN";
    }

    private Map<String, Object> snapshot(KnowledgeCase value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", value.getId());
        result.put("equipmentId", value.getEquipmentId());
        result.put("reviewStatus", value.getReviewStatus());
        result.put("reviewerId", value.getReviewerId());
        result.put("permissionScope", value.getPermissionScope());
        return result;
    }

    private String targetId(Long id) {
        return id == null ? null : String.valueOf(id);
    }
}
