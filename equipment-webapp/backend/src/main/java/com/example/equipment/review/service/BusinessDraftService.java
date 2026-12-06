package com.example.equipment.review.service;

import com.example.equipment.analysis.entity.AnalysisReport;
import com.example.equipment.analysis.entity.AnomalyEvent;
import com.example.equipment.analysis.entity.RepairAdvice;
import com.example.equipment.analysis.repository.AnalysisReportRepository;
import com.example.equipment.analysis.repository.AnomalyEventRepository;
import com.example.equipment.analysis.repository.RepairAdviceRepository;
import com.example.equipment.knowledge.entity.KnowledgeCase;
import com.example.equipment.knowledge.service.KnowledgeCaseService;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.review.entity.BusinessDraft;
import com.example.equipment.review.repository.BusinessDraftRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class BusinessDraftService {

    private final RepairAdviceRepository adviceRepository;
    private final BusinessDraftRepository draftRepository;
    private final AnalysisReportRepository reportRepository;
    private final AnomalyEventRepository anomalyRepository;
    private final KnowledgeCaseService caseService;
    private final PlatformAccessService accessService;
    private final PlatformAuditService auditService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactions;

    public BusinessDraftService(RepairAdviceRepository adviceRepository,
                                BusinessDraftRepository draftRepository,
                                AnalysisReportRepository reportRepository,
                                AnomalyEventRepository anomalyRepository,
                                KnowledgeCaseService caseService,
                                PlatformAccessService accessService,
                                PlatformAuditService auditService,
                                ObjectMapper objectMapper,
                                PlatformTransactionManager transactionManager) {
        this.adviceRepository = adviceRepository;
        this.draftRepository = draftRepository;
        this.reportRepository = reportRepository;
        this.anomalyRepository = anomalyRepository;
        this.caseService = caseService;
        this.accessService = accessService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Transactional(readOnly = true)
    public List<BusinessDraft> list() {
        requireReviewer();
        List<BusinessDraft> visible = new ArrayList<>();
        List<BusinessDraft> all = new ArrayList<>(draftRepository.findAll());
        all.sort((left, right) -> Long.compare(right.getId(), left.getId()));
        for (BusinessDraft draft : all) {
            try {
                loadAuthorizedAdvice(draft.getAdviceId(), false);
                visible.add(draft);
            } catch (ResponseStatusException e) {
                if (e.getStatusCode().value() != HttpStatus.FORBIDDEN.value()
                        && e.getStatusCode().value() != HttpStatus.NOT_FOUND.value()) {
                    throw e;
                }
            }
        }
        return visible;
    }

    public BusinessDraft createDraft(Long adviceId) {
        try {
            return transactions.execute(status -> doCreateDraft(adviceId));
        } catch (DataIntegrityViolationException conflict) {
            return recoverExistingDraft(adviceId, conflict);
        } catch (RuntimeException e) {
            auditCreateFailure(adviceId, e);
            throw e;
        }
    }

    public BusinessDraft completeDraft(Long draftId, String executionResult) {
        try {
            return transactions.execute(status -> doCompleteDraft(draftId, executionResult));
        } catch (RuntimeException e) {
            auditService.auditFailure("review", "complete", "business_draft", targetId(draftId),
                    null, null, e.getMessage());
            throw e;
        }
    }

    private BusinessDraft doCreateDraft(Long adviceId) {
        PlatformUser actor = requireReviewer();
        ReviewContext context = loadAuthorizedAdvice(adviceId, true);
        RepairAdvice advice = context.advice();
        requireAccepted(advice);
        BusinessDraft existing = draftRepository.findByAdviceIdAndAdviceVersion(
                advice.getId(), advice.getVersion()).orElse(null);
        if (existing != null) {
            auditService.audit("review", "create_draft", "business_draft", targetId(existing.getId()),
                    null, snapshot(existing), "SUCCESS", null);
            return existing;
        }

        LocalDateTime now = LocalDateTime.now();
        BusinessDraft draft = new BusinessDraft();
        draft.setAdviceId(advice.getId());
        draft.setAdviceVersion(advice.getVersion());
        draft.setDraftType("REPAIR_ADVICE");
        draft.setContentJson(draftContent(advice, context.anomaly()));
        draft.setStatus("DRAFT");
        draft.setIdempotencyKey("advice:" + advice.getId() + ":version:" + advice.getVersion());
        draft.setCreatedBy(actor.userId());
        draft.setCreatedAt(now);
        draft.setUpdatedAt(now);
        BusinessDraft saved = draftRepository.save(draft);
        auditService.audit("review", "create_draft", "business_draft", targetId(saved.getId()),
                null, snapshot(saved), "SUCCESS", null);
        return saved;
    }

    private BusinessDraft recoverExistingDraft(Long adviceId, DataIntegrityViolationException conflict) {
        try {
            BusinessDraft existing = transactions.execute(status -> {
                requireReviewer();
                RepairAdvice advice = loadAuthorizedAdvice(adviceId, true).advice();
                requireAccepted(advice);
                BusinessDraft value = draftRepository.findByAdviceIdAndAdviceVersion(
                        advice.getId(), advice.getVersion()).orElse(null);
                if (value != null) {
                    auditService.audit("review", "create_draft", "business_draft", targetId(value.getId()),
                            null, snapshot(value), "SUCCESS", null);
                }
                return value;
            });
            if (existing == null) {
                throw new IllegalStateException("草稿唯一键冲突且未找到已有草稿，请重试", conflict);
            }
            return existing;
        } catch (RuntimeException e) {
            auditCreateFailure(adviceId, e);
            throw e;
        }
    }

    private BusinessDraft doCompleteDraft(Long draftId, String executionResult) {
        requireReviewer();
        if (executionResult == null || executionResult.isBlank()) {
            throw new IllegalArgumentException("执行结果不能为空");
        }
        BusinessDraft draft = draftRepository.findByIdForUpdate(draftId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "业务草稿不存在"));
        Map<String, Object> before = snapshot(draft);
        ReviewContext context = loadAuthorizedAdvice(draft.getAdviceId(), false);
        if (!Objects.equals(draft.getAdviceVersion(), context.advice().getVersion())) {
            throw new IllegalStateException("草稿版本与建议版本不一致");
        }
        if ("COMPLETED".equals(draft.getStatus())) {
            auditService.audit("review", "complete", "business_draft", targetId(draftId),
                    before, snapshot(draft), "SUCCESS", null);
            return draft;
        }
        if (!"DRAFT".equals(draft.getStatus())) {
            throw new IllegalStateException("仅 DRAFT 草稿可完成");
        }

        String result = executionResult.trim();
        KnowledgeCase value = new KnowledgeCase();
        value.setEquipmentId(context.anomaly().getEquipmentId());
        value.setTitle("异常处置-" + context.anomaly().getEventNo());
        value.setSymptom(context.anomaly().getDescription());
        value.setAction(context.advice().getContent());
        value.setRepairResult(result);
        value.setSourceAnomalyId(context.anomaly().getId());
        value.setSourceDraftId(draft.getId());
        KnowledgeCase savedCase = caseService.saveInternalCase(value);

        LocalDateTime now = LocalDateTime.now();
        draft.setExecutionResult(result);
        draft.setStatus("COMPLETED");
        draft.setCompletedAt(now);
        draft.setUpdatedAt(now);
        draft.setLastError(null);
        BusinessDraft saved = draftRepository.save(draft);
        Map<String, Object> after = new LinkedHashMap<>(snapshot(saved));
        after.put("knowledgeCaseId", savedCase.getId());
        after.put("knowledgeCaseReviewStatus", savedCase.getReviewStatus());
        auditService.audit("review", "complete", "business_draft", targetId(draftId),
                before, after, "SUCCESS", null);
        return saved;
    }

    private void requireAccepted(RepairAdvice advice) {
        if (!"ACCEPTED".equals(advice.getReviewStatus())) {
            throw new IllegalStateException("仅 ACCEPTED 建议可生成草稿");
        }
    }

    private ReviewContext loadAuthorizedAdvice(Long adviceId, boolean forUpdate) {
        RepairAdvice advice = (forUpdate ? adviceRepository.findByIdForUpdate(adviceId)
                : adviceRepository.findById(adviceId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "检修建议不存在"));
        AnalysisReport report = reportRepository.findById(advice.getAnalysisId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "建议关联数据不可用"));
        AnomalyEvent anomaly = anomalyRepository.findById(report.getAnomalyId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "建议关联数据不可用"));
        accessService.requireEquipmentRead(anomaly.getEquipmentId());
        return new ReviewContext(advice, anomaly);
    }

    private PlatformUser requireReviewer() {
        PlatformUser actor = accessService.requireAuthenticated();
        accessService.requirePermission(PlatformAccessService.KNOWLEDGE_REVIEW);
        if (actor.equipmentIds().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限：设备范围为空");
        }
        return actor;
    }

    private String draftContent(RepairAdvice advice, AnomalyEvent anomaly) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("adviceId", advice.getId());
        content.put("adviceVersion", advice.getVersion());
        content.put("analysisId", advice.getAnalysisId());
        content.put("anomalyId", anomaly.getId());
        content.put("eventNo", anomaly.getEventNo());
        content.put("equipmentId", anomaly.getEquipmentId());
        content.put("content", advice.getContent());
        content.put("riskNote", advice.getRiskNote());
        content.put("citationsJson", advice.getCitationsJson());
        content.put("ruleCheckJson", advice.getRuleCheckJson());
        try {
            return objectMapper.writeValueAsString(content);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("草稿内容无法序列化", e);
        }
    }

    private Map<String, Object> snapshot(BusinessDraft value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", value.getId());
        result.put("adviceId", value.getAdviceId());
        result.put("adviceVersion", value.getAdviceVersion());
        result.put("status", value.getStatus());
        result.put("executionResult", value.getExecutionResult());
        result.put("completedAt", value.getCompletedAt());
        return result;
    }

    private void auditCreateFailure(Long adviceId, RuntimeException error) {
        Map<String, Object> attemptedTarget = new LinkedHashMap<>();
        attemptedTarget.put("adviceId", adviceId);
        auditService.auditFailure("review", "create_draft", "business_draft", null,
                null, attemptedTarget, error.getMessage());
    }

    private String targetId(Long id) {
        return id == null ? null : String.valueOf(id);
    }

    private record ReviewContext(RepairAdvice advice, AnomalyEvent anomaly) { }
}
