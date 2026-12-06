package com.example.equipment.knowledge.controller;

import com.example.equipment.knowledge.entity.KnowledgeCase;
import com.example.equipment.knowledge.entity.KnowledgeDocument;
import com.example.equipment.knowledge.service.KnowledgeCaseService;
import com.example.equipment.knowledge.service.KnowledgeDocumentService;
import com.example.equipment.knowledge.service.KnowledgeSearchService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class KnowledgeController {

    private final KnowledgeDocumentService documentService;
    private final KnowledgeCaseService caseService;
    private final KnowledgeSearchService searchService;

    @GetMapping("/documents")
    public List<KnowledgeDocument> listDocuments(@RequestParam Long equipmentId,
                                                 @RequestParam(required = false) String status) {
        return searchService.listDocuments(equipmentId, status);
    }

    @PostMapping("/documents")
    public KnowledgeDocument registerDocument(@RequestBody Map<String, Object> body) {
        return documentService.register(requiredLong(body, "attachmentId"), requiredLong(body, "equipmentId"),
                stringValue(body.get("docType")), stringValue(body.get("title")));
    }

    @PostMapping("/documents/{id}/review")
    public KnowledgeDocument reviewDocument(@PathVariable Long id) {
        return documentService.review(id);
    }

    @PostMapping("/documents/{id}/publish")
    public KnowledgeDocument publishDocument(@PathVariable Long id) {
        return documentService.publish(id);
    }

    @GetMapping("/documents/{id}/citations")
    public List<Map<String, Object>> documentCitations(@PathVariable Long id) {
        return searchService.citations(id);
    }

    @GetMapping("/cases")
    public List<KnowledgeCase> listCases(@RequestParam Long equipmentId,
                                         @RequestParam(required = false) String status) {
        return searchService.listCases(equipmentId, status);
    }

    @PostMapping("/cases")
    public KnowledgeCase saveCase(@RequestBody KnowledgeCaseCreateRequest request) {
        KnowledgeCase value = new KnowledgeCase();
        value.setEquipmentType(request.equipmentType());
        value.setEquipmentId(mathematicalLong(request.equipmentId(), "equipmentId"));
        value.setTitle(request.title());
        value.setSymptom(request.symptom());
        value.setFaultPart(request.faultPart());
        value.setCause(request.cause());
        value.setInspectionProcess(request.inspectionProcess());
        value.setAction(request.action());
        value.setRepairResult(request.repairResult());
        value.setSourceDocumentId(mathematicalLong(request.sourceDocumentId(), "sourceDocumentId"));
        value.setSourcePageNo(mathematicalInt(request.sourcePageNo(), "sourcePageNo"));
        return caseService.saveCase(value);
    }

    @PostMapping("/cases/{id}/review")
    public KnowledgeCase reviewCase(@PathVariable Long id) {
        return caseService.review(id);
    }

    @GetMapping("/cases/search")
    public List<Map<String, Object>> searchCases(@RequestParam Long equipmentId,
                                                 @RequestParam String query,
                                                 @RequestParam(defaultValue = "10") int limit) {
        return searchService.search(equipmentId, query, limit);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> statusError(ResponseStatusException error) {
        String message = error.getReason() == null ? "知识操作失败" : error.getReason();
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", message));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("message", error.getMessage()));
    }

    private Long requiredLong(Map<String, Object> body, String name) {
        Object value = body.get(name);
        if (value == null) throw new IllegalArgumentException(name + " 不能为空");
        return mathematicalLong(value, name);
    }

    private Long mathematicalLong(Object value, String name) {
        if (value == null) return null;
        try {
            return new BigDecimal(String.valueOf(value)).longValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException(name + " 必须是数学意义上的整数", e);
        }
    }

    private Integer mathematicalInt(Object value, String name) {
        Long parsed = mathematicalLong(value, name);
        if (parsed == null) return null;
        try {
            return Math.toIntExact(parsed);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException(name + " 超出整数范围", e);
        }
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
