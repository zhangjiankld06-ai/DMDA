package com.example.equipment.knowledge.service;

import com.example.equipment.attachment.entity.Attachment;
import com.example.equipment.attachment.service.AttachmentService;
import com.example.equipment.knowledge.entity.KnowledgeChunk;
import com.example.equipment.knowledge.entity.KnowledgeDocument;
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

@Service
@RequiredArgsConstructor
public class KnowledgeDocumentService {

    private static final int CHUNK_SIZE = 1000;

    private final KnowledgeDocumentRepository documentRepository;
    private final KnowledgeChunkRepository chunkRepository;
    private final AttachmentService attachmentService;
    private final KnowledgeContentExtractor contentExtractor;
    private final PlatformAccessService accessService;
    private final PlatformAuditService auditService;

    @Transactional
    public KnowledgeDocument register(Long attachmentId, Long equipmentId, String docType, String title) {
        KnowledgeDocument document = null;
        try {
            PlatformUser actor = authorizeWrite(equipmentId, PlatformAccessService.KNOWLEDGE_WRITE);
            if (title == null || title.isBlank()) {
                throw new IllegalArgumentException("文档标题不能为空");
            }
            Attachment attachment = attachment(attachmentId);
            LocalDateTime now = LocalDateTime.now();
            document = new KnowledgeDocument();
            document.setAttachmentId(attachmentId);
            document.setEquipmentId(equipmentId);
            document.setDocType(docType);
            document.setTitle(title.trim());
            document.setVersion(1);
            document.setSource("ATTACHMENT");
            document.setPermissionScope(defaultPermissionScope(actor));
            document.setReviewStatus("PENDING");
            document.setParseStatus("PENDING");
            document.setCreatedBy(actor.userId());
            document.setCreatedAt(now);
            document.setUpdatedAt(now);

            KnowledgeContentExtractor.ExtractionResult extracted = null;
            try {
                extracted = contentExtractor.extract(attachment);
                document.setParseStatus("PARSED");
                document.setParseError(null);
            } catch (RuntimeException e) {
                document.setParseStatus("PARSE_FAILED");
                document.setParseError(e.getMessage());
            }

            KnowledgeDocument saved = documentRepository.save(document);
            if (extracted != null) saveChunks(saved, extracted);
            auditService.audit("knowledge", "register", "document", targetId(saved.getId()),
                    null, snapshot(saved), "SUCCESS", null);
            return saved;
        } catch (RuntimeException e) {
            auditService.auditFailure("knowledge", "register", "document", targetId(document == null ? null : document.getId()),
                    null, document == null ? Map.of("attachmentId", attachmentId, "equipmentId", equipmentId)
                            : snapshot(document), e.getMessage());
            throw e;
        }
    }

    @Transactional
    public KnowledgeDocument review(Long documentId) {
        KnowledgeDocument document = null;
        try {
            accessService.requirePermission(PlatformAccessService.KNOWLEDGE_REVIEW);
            document = find(documentId);
            authorizeExisting(document, PlatformAccessService.KNOWLEDGE_REVIEW);
            if (!"PENDING".equals(document.getReviewStatus())) {
                throw conflict("仅 PENDING 文档可审核");
            }
            Map<String, Object> before = snapshot(document);
            PlatformUser reviewer = accessService.requireAuthenticated();
            document.setReviewStatus("REVIEWED");
            document.setReviewerId(reviewer.userId());
            document.setReviewedAt(LocalDateTime.now());
            document.setUpdatedAt(LocalDateTime.now());
            KnowledgeDocument saved = documentRepository.save(document);
            auditService.audit("knowledge", "review", "document", targetId(documentId),
                    before, snapshot(saved), "SUCCESS", null);
            return saved;
        } catch (RuntimeException e) {
            auditService.auditFailure("knowledge", "review", "document", targetId(documentId),
                    document == null ? null : snapshot(document), null, e.getMessage());
            throw e;
        }
    }

    @Transactional
    public KnowledgeDocument publish(Long documentId) {
        KnowledgeDocument document = null;
        try {
            accessService.requirePermission(PlatformAccessService.KNOWLEDGE_REVIEW);
            document = find(documentId);
            authorizeExisting(document, PlatformAccessService.KNOWLEDGE_REVIEW);
            if (!"REVIEWED".equals(document.getReviewStatus())) {
                throw conflict("仅 REVIEWED 文档可发布");
            }
            if (!"PARSED".equals(document.getParseStatus())) {
                throw conflict("解析失败的文档不能发布");
            }
            Map<String, Object> before = snapshot(document);
            document.setReviewStatus("PUBLISHED");
            document.setUpdatedAt(LocalDateTime.now());
            KnowledgeDocument saved = documentRepository.save(document);
            auditService.audit("knowledge", "publish", "document", targetId(documentId),
                    before, snapshot(saved), "SUCCESS", null);
            return saved;
        } catch (RuntimeException e) {
            auditService.auditFailure("knowledge", "publish", "document", targetId(documentId),
                    document == null ? null : snapshot(document), null, e.getMessage());
            throw e;
        }
    }

    private Attachment attachment(Long attachmentId) {
        if (attachmentId == null) throw new IllegalArgumentException("附件 ID 不能为空");
        try {
            return attachmentService.get(attachmentId);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "附件不存在", e);
        }
    }

    private KnowledgeDocument find(Long documentId) {
        return documentRepository.findById(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "知识文档不存在"));
    }

    private PlatformUser authorizeWrite(Long equipmentId, String permission) {
        PlatformUser user = accessService.requireAuthenticated();
        accessService.requirePermission(permission);
        requireNonEmptyEquipmentScope(user);
        accessService.requireEquipmentRead(equipmentId);
        return user;
    }

    private void authorizeExisting(KnowledgeDocument document, String permission) {
        PlatformUser user = accessService.requireAuthenticated();
        accessService.requirePermission(permission);
        requireNonEmptyEquipmentScope(user);
        accessService.requireEquipmentRead(document.getEquipmentId());
        if (!allowedScopes(user).contains(document.getPermissionScope())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限访问该知识文档");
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

    private void saveChunks(KnowledgeDocument document, KnowledgeContentExtractor.ExtractionResult extracted) {
        int chunkNo = 1;
        LocalDateTime now = LocalDateTime.now();
        for (KnowledgeContentExtractor.ExtractedPage page : extracted.pages()) {
            if (page.text() == null || page.text().isBlank()) continue;
            String text = page.text().trim();
            for (int start = 0; start < text.length(); start += CHUNK_SIZE) {
                KnowledgeChunk chunk = new KnowledgeChunk();
                chunk.setDocumentId(document.getId());
                chunk.setChunkNo(chunkNo++);
                chunk.setPageNo(page.pageNo());
                chunk.setContent(text.substring(start, Math.min(start + CHUNK_SIZE, text.length())));
                chunk.setCreatedAt(now);
                chunkRepository.save(chunk);
            }
        }
    }

    private Map<String, Object> snapshot(KnowledgeDocument value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", value.getId());
        result.put("equipmentId", value.getEquipmentId());
        result.put("reviewStatus", value.getReviewStatus());
        result.put("parseStatus", value.getParseStatus());
        result.put("reviewerId", value.getReviewerId());
        result.put("version", value.getVersion());
        result.put("permissionScope", value.getPermissionScope());
        return result;
    }

    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private String targetId(Long id) {
        return id == null ? null : String.valueOf(id);
    }
}
