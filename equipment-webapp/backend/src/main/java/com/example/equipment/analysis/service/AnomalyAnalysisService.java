package com.example.equipment.analysis.service;

import com.example.equipment.analysis.entity.AnalysisReport;
import com.example.equipment.analysis.entity.AnomalyEvent;
import com.example.equipment.analysis.entity.RepairAdvice;
import com.example.equipment.analysis.repository.AnalysisReportRepository;
import com.example.equipment.analysis.repository.AnomalyEventRepository;
import com.example.equipment.analysis.repository.RepairAdviceRepository;
import com.example.equipment.knowledge.service.KnowledgeSearchService;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.repository.EquipmentRepository;
import com.example.equipment.review.entity.ReviewTask;
import com.example.equipment.review.repository.ReviewTaskRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AnomalyAnalysisService {

    private static final int MAX_DESCRIPTION_LENGTH = 2000;
    private static final int EVIDENCE_LIMIT = 8;
    private static final String PROFESSIONAL_REVIEW_MESSAGE = "请专业人员结合现场情况判断";

    private final AnomalyEventRepository anomalyRepository;
    private final AnalysisReportRepository reportRepository;
    private final RepairAdviceRepository adviceRepository;
    private final ReviewTaskRepository reviewTaskRepository;
    private final EquipmentRepository equipmentRepository;
    private final KnowledgeSearchService knowledgeSearch;
    private final ModelGateway modelGateway;
    private final PlatformAccessService accessService;
    private final PlatformAuditService auditService;
    private final ObjectMapper objectMapper;

    @Transactional
    public AnomalyEvent register(Long equipmentId, String description) {
        try {
            PlatformUser actor = authorizeEquipment(equipmentId);
            String normalizedDescription = validateDescription(description);
            if (equipmentRepository.findById(equipmentId).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在");
            }
            LocalDateTime now = LocalDateTime.now();
            AnomalyEvent anomaly = new AnomalyEvent();
            anomaly.setEventNo("ANOM-" + UUID.randomUUID());
            anomaly.setEquipmentId(equipmentId);
            anomaly.setDescription(normalizedDescription);
            anomaly.setSource("MANUAL");
            anomaly.setStatus("REGISTERED");
            anomaly.setCreatedBy(actor.userId());
            anomaly.setCreatedAt(now);
            anomaly.setUpdatedAt(now);
            AnomalyEvent saved = anomalyRepository.save(anomaly);
            auditService.audit("analysis", "register", "anomaly", targetId(saved.getId()),
                    null, anomalySnapshot(saved), "SUCCESS", null);
            return saved;
        } catch (RuntimeException e) {
            Map<String, Object> input = new LinkedHashMap<>();
            input.put("equipmentId", equipmentId);
            input.put("description", description);
            auditService.auditFailure("analysis", "register", "anomaly", null,
                    null, input, e.getMessage());
            throw e;
        }
    }

    @Transactional(noRollbackFor = ModelGateway.OutputRejectedException.class)
    public Map<String, Object> analyze(Long anomalyId) {
        AnomalyEvent anomaly = null;
        AnalysisReport report = null;
        try {
            anomaly = findAuthorizedAnomaly(anomalyId);
            List<Map<String, Object>> evidence = currentEvidence(anomaly);
            LocalDateTime now = LocalDateTime.now();
            report = new AnalysisReport();
            report.setAnomalyId(anomaly.getId());
            report.setEvidenceJson(toJson(evidence));
            report.setCreatedAt(now);
            report.setUpdatedAt(now);

            if (evidence.isEmpty()) {
                report.setStatus("INSUFFICIENT_EVIDENCE");
                report.setSummary("依据不足，请补充已发布的设备资料或历史案例");
                report.setConfidenceNote("没有当前用户有权访问的已发布知识证据，未调用模型且未生成诊断或建议");
                return persistWithoutAdvice(anomaly, report, evidence, List.of(), null);
            }

            report.setModelVersion(modelGateway.modelVersion());
            Map<String, Object> output;
            try {
                output = modelGateway.generateAdvice(buildPrompt(anomaly, evidence));
            } catch (ModelGateway.UnavailableException e) {
                List<Map<String, Object>> cases = cases(evidence);
                report.setStatus("CASE_SEARCH_ONLY");
                report.setSummary(PROFESSIONAL_REVIEW_MESSAGE);
                report.setConfidenceNote("模型不可用，仅展示已发布历史案例，不断言当前故障");
                report.setEvidenceJson(toJson(cases));
                return persistWithoutAdvice(anomaly, report, cases, cases, PROFESSIONAL_REVIEW_MESSAGE);
            } catch (ModelGateway.OutputRejectedException e) {
                return rejectModelOutput(anomaly, report, e);
            }

            ValidatedOutput validated;
            try {
                validated = validateModelOutput(output, evidence);
            } catch (ModelGateway.OutputRejectedException e) {
                return rejectModelOutput(anomaly, report, e);
            }

            report.setStatus("COMPLETED");
            report.setSummary(validated.summary());
            report.setConfidenceNote("基于本次已发布证据生成，仍需专业人员审核");
            report.setUpdatedAt(LocalDateTime.now());
            AnalysisReport savedReport = reportRepository.save(report);

            RepairAdvice advice = new RepairAdvice();
            advice.setAnalysisId(savedReport.getId());
            advice.setContent(adviceContent(validated));
            advice.setRiskNote(validated.riskNote());
            advice.setCitationsJson(toJson(citedEvidence(evidence, validated.citationIds())));
            advice.setRuleCheckJson(toJson(ruleChecks()));
            advice.setVersion(1);
            advice.setReviewStatus("PENDING_REVIEW");
            advice.setCreatedAt(LocalDateTime.now());
            advice.setUpdatedAt(advice.getCreatedAt());
            RepairAdvice savedAdvice = adviceRepository.save(advice);

            ReviewTask reviewTask = new ReviewTask();
            reviewTask.setTargetType("REPAIR_ADVICE");
            reviewTask.setTargetId(savedAdvice.getId());
            reviewTask.setVersion(savedAdvice.getVersion());
            reviewTask.setStatus("PENDING_REVIEW");
            reviewTask.setCreatedAt(savedAdvice.getCreatedAt());
            reviewTask.setUpdatedAt(savedAdvice.getUpdatedAt());
            reviewTask.setEquipmentId(anomaly.getEquipmentId());
            reviewTask.setCreatedBy(anomaly.getCreatedBy());
            reviewTaskRepository.save(reviewTask);

            updateAnomalyStatus(anomaly, "COMPLETED");
            auditService.audit("analysis", "analyze", "analysis_report", targetId(savedReport.getId()),
                    null, reportSnapshot(savedReport), "SUCCESS", null);
            return response(savedReport, savedAdvice, evidence, cases(evidence), null);
        } catch (ModelGateway.OutputRejectedException e) {
            throw e;
        } catch (RuntimeException e) {
            auditService.auditFailure("analysis", "analyze",
                    report == null ? "anomaly" : "analysis_report",
                    report == null ? targetId(anomalyId) : targetId(report.getId()),
                    null, report == null ? null : reportSnapshot(report), e.getMessage());
            throw e;
        }
    }

    @Transactional(noRollbackFor = ModelGateway.OutputRejectedException.class)
    public Map<String, Object> advice(Long anomalyId) {
        return analyze(anomalyId);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> get(Long anomalyId) {
        AnomalyEvent anomaly = findAuthorizedAnomaly(anomalyId);
        AnalysisReport report = reportRepository.findFirstByAnomalyIdOrderByIdDesc(anomalyId).orElse(null);
        if (report == null) {
            return response(anomaly, null, null, List.of());
        }
        List<Map<String, Object>> evidence = recheckStoredEvidence(anomaly, report);
        RepairAdvice advice = adviceRepository.findFirstByAnalysisIdOrderByVersionDesc(report.getId()).orElse(null);
        return response(anomaly, report, advice, evidence);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> evidence(Long anomalyId) {
        AnomalyEvent anomaly = findAuthorizedAnomaly(anomalyId);
        AnalysisReport report = reportRepository.findFirstByAnomalyIdOrderByIdDesc(anomalyId).orElse(null);
        if (report == null) return List.of();
        return recheckStoredEvidence(anomaly, report);
    }

    private Map<String, Object> persistWithoutAdvice(AnomalyEvent anomaly, AnalysisReport report,
                                                      List<Map<String, Object>> evidence,
                                                      List<Map<String, Object>> cases, String message) {
        report.setUpdatedAt(LocalDateTime.now());
        AnalysisReport saved = reportRepository.save(report);
        updateAnomalyStatus(anomaly, saved.getStatus());
        auditService.audit("analysis", "analyze", "analysis_report", targetId(saved.getId()),
                null, reportSnapshot(saved), saved.getStatus(), null);
        return response(saved, null, evidence, cases, message);
    }

    private Map<String, Object> rejectModelOutput(AnomalyEvent anomaly, AnalysisReport report,
                                                   ModelGateway.OutputRejectedException error) {
        report.setStatus("MODEL_OUTPUT_REJECTED");
        report.setSummary(null);
        report.setConfidenceNote("模型输出未通过确定性校验，未生成诊断或检修建议");
        report.setFailureReason(error.getMessage());
        report.setUpdatedAt(LocalDateTime.now());
        AnalysisReport saved = reportRepository.save(report);
        updateAnomalyStatus(anomaly, saved.getStatus());
        auditService.audit("analysis", "analyze", "analysis_report", targetId(saved.getId()),
                null, reportSnapshot(saved), "MODEL_OUTPUT_REJECTED", error.getMessage());
        throw error;
    }

    private ValidatedOutput validateModelOutput(Map<String, Object> output,
                                                 List<Map<String, Object>> evidence) {
        if (output == null) throw new ModelGateway.OutputRejectedException("模型输出不能为空");
        String summary = requiredText(output.get("summary"), "summary");
        String riskNote = requiredText(output.get("riskNote"), "riskNote");
        if (!(output.get("checkItems") instanceof List<?> rawItems) || rawItems.isEmpty()) {
            throw new ModelGateway.OutputRejectedException("模型输出 checkItems 必须是非空数组");
        }
        List<String> checkItems = new ArrayList<>();
        for (Object item : rawItems) {
            if (!(item instanceof String text) || text.isBlank()) {
                throw new ModelGateway.OutputRejectedException("模型输出 checkItems 必须全部是非空字符串");
            }
            checkItems.add(text.trim());
        }
        if (!(output.get("citationIds") instanceof List<?> rawCitations) || rawCitations.isEmpty()) {
            throw new ModelGateway.OutputRejectedException("模型输出引用不能为空");
        }
        Set<String> allowed = evidence.stream()
                .map(value -> String.valueOf(value.get("citationId"))).collect(Collectors.toSet());
        Set<String> citationIds = new LinkedHashSet<>();
        for (Object citation : rawCitations) {
            if (!(citation instanceof String citationId) || citationId.isBlank()) {
                throw new ModelGateway.OutputRejectedException("模型输出引用必须是非空字符串");
            }
            if (!allowed.contains(citationId)) {
                throw new ModelGateway.OutputRejectedException("模型输出包含本次证据之外的引用：" + citationId);
            }
            citationIds.add(citationId);
        }
        return new ValidatedOutput(summary, checkItems, riskNote, citationIds);
    }

    private String requiredText(Object value, String field) {
        if (!(value instanceof String text) || text.isBlank()) {
            throw new ModelGateway.OutputRejectedException("模型输出字段缺失或为空：" + field);
        }
        return text.trim();
    }

    private List<Map<String, Object>> currentEvidence(AnomalyEvent anomaly) {
        return normalizeEvidence(knowledgeSearch.search(
                anomaly.getEquipmentId(), anomaly.getDescription(), EVIDENCE_LIMIT));
    }

    private List<Map<String, Object>> normalizeEvidence(List<Map<String, Object>> searchResults) {
        if (searchResults == null || searchResults.isEmpty()) return List.of();
        Map<String, Map<String, Object>> normalized = new LinkedHashMap<>();
        for (Map<String, Object> searchResult : searchResults) {
            if (searchResult == null || searchResult.get("citationId") == null) continue;
            String sourceType = String.valueOf(searchResult.get("sourceType"));
            if (!Set.of("CASE", "DOCUMENT").contains(sourceType)) continue;
            String rawId = String.valueOf(searchResult.get("citationId"));
            String prefix = sourceType + "-";
            String citationId = rawId.startsWith(prefix) ? rawId : prefix + rawId;
            Map<String, Object> value = new LinkedHashMap<>(searchResult);
            value.put("citationId", citationId);
            normalized.putIfAbsent(citationId, value);
        }
        return List.copyOf(normalized.values());
    }

    private List<Map<String, Object>> recheckStoredEvidence(AnomalyEvent anomaly, AnalysisReport report) {
        List<Map<String, Object>> stored = readEvidence(report.getEvidenceJson());
        for (Map<String, Object> value : stored) {
            String sourceType = String.valueOf(value.get("sourceType"));
            Long citationId = storedCitationId(value.get("citationId"), sourceType);
            Long documentId = storedDocumentId(value.get("documentId"));
            knowledgeSearch.requireEvidenceRead(anomaly.getEquipmentId(), sourceType, citationId, documentId);
        }
        return stored;
    }

    private Long storedCitationId(Object value, String sourceType) {
        if (value == null) throw invalidStoredEvidence();
        String raw = String.valueOf(value);
        String prefix = sourceType + "-";
        if (raw.startsWith(prefix)) raw = raw.substring(prefix.length());
        return parseStoredId(raw);
    }

    private Long storedDocumentId(Object value) {
        return value == null ? null : parseStoredId(String.valueOf(value));
    }

    private Long parseStoredId(String value) {
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException e) {
            throw invalidStoredEvidence();
        }
    }

    private ResponseStatusException invalidStoredEvidence() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "分析证据不可用");
    }

    private List<Map<String, Object>> readEvidence(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<Map<String, Object>> value = objectMapper.readValue(json,
                    new TypeReference<List<Map<String, Object>>>() { });
            return value == null ? List.of() : value;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("分析证据无法读取", e);
        }
    }

    private List<Map<String, Object>> citedEvidence(List<Map<String, Object>> evidence, Set<String> citationIds) {
        return evidence.stream().filter(value -> citationIds.contains(value.get("citationId"))).toList();
    }

    private Map<String, Object> ruleChecks() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "PASSED");
        result.put("checks", List.of("AUTHORIZED_PUBLISHED_EVIDENCE", "MODEL_SCHEMA_VALID",
                "CITATIONS_WITHIN_CURRENT_EVIDENCE", "NON_EMPTY_CHECK_ITEMS"));
        result.put("reviewRequired", true);
        return result;
    }

    private String adviceContent(ValidatedOutput output) {
        return output.summary() + "\n" + output.checkItems().stream()
                .map(item -> "- " + item).collect(Collectors.joining("\n"));
    }

    private String buildPrompt(AnomalyEvent anomaly, List<Map<String, Object>> evidence) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("eventNo", anomaly.getEventNo());
        input.put("description", anomaly.getDescription());
        input.put("evidence", evidence);
        input.put("constraint", "历史案例不是当前诊断；只能引用本次证据的完整 citationId");
        return toJson(input);
    }

    private List<Map<String, Object>> cases(List<Map<String, Object>> evidence) {
        return evidence.stream().filter(value -> "CASE".equals(value.get("sourceType"))).toList();
    }

    private AnomalyEvent findAuthorizedAnomaly(Long anomalyId) {
        requireAuthenticatedReader();
        AnomalyEvent anomaly = anomalyRepository.findById(anomalyId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "异常事件不存在"));
        accessService.requireEquipmentRead(anomaly.getEquipmentId());
        return anomaly;
    }

    private PlatformUser authorizeEquipment(Long equipmentId) {
        PlatformUser user = requireAuthenticatedReader();
        if (equipmentId == null) throw new IllegalArgumentException("设备 ID 不能为空");
        accessService.requireEquipmentRead(equipmentId);
        return user;
    }

    private PlatformUser requireAuthenticatedReader() {
        PlatformUser user = accessService.requireAuthenticated();
        accessService.requirePermission(PlatformAccessService.EQUIPMENT_READ);
        if (user.equipmentIds().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限：设备范围为空");
        }
        return user;
    }

    private String validateDescription(String description) {
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("异常描述不能为空");
        }
        String normalized = description.trim();
        if (normalized.length() > MAX_DESCRIPTION_LENGTH) {
            throw new IllegalArgumentException("异常描述不能超过 " + MAX_DESCRIPTION_LENGTH + " 个字符");
        }
        return normalized;
    }

    private void updateAnomalyStatus(AnomalyEvent anomaly, String status) {
        anomaly.setStatus(status);
        anomaly.setUpdatedAt(LocalDateTime.now());
        anomalyRepository.save(anomaly);
    }

    private Map<String, Object> response(AnalysisReport report, RepairAdvice advice,
                                         List<Map<String, Object>> evidence,
                                         List<Map<String, Object>> cases, String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", report.getStatus());
        result.put("report", report);
        result.put("advice", advice);
        result.put("evidence", evidence);
        result.put("cases", cases);
        result.put("message", message);
        return result;
    }

    private Map<String, Object> response(AnomalyEvent anomaly, AnalysisReport report, RepairAdvice advice,
                                         List<Map<String, Object>> evidence) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", report == null ? anomaly.getStatus() : report.getStatus());
        result.put("anomaly", anomaly);
        result.put("report", report);
        result.put("advice", advice);
        result.put("evidence", evidence);
        result.put("cases", cases(evidence));
        return result;
    }

    private Map<String, Object> anomalySnapshot(AnomalyEvent value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", value.getId());
        result.put("eventNo", value.getEventNo());
        result.put("equipmentId", value.getEquipmentId());
        result.put("status", value.getStatus());
        result.put("createdBy", value.getCreatedBy());
        return result;
    }

    private Map<String, Object> reportSnapshot(AnalysisReport value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", value.getId());
        result.put("anomalyId", value.getAnomalyId());
        result.put("status", value.getStatus());
        result.put("modelVersion", value.getModelVersion());
        result.put("failureReason", value.getFailureReason());
        return result;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("分析内容无法序列化", e);
        }
    }

    private String targetId(Long id) {
        return id == null ? null : String.valueOf(id);
    }

    private record ValidatedOutput(String summary, List<String> checkItems, String riskNote,
                                   Set<String> citationIds) { }
}
