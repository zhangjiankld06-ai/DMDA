package com.example.equipment.knowledge.service;

import com.example.equipment.knowledge.entity.KnowledgeCase;
import com.example.equipment.knowledge.entity.KnowledgeChunk;
import com.example.equipment.knowledge.entity.KnowledgeDocument;
import com.example.equipment.knowledge.repository.KnowledgeCaseRepository;
import com.example.equipment.knowledge.repository.KnowledgeChunkRepository;
import com.example.equipment.knowledge.repository.KnowledgeDocumentRepository;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.identity.PlatformUser;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class KnowledgeSearchService {

    private static final Set<String> DOCUMENT_STATUSES = Set.of("PENDING", "REVIEWED", "PUBLISHED");
    private static final Set<String> CASE_STATUSES = Set.of("PENDING", "PUBLISHED");

    private final KnowledgeDocumentRepository documentRepository;
    private final KnowledgeChunkRepository chunkRepository;
    private final KnowledgeCaseRepository caseRepository;
    private final PlatformAccessService accessService;

    @Transactional(readOnly = true)
    public List<KnowledgeDocument> listDocuments(Long equipmentId, String status) {
        List<String> scopes = authorizeList(equipmentId);
        String normalizedStatus = normalizeStatus(status, DOCUMENT_STATUSES);
        return normalizedStatus == null
                ? documentRepository.findVisible(equipmentId, scopes)
                : documentRepository.findVisibleByReviewStatus(equipmentId, normalizedStatus, scopes);
    }

    @Transactional(readOnly = true)
    public List<KnowledgeCase> listCases(Long equipmentId, String status) {
        List<String> scopes = authorizeList(equipmentId);
        String normalizedStatus = normalizeStatus(status, CASE_STATUSES);
        return normalizedStatus == null
                ? caseRepository.findVisible(equipmentId, scopes)
                : caseRepository.findVisibleByReviewStatus(equipmentId, normalizedStatus, scopes);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> search(Long equipmentId, String query, int limit) {
        PlatformUser user = authorizeSearch(equipmentId);
        if (query == null || query.isBlank() || limit <= 0) return List.of();
        List<String> keywords = Arrays.stream(query.trim().toLowerCase(Locale.ROOT).split("\\s+"))
                .filter(value -> !value.isBlank()).toList();
        if (keywords.isEmpty()) return List.of();
        List<String> scopes = allowedScopes(user);

        List<KnowledgeDocument> documents = documentRepository.findSearchable(equipmentId, scopes);
        List<KnowledgeCase> cases = caseRepository.findSearchable(equipmentId, scopes);
        List<Map<String, Object>> matches = new ArrayList<>();
        for (KnowledgeCase value : cases) {
            String original = caseText(value);
            int score = score(keywords, original);
            if (score > 0) matches.add(caseCitation(value, original, score));
        }
        if (!documents.isEmpty()) {
            List<Long> documentIds = documents.stream().map(KnowledgeDocument::getId).toList();
            List<KnowledgeChunk> chunks = chunkRepository
                    .findByDocumentIdInOrderByDocumentIdAscChunkNoAsc(documentIds);
            Map<Long, KnowledgeDocument> byId = documents.stream()
                    .collect(Collectors.toMap(KnowledgeDocument::getId, value -> value));
            for (KnowledgeChunk chunk : chunks) {
                KnowledgeDocument document = byId.get(chunk.getDocumentId());
                if (document == null) continue;
                String original = String.join(" ", document.getTitle(), chunk.getContent());
                int score = score(keywords, original);
                if (score > 0) matches.add(citation(document, chunk, score));
            }
        }
        return matches.stream()
                .sorted(Comparator.comparingInt((Map<String, Object> value) -> (Integer) value.get("score")).reversed()
                        .thenComparing(value -> String.valueOf(value.get("sourceType")))
                        .thenComparingLong(value -> ((Number) value.get("citationId")).longValue()))
                .limit(limit)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> citations(Long documentId) {
        PlatformUser user = accessService.requireAuthenticated();
        accessService.requirePermission(PlatformAccessService.EQUIPMENT_READ);
        requireNonEmptyEquipmentScope(user);
        KnowledgeDocument document = documentRepository.findById(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "知识文档不存在"));
        accessService.requireEquipmentRead(document.getEquipmentId());
        if (!allowedScopes(user).contains(document.getPermissionScope())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限访问该知识文档");
        }
        if (!"PUBLISHED".equals(document.getReviewStatus()) || !"PARSED".equals(document.getParseStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅已发布且解析成功的文档可作为引用");
        }
        return chunkRepository.findByDocumentIdOrderByChunkNoAsc(documentId).stream()
                .map(chunk -> citation(document, chunk)).toList();
    }

    public Map<String, Object> citation(KnowledgeChunk chunk) {
        return citation(null, chunk);
    }

    public Map<String, Object> citation(KnowledgeDocument document, KnowledgeChunk chunk) {
        return citation(document, chunk, 0);
    }

    private Map<String, Object> citation(KnowledgeDocument document, KnowledgeChunk chunk, int score) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("citationId", chunk.getId());
        result.put("documentId", chunk.getDocumentId());
        result.put("pageNo", chunk.getPageNo());
        result.put("excerpt", chunk.getContent());
        result.put("score", score);
        result.put("version", document == null ? null : document.getVersion());
        result.put("sourceType", "DOCUMENT");
        return result;
    }

    private Map<String, Object> caseCitation(KnowledgeCase value, String original, int score) {
        Map<String, Object> result = new LinkedHashMap<>();
        boolean validDocumentSource = value.getSourceDocumentId() != null
                && value.getSourcePageNo() != null && value.getSourceVersion() != null;
        List<KnowledgeChunk> sourceChunks = validDocumentSource
                ? chunkRepository.findByDocumentIdAndPageNoOrderByChunkNoAsc(
                        value.getSourceDocumentId(), value.getSourcePageNo())
                : List.of();
        KnowledgeChunk sourceChunk = sourceChunks.isEmpty() ? null : sourceChunks.get(0);
        String caseSummary = abbreviate(original);
        result.put("citationId", value.getId());
        result.put("documentId", validDocumentSource ? value.getSourceDocumentId() : null);
        result.put("pageNo", validDocumentSource ? value.getSourcePageNo() : null);
        result.put("excerpt", validDocumentSource
                ? (sourceChunk == null ? null : sourceChunk.getContent()) : caseSummary);
        result.put("caseSummary", caseSummary);
        result.put("score", score);
        result.put("version", validDocumentSource ? value.getSourceVersion() : null);
        result.put("sourceType", "CASE");
        if (!validDocumentSource) {
            result.put("sourceStatus", "NO_DOCUMENT_SOURCE");
            result.put("sourceMessage", "无文档来源");
        } else if (sourceChunk == null) {
            result.put("sourceStatus", "SOURCE_UNAVAILABLE");
            result.put("sourceMessage", "来源分块不存在");
        } else {
            result.put("sourceStatus", "DOCUMENT");
            result.put("sourceMessage", null);
        }
        result.put("title", value.getTitle());
        return result;
    }

    private List<String> authorizeList(Long equipmentId) {
        PlatformUser user = accessService.requireAuthenticated();
        accessService.requirePermission(PlatformAccessService.EQUIPMENT_READ);
        requireNonEmptyEquipmentScope(user);
        accessService.requireEquipmentRead(equipmentId);
        return allowedScopes(user);
    }

    private String normalizeStatus(String status, Set<String> allowedStatuses) {
        if (status == null || status.isBlank()) return null;
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        if (!allowedStatuses.contains(normalized)) {
            throw new IllegalArgumentException("不支持的知识审核状态：" + status);
        }
        return normalized;
    }

    private PlatformUser authorizeSearch(Long equipmentId) {
        PlatformUser user = accessService.requireAuthenticated();
        accessService.requirePermission(PlatformAccessService.EQUIPMENT_READ);
        requireNonEmptyEquipmentScope(user);
        accessService.requireEquipmentRead(equipmentId);
        return user;
    }

    private void requireNonEmptyEquipmentScope(PlatformUser user) {
        if (user.equipmentIds().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限：设备范围为空");
        }
    }

    private List<String> allowedScopes(PlatformUser user) {
        return user.hasRole("PLATFORM_ADMIN") ? List.of("EXPERT", "PLATFORM_ADMIN") : List.of("EXPERT");
    }

    private int score(List<String> keywords, String original) {
        String text = original.toLowerCase(Locale.ROOT);
        return (int) keywords.stream().filter(text::contains).count();
    }

    private String caseText(KnowledgeCase value) {
        return Stream.of(value.getTitle(), value.getSymptom(), value.getFaultPart(), value.getCause(),
                        value.getInspectionProcess(), value.getAction(), value.getRepairResult())
                .filter(Objects::nonNull).collect(Collectors.joining(" "));
    }

    private String abbreviate(String text) {
        return text.length() <= 500 ? text : text.substring(0, 500);
    }
}
