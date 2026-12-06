package com.example.equipment.review.service;

import com.example.equipment.analysis.entity.AnalysisReport;
import com.example.equipment.analysis.entity.AnomalyEvent;
import com.example.equipment.analysis.entity.RepairAdvice;
import com.example.equipment.analysis.repository.AnalysisReportRepository;
import com.example.equipment.analysis.repository.AnomalyEventRepository;
import com.example.equipment.analysis.repository.RepairAdviceRepository;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.review.entity.ReviewTask;
import com.example.equipment.review.repository.ReviewTaskRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class AdviceReviewService {

    private static final String TARGET_TYPE = "REPAIR_ADVICE";

    private final RepairAdviceRepository adviceRepository;
    private final ReviewTaskRepository taskRepository;
    private final AnalysisReportRepository reportRepository;
    private final AnomalyEventRepository anomalyRepository;
    private final PlatformAccessService accessService;
    private final PlatformAuditService auditService;

    @Transactional
    public RepairAdvice accept(Long adviceId, String comment) {
        return review(adviceId, comment, "ACCEPTED", "accept");
    }

    @Transactional
    public RepairAdvice reject(Long adviceId, String comment) {
        return review(adviceId, comment, "REJECTED", "reject");
    }

    @Transactional
    public RepairAdvice revise(Long adviceId, String content, String comment) {
        Map<String, Object> before = null;
        try {
            PlatformUser actor = requireReviewer();
            ReviewContext context = loadAuthorizedAdvice(adviceId, true);
            RepairAdvice old = context.advice();
            before = snapshot(old, currentTask(old));
            requireLatest(old);
            if (!"PENDING_REVIEW".equals(old.getReviewStatus())
                    && !"REJECTED".equals(old.getReviewStatus())) {
                throw new IllegalStateException("仅 PENDING_REVIEW 或 REJECTED 建议可修订");
            }
            if (content == null || content.isBlank()) {
                throw new IllegalArgumentException("建议内容不能为空");
            }

            LocalDateTime now = LocalDateTime.now();
            ReviewTask oldTask = currentTask(old);
            if ("PENDING_REVIEW".equals(old.getReviewStatus())) {
                old.setReviewStatus("REJECTED");
                old.setUpdatedAt(now);
                oldTask.setStatus("REJECTED");
                oldTask.setReviewerId(actor.userId());
                oldTask.setComment(normalize(comment));
                oldTask.setUpdatedAt(now);
                adviceRepository.save(old);
                taskRepository.save(oldTask);
            }

            RepairAdvice revised = new RepairAdvice();
            revised.setAnalysisId(old.getAnalysisId());
            revised.setContent(content.trim());
            revised.setRiskNote(old.getRiskNote());
            revised.setCitationsJson(old.getCitationsJson());
            revised.setRuleCheckJson(old.getRuleCheckJson());
            revised.setVersion(Math.addExact(old.getVersion(), 1));
            revised.setReviewStatus("PENDING_REVIEW");
            revised.setCreatedAt(now);
            revised.setUpdatedAt(now);
            RepairAdvice saved = adviceRepository.save(revised);

            ReviewTask newTask = new ReviewTask();
            newTask.setTargetType(TARGET_TYPE);
            newTask.setTargetId(saved.getId());
            newTask.setVersion(saved.getVersion());
            newTask.setStatus("PENDING_REVIEW");
            newTask.setComment(normalize(comment));
            newTask.setCreatedAt(now);
            newTask.setUpdatedAt(now);
            taskRepository.save(newTask);

            Map<String, Object> after = new LinkedHashMap<>();
            after.put("previousAdviceId", old.getId());
            after.put("adviceId", saved.getId());
            after.put("analysisId", saved.getAnalysisId());
            after.put("version", saved.getVersion());
            after.put("reviewStatus", saved.getReviewStatus());
            auditService.audit("review", "revise", "advice", targetId(adviceId),
                    before, after, "SUCCESS", null);
            return saved;
        } catch (RuntimeException e) {
            auditService.auditFailure("review", "revise", "advice", targetId(adviceId),
                    before, null, e.getMessage());
            throw e;
        }
    }

    @Transactional(readOnly = true)
    public Map<String, Object> get(Long adviceId) {
        requireReviewer();
        ReviewContext context = loadAuthorizedAdvice(adviceId, false);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("advice", context.advice());
        result.put("anomaly", context.anomaly());
        result.put("report", context.report());
        return result;
    }

    @Transactional(readOnly = true)
    public List<ReviewTask> tasks() {
        requireReviewer();
        List<ReviewTask> visible = new ArrayList<>();
        for (ReviewTask task : taskRepository.findAllByOrderByIdDesc()) {
            if (!TARGET_TYPE.equals(task.getTargetType())) continue;
            try {
                ReviewContext context = loadAuthorizedAdvice(task.getTargetId(), false);
                accessService.requireEquipmentRead(context.anomaly().getEquipmentId());
                task.setEquipmentId(context.anomaly().getEquipmentId());
                task.setCreatedBy(context.anomaly().getCreatedBy());
                visible.add(task);
            } catch (ResponseStatusException e) {
                if (e.getStatusCode().value() != HttpStatus.FORBIDDEN.value()
                        && e.getStatusCode().value() != HttpStatus.NOT_FOUND.value()) {
                    throw e;
                }
            }
        }
        return visible;
    }

    private RepairAdvice review(Long adviceId, String comment, String targetStatus, String action) {
        Map<String, Object> before = null;
        try {
            PlatformUser actor = requireReviewer();
            RepairAdvice advice = loadAuthorizedAdvice(adviceId, true).advice();
            ReviewTask task = currentTask(advice);
            before = snapshot(advice, task);
            requireLatest(advice);
            if (!"PENDING_REVIEW".equals(advice.getReviewStatus())) {
                throw new IllegalStateException("仅 PENDING_REVIEW 建议可审核");
            }

            LocalDateTime now = LocalDateTime.now();
            advice.setReviewStatus(targetStatus);
            advice.setUpdatedAt(now);
            task.setStatus(targetStatus);
            task.setReviewerId(actor.userId());
            task.setComment(normalize(comment));
            task.setUpdatedAt(now);
            RepairAdvice saved = adviceRepository.save(advice);
            ReviewTask savedTask = taskRepository.save(task);
            auditService.audit("review", action, "advice", targetId(adviceId),
                    before, snapshot(saved, savedTask), "SUCCESS", null);
            return saved;
        } catch (RuntimeException e) {
            auditService.auditFailure("review", action, "advice", targetId(adviceId),
                    before, null, e.getMessage());
            throw e;
        }
    }

    private ReviewTask currentTask(RepairAdvice advice) {
        return taskRepository.findByTargetTypeAndTargetIdAndVersion(
                        TARGET_TYPE, advice.getId(), advice.getVersion())
                .orElseGet(() -> {
                    LocalDateTime now = LocalDateTime.now();
                    ReviewTask value = new ReviewTask();
                    value.setTargetType(TARGET_TYPE);
                    value.setTargetId(advice.getId());
                    value.setVersion(advice.getVersion());
                    value.setStatus(advice.getReviewStatus());
                    value.setCreatedAt(now);
                    value.setUpdatedAt(now);
                    return value;
                });
    }

    private void requireLatest(RepairAdvice advice) {
        RepairAdvice latest = adviceRepository.findFirstByAnalysisIdOrderByVersionDesc(advice.getAnalysisId())
                .orElseThrow(() -> new IllegalStateException("建议版本链不完整"));
        if (!Objects.equals(latest.getId(), advice.getId())) {
            throw new IllegalStateException("历史建议版本只读，仅最新版本可审核或修订");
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
        return new ReviewContext(advice, report, anomaly);
    }

    private PlatformUser requireReviewer() {
        PlatformUser actor = accessService.requireAuthenticated();
        accessService.requirePermission(PlatformAccessService.KNOWLEDGE_REVIEW);
        if (actor.equipmentIds().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限：设备范围为空");
        }
        return actor;
    }

    private Map<String, Object> snapshot(RepairAdvice advice, ReviewTask task) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("adviceId", advice.getId());
        result.put("analysisId", advice.getAnalysisId());
        result.put("version", advice.getVersion());
        result.put("reviewStatus", advice.getReviewStatus());
        result.put("reviewerId", task.getReviewerId());
        result.put("taskStatus", task.getStatus());
        return result;
    }

    private String normalize(String value) {
        return value == null ? null : value.trim();
    }

    private String targetId(Long id) {
        return id == null ? null : String.valueOf(id);
    }

    private record ReviewContext(RepairAdvice advice, AnalysisReport report, AnomalyEvent anomaly) { }
}
