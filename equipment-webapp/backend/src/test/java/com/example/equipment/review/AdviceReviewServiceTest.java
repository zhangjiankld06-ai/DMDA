package com.example.equipment.review;

import com.example.equipment.analysis.entity.AnalysisReport;
import com.example.equipment.analysis.entity.AnomalyEvent;
import com.example.equipment.analysis.entity.RepairAdvice;
import com.example.equipment.analysis.repository.AnalysisReportRepository;
import com.example.equipment.analysis.repository.AnomalyEventRepository;
import com.example.equipment.analysis.repository.RepairAdviceRepository;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.review.controller.ReviewController;
import com.example.equipment.review.entity.ReviewTask;
import com.example.equipment.review.repository.ReviewTaskRepository;
import com.example.equipment.review.service.AdviceReviewService;
import com.example.equipment.review.service.BusinessDraftService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdviceReviewServiceTest {

    private final RepairAdviceRepository adviceRepo = mock(RepairAdviceRepository.class);
    private final ReviewTaskRepository taskRepo = mock(ReviewTaskRepository.class);
    private final AnalysisReportRepository reportRepo = mock(AnalysisReportRepository.class);
    private final AnomalyEventRepository anomalyRepo = mock(AnomalyEventRepository.class);
    private final PlatformAuditService auditService = mock(PlatformAuditService.class);

    @Test
    void acceptUsesServerIdentityAndAuditsPendingTransition() {
        RepairAdvice advice = givenAdvice("PENDING_REVIEW");
        AdviceReviewService service = service(expert());

        RepairAdvice result = service.accept(7L, "  同意执行  ");

        assertSame(advice, result);
        assertEquals("ACCEPTED", advice.getReviewStatus());
        ArgumentCaptor<ReviewTask> captor = ArgumentCaptor.forClass(ReviewTask.class);
        verify(taskRepo).save(captor.capture());
        ReviewTask task = captor.getValue();
        assertEquals("REPAIR_ADVICE", task.getTargetType());
        assertEquals(7L, task.getTargetId());
        assertEquals(2, task.getVersion());
        assertEquals("ACCEPTED", task.getStatus());
        assertEquals("expert-01", task.getReviewerId());
        assertEquals("同意执行", task.getComment());
        assertNotNull(task.getCreatedAt());
        assertNotNull(task.getUpdatedAt());
        verify(auditService).audit(eq("review"), eq("accept"), eq("advice"), eq("7"),
                argThat(before -> before.toString().contains("PENDING_REVIEW")), any(),
                eq("SUCCESS"), isNull());
    }

    @Test
    void onlyPendingAdviceCanBeAcceptedOrRejected() {
        RepairAdvice advice = givenAdvice("ACCEPTED");
        AdviceReviewService service = service(expert());

        assertThrows(IllegalStateException.class, () -> service.accept(7L, "重复采纳"));
        assertThrows(IllegalStateException.class, () -> service.reject(7L, "重复驳回"));

        assertEquals("ACCEPTED", advice.getReviewStatus());
        verify(adviceRepo, never()).save(any());
        verify(taskRepo, never()).save(any());
        verify(auditService, times(2)).auditFailure(eq("review"), anyString(), eq("advice"), eq("7"),
                any(), isNull(), contains("PENDING_REVIEW"));
    }

    @Test
    void reviseRejectedAdviceCreatesTraceablePendingVersionAndKeepsOldContent() {
        RepairAdvice old = givenAdvice("REJECTED");
        AdviceReviewService service = service(expert());

        RepairAdvice revised = service.revise(7L, "  修订后的检查建议  ", "重新提交");

        assertNotSame(old, revised);
        assertEquals(8L, revised.getId());
        assertEquals(100L, revised.getAnalysisId());
        assertEquals(3, revised.getVersion());
        assertEquals("PENDING_REVIEW", revised.getReviewStatus());
        assertEquals("修订后的检查建议", revised.getContent());
        assertEquals(old.getRiskNote(), revised.getRiskNote());
        assertEquals(old.getCitationsJson(), revised.getCitationsJson());
        assertEquals(old.getRuleCheckJson(), revised.getRuleCheckJson());
        assertEquals("原建议", old.getContent());
        assertEquals("REJECTED", old.getReviewStatus());
        assertNotNull(revised.getCreatedAt());
        verify(adviceRepo, times(1)).save(revised);
        verify(taskRepo).save(argThat(task -> task.getTargetId().equals(8L)
                && task.getVersion() == 3 && "PENDING_REVIEW".equals(task.getStatus())
                && task.getReviewerId() == null));
        verify(auditService).audit(eq("review"), eq("revise"), eq("advice"), eq("7"),
                any(), argThat(after -> after.toString().contains("8")), eq("SUCCESS"), isNull());
    }

    @Test
    void revisePendingAdviceClosesOldTaskAndOldVersionBecomesReadOnly() {
        RepairAdvice old = givenAdvice("PENDING_REVIEW");
        ReviewTask oldTask = task(70L, 7L, 2, "PENDING_REVIEW");
        when(taskRepo.findByTargetTypeAndTargetIdAndVersion("REPAIR_ADVICE", 7L, 2))
                .thenReturn(Optional.of(oldTask));
        AdviceReviewService service = service(expert());

        RepairAdvice revised = service.revise(7L, "第二版建议", "待审核修订");

        assertEquals("REJECTED", old.getReviewStatus());
        assertEquals("REJECTED", oldTask.getStatus());
        assertEquals("expert-01", oldTask.getReviewerId());
        assertEquals("PENDING_REVIEW", revised.getReviewStatus());
        when(adviceRepo.findFirstByAnalysisIdOrderByVersionDesc(100L)).thenReturn(Optional.of(revised));
        assertThrows(IllegalStateException.class, () -> service.accept(7L, "修改旧版本"));
        assertThrows(IllegalStateException.class, () -> service.revise(7L, "再次修改旧版本", "非法"));
        verify(adviceRepo, times(2)).save(any(RepairAdvice.class));
        verify(taskRepo, times(2)).save(any(ReviewTask.class));
    }

    @Test
    void acceptedAdviceAndHistoricalVersionCannotEnterReviewAgain() {
        RepairAdvice accepted = givenAdvice("ACCEPTED");
        AdviceReviewService service = service(expert());
        assertThrows(IllegalStateException.class,
                () -> service.revise(7L, "修改已采纳建议", "非法"));

        accepted.setReviewStatus("PENDING_REVIEW");
        RepairAdvice latest = advice(8L, "PENDING_REVIEW", 3);
        when(adviceRepo.findFirstByAnalysisIdOrderByVersionDesc(100L)).thenReturn(Optional.of(latest));
        assertThrows(IllegalStateException.class, () -> service.accept(7L, "审核历史版本"));

        verify(adviceRepo, never()).save(any());
        verify(taskRepo, never()).save(any());
    }

    @Test
    void reviseRequiresNonBlankContent() {
        givenAdvice("REJECTED");
        AdviceReviewService service = service(expert());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.revise(7L, " \n ", "空修订"));

        assertTrue(error.getMessage().contains("不能为空"));
        verify(adviceRepo, never()).save(any());
        verify(taskRepo, never()).save(any());
        verify(auditService).auditFailure(eq("review"), eq("revise"), eq("advice"), eq("7"),
                any(), isNull(), contains("不能为空"));
    }

    @Test
    void everyReviewWriteRechecksRoleAndEquipmentScope() {
        RepairAdvice foreignAdvice = givenAdvice("PENDING_REVIEW");
        AdviceReviewService noRole = service(new PlatformUser(
                "user-01", "无角色用户", Set.of(), Set.of(7L)));
        AdviceReviewService foreign = service(expert());
        foreignAdvice.setAnalysisId(101L);
        AnalysisReport foreignReport = report(101L, 11L);
        AnomalyEvent foreignAnomaly = anomaly(11L, 8L);
        when(reportRepo.findById(101L)).thenReturn(Optional.of(foreignReport));
        when(anomalyRepo.findById(11L)).thenReturn(Optional.of(foreignAnomaly));

        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> noRole.accept(7L, "无角色"))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> foreign.accept(7L, "越权采纳"))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> foreign.revise(7L, "越权修订", "越权"))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> foreign.reject(7L, "越权驳回"))));

        assertEquals("PENDING_REVIEW", foreignAdvice.getReviewStatus());
        verify(adviceRepo, never()).save(any());
        verify(taskRepo, never()).save(any());
        verify(auditService, times(4)).auditFailure(eq("review"), anyString(), eq("advice"), eq("7"),
                any(), isNull(), contains("无权限"));
    }

    @Test
    void tasksFailClosedAndOnlyReturnAdviceInCurrentEquipmentScope() {
        ReviewTask visible = task(70L, 7L, 2, "PENDING_REVIEW");
        ReviewTask foreign = task(71L, 8L, 1, "PENDING_REVIEW");
        when(taskRepo.findAllByOrderByIdDesc()).thenReturn(List.of(visible, foreign));
        RepairAdvice visibleAdvice = advice(7L, "PENDING_REVIEW", 2);
        RepairAdvice foreignAdvice = advice(8L, "PENDING_REVIEW", 1);
        when(adviceRepo.findById(7L)).thenReturn(Optional.of(visibleAdvice));
        when(adviceRepo.findById(8L)).thenReturn(Optional.of(foreignAdvice));
        when(reportRepo.findById(100L)).thenReturn(Optional.of(report(100L, 10L)));
        when(reportRepo.findById(101L)).thenReturn(Optional.of(report(101L, 11L)));
        when(anomalyRepo.findById(10L)).thenReturn(Optional.of(anomaly(10L, 7L)));
        when(anomalyRepo.findById(11L)).thenReturn(Optional.of(anomaly(11L, 8L)));
        AdviceReviewService service = service(expert());
        AdviceReviewService emptyScope = service(new PlatformUser(
                "expert-01", "设备专家", Set.of("EXPERT"), Set.of()));

        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class, emptyScope::tasks)));
        verify(taskRepo, never()).findAllByOrderByIdDesc();
        List<ReviewTask> result = service.tasks();

        assertEquals(List.of(visible), result);
        assertFalse(result.contains(foreign));
    }

    @Test
    void adviceDetailIsReadOnlyAndFailsClosedForForeignEquipment() {
        RepairAdvice advice = givenAdvice("ACCEPTED");
        when(adviceRepo.findById(7L)).thenReturn(Optional.of(advice));

        Map<String, Object> detail = service(expert()).get(7L);

        assertSame(advice, detail.get("advice"));
        assertEquals(10L, ((AnomalyEvent) detail.get("anomaly")).getId());
        assertEquals(100L, ((AnalysisReport) detail.get("report")).getId());
        PlatformUser foreign = new PlatformUser("expert-02", "其他专家", Set.of("EXPERT"), Set.of(8L));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> service(foreign).get(7L))));
        verify(adviceRepo, never()).save(any());
    }

    @Test
    void controllerExposesReviewRoutesWithoutBindingReviewerIdentity() throws Exception {
        AdviceReviewService reviews = mock(AdviceReviewService.class);
        BusinessDraftService drafts = mock(BusinessDraftService.class);
        RepairAdvice advice = advice(7L, "ACCEPTED", 2);
        RepairAdvice revised = advice(8L, "PENDING_REVIEW", 3);
        ReviewTask task = task(70L, 8L, 3, "PENDING_REVIEW");
        when(reviews.accept(7L, "同意")).thenReturn(advice);
        when(reviews.revise(7L, "修订建议", "重新提交")).thenReturn(revised);
        when(reviews.reject(7L, "不采纳")).thenReturn(advice);
        when(reviews.tasks()).thenReturn(List.of(task));
        when(reviews.get(7L)).thenReturn(Map.of("advice", advice));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ReviewController(reviews, drafts)).build();

        mvc.perform(post("/api/review/advice/7/accept").contentType("application/json")
                        .content("{\"comment\":\"同意\",\"reviewerId\":\"attacker\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(7));
        mvc.perform(post("/api/review/advice/7/revise").contentType("application/json")
                        .content("{\"content\":\"修订建议\",\"comment\":\"重新提交\",\"reviewerId\":\"attacker\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(3));
        mvc.perform(post("/api/review/advice/7/reject").contentType("application/json")
                        .content("{\"comment\":\"不采纳\",\"reviewerId\":\"attacker\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/review/tasks"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(70));
        mvc.perform(get("/api/review/advice/7"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.advice.id").value(7));

        verify(reviews).accept(7L, "同意");
        verify(reviews).revise(7L, "修订建议", "重新提交");
        verify(reviews).reject(7L, "不采纳");
        verifyNoInteractions(drafts);
    }

    @Test
    void controllerReturnsExplicitErrorsWithoutLeakingAdviceContent() throws Exception {
        AdviceReviewService reviews = mock(AdviceReviewService.class);
        BusinessDraftService drafts = mock(BusinessDraftService.class);
        when(reviews.accept(7L, "越权")).thenThrow(new ResponseStatusException(
                HttpStatus.FORBIDDEN, "无权限执行审核"));
        when(reviews.revise(7L, " ", "空内容")).thenThrow(new IllegalArgumentException("建议内容不能为空"));
        when(reviews.reject(7L, "重复")).thenThrow(new IllegalStateException("仅 PENDING_REVIEW 建议可审核"));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ReviewController(reviews, drafts)).build();

        mvc.perform(post("/api/review/advice/7/accept").contentType("application/json")
                        .content("{\"comment\":\"越权\",\"content\":\"敏感建议正文\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value("无权限执行审核"))
                .andExpect(jsonPath("$.content").doesNotExist());
        mvc.perform(post("/api/review/advice/7/revise").contentType("application/json")
                        .content("{\"content\":\" \",\"comment\":\"空内容\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("建议内容不能为空"));
        mvc.perform(post("/api/review/advice/7/reject").contentType("application/json")
                        .content("{\"comment\":\"重复\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("仅 PENDING_REVIEW 建议可审核"));
    }

    private AdviceReviewService service(PlatformUser user) {
        when(adviceRepo.save(any(RepairAdvice.class))).thenAnswer(invocation -> {
            RepairAdvice value = invocation.getArgument(0);
            if (value.getId() == null) value.setId(8L);
            return value;
        });
        when(taskRepo.save(any(ReviewTask.class))).thenAnswer(invocation -> {
            ReviewTask value = invocation.getArgument(0);
            if (value.getId() == null) value.setId(71L);
            return value;
        });
        return new AdviceReviewService(adviceRepo, taskRepo, reportRepo, anomalyRepo,
                new PlatformAccessService(() -> user), auditService);
    }

    private RepairAdvice givenAdvice(String status) {
        RepairAdvice advice = advice(7L, status, 2);
        when(adviceRepo.findByIdForUpdate(7L)).thenReturn(Optional.of(advice));
        when(adviceRepo.findFirstByAnalysisIdOrderByVersionDesc(100L)).thenReturn(Optional.of(advice));
        when(reportRepo.findById(100L)).thenReturn(Optional.of(report(100L, 10L)));
        when(anomalyRepo.findById(10L)).thenReturn(Optional.of(anomaly(10L, 7L)));
        return advice;
    }

    private RepairAdvice advice(Long id, String status, int version) {
        RepairAdvice value = new RepairAdvice();
        value.setId(id);
        value.setAnalysisId(id != null && id == 8L ? 101L : 100L);
        value.setContent("原建议");
        value.setRiskNote("需现场核实");
        value.setCitationsJson("[{\"citationId\":\"CASE-1\"}]");
        value.setRuleCheckJson("{\"status\":\"PASSED\"}");
        value.setVersion(version);
        value.setReviewStatus(status);
        value.setCreatedAt(LocalDateTime.now());
        value.setUpdatedAt(LocalDateTime.now());
        return value;
    }

    private ReviewTask task(Long id, Long adviceId, int version, String status) {
        ReviewTask value = new ReviewTask();
        value.setId(id);
        value.setTargetType("REPAIR_ADVICE");
        value.setTargetId(adviceId);
        value.setVersion(version);
        value.setStatus(status);
        value.setCreatedAt(LocalDateTime.now());
        value.setUpdatedAt(LocalDateTime.now());
        return value;
    }

    private AnalysisReport report(Long id, Long anomalyId) {
        AnalysisReport value = new AnalysisReport();
        value.setId(id);
        value.setAnomalyId(anomalyId);
        return value;
    }

    private AnomalyEvent anomaly(Long id, Long equipmentId) {
        AnomalyEvent value = new AnomalyEvent();
        value.setId(id);
        value.setEquipmentId(equipmentId);
        value.setEventNo("ANOM-" + id);
        value.setDescription("振动升高");
        return value;
    }

    private PlatformUser expert() {
        return new PlatformUser("expert-01", "设备专家", Set.of("EXPERT"), Set.of(7L));
    }

    private int statusOf(ResponseStatusException error) {
        return error.getStatusCode().value();
    }
}
