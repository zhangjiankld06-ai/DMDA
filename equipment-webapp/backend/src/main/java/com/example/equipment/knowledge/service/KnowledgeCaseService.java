package com.example.equipment.knowledge.service;

import com.example.equipment.knowledge.entity.KnowledgeCase;
import com.example.equipment.knowledge.entity.KnowledgeDocument;
import com.example.equipment.knowledge.repository.KnowledgeCaseRepository;
import com.example.equipment.knowledge.repository.KnowledgeChunkRepository;
import com.example.equipment.knowledge.repository.KnowledgeDocumentRepository;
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
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class KnowledgeCaseService {

    private final KnowledgeCaseRepository caseRepository;
    private final KnowledgeDocumentRepository documentRepository;
    private final KnowledgeChunkRepository chunkRepository;
    private final PlatformAccessService accessService;
    private final PlatformAuditService auditService;

    @Transactional
    public KnowledgeCase saveCase(KnowledgeCase value) {
        return registerCase(value, false);
    }

    /** 仅供完成内部业务草稿的服务调用，浏览器入口不能绑定异常和草稿来源。 */
    @Transactional
    public KnowledgeCase saveInternalCase(KnowledgeCase value) {
        return registerCase(value, true);
    }

    private KnowledgeCase registerCase(KnowledgeCase value, boolean internal) {
        if (value == null) throw new IllegalArgumentException("案例内容不能为空");
        String action = internal ? "register_internal" : "register";
        try {
            PlatformUser actor = accessService.requireAuthenticated();
            accessService.requirePermission(PlatformAccessService.KNOWLEDGE_WRITE);
            requireNonEmptyEquipmentScope(actor);
            accessService.requireEquipmentRead(value.getEquipmentId());
            if (value.getTitle() == null || value.getTitle().isBlank()) {
                throw new IllegalArgumentException("案例标题不能为空");
            }
            if (internal) {
                if (value.getSourceAnomalyId() == null || value.getSourceDraftId() == null) {
                    throw new IllegalArgumentException("内部案例必须关联异常和业务草稿");
                }
                if (value.getSourceDocumentId() != null) {
                    throw new IllegalArgumentException("内部案例不能由请求指定文档来源");
                }
                value.setSourcePageNo(null);
                value.setSourceVersion(null);
            } else {
                value.setSourceAnomalyId(null);
                value.setSourceDraftId(null);
                validateDocumentSource(value, actor);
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
            auditService.audit("knowledge", action, "case", targetId(saved.getId()),
                    null, snapshot(saved), "SUCCESS", null);
            return saved;
        } catch (RuntimeException e) {
            auditService.auditFailure("knowledge", action, "case", targetId(value.getId()),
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

    private void validateDocumentSource(KnowledgeCase value, PlatformUser actor) {
        if (value.getSourceDocumentId() == null) {
            value.setSourcePageNo(null);
            value.setSourceVersion(null);
            return;
        }
        if (value.getSourcePageNo() == null || value.getSourcePageNo() <= 0) {
            throw new IllegalArgumentException("有文档来源的案例必须提供有效来源页码");
        }
        KnowledgeDocument source = documentRepository.findById(value.getSourceDocumentId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "来源文档不存在"));
        accessService.requireEquipmentRead(source.getEquipmentId());
        if (!allowedScopes(actor).contains(source.getPermissionScope())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限引用该来源文档");
        }
        if (!Objects.equals(value.getEquipmentId(), source.getEquipmentId())) {
            throw new IllegalArgumentException("来源文档与案例设备不匹配");
        }
        if (!"PUBLISHED".equals(source.getReviewStatus()) || !"PARSED".equals(source.getParseStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "来源文档必须已发布且解析成功");
        }
        if (!chunkRepository.existsByDocumentIdAndPageNo(source.getId(), value.getSourcePageNo())) {
            throw new IllegalArgumentException("来源文档不存在该页码");
        }
        value.setSourceVersion(source.getVersion());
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
        result.put("sourceDocumentId", value.getSourceDocumentId());
        result.put("sourceAnomalyId", value.getSourceAnomalyId());
        result.put("sourceDraftId", value.getSourceDraftId());
        result.put("sourcePageNo", value.getSourcePageNo());
        result.put("sourceVersion", value.getSourceVersion());
        return result;
    }

    private String targetId(Long id) {
        return id == null ? null : String.valueOf(id);
    }
}
