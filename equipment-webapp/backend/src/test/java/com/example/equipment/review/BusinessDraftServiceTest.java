package com.example.equipment.review;

import com.example.equipment.analysis.entity.AnalysisReport;
import com.example.equipment.analysis.entity.AnomalyEvent;
import com.example.equipment.analysis.entity.RepairAdvice;
import com.example.equipment.analysis.repository.AnalysisReportRepository;
import com.example.equipment.analysis.repository.AnomalyEventRepository;
import com.example.equipment.analysis.repository.RepairAdviceRepository;
import com.example.equipment.knowledge.entity.KnowledgeCase;
import com.example.equipment.knowledge.repository.KnowledgeCaseRepository;
import com.example.equipment.knowledge.repository.KnowledgeChunkRepository;
import com.example.equipment.knowledge.repository.KnowledgeDocumentRepository;
import com.example.equipment.knowledge.service.KnowledgeCaseService;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.review.controller.ReviewController;
import com.example.equipment.review.entity.BusinessDraft;
import com.example.equipment.review.repository.BusinessDraftRepository;
import com.example.equipment.review.service.AdviceReviewService;
import com.example.equipment.review.service.BusinessDraftService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BusinessDraftServiceTest {

    private final RepairAdviceRepository adviceRepo = mock(RepairAdviceRepository.class);
    private final BusinessDraftRepository draftRepo = mock(BusinessDraftRepository.class);
    private final AnalysisReportRepository reportRepo = mock(AnalysisReportRepository.class);
    private final AnomalyEventRepository anomalyRepo = mock(AnomalyEventRepository.class);
    private final KnowledgeCaseService caseService = mock(KnowledgeCaseService.class);
    private final PlatformAuditService auditService = mock(PlatformAuditService.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void pendingOrRejectedAdviceCannotGenerateDraft() {
        RepairAdvice advice = givenAdvice("PENDING_REVIEW");
        BusinessDraftService service = service(expert());

        assertThrows(IllegalStateException.class, () -> service.createDraft(7L));
        advice.setReviewStatus("REJECTED");
        assertThrows(IllegalStateException.class, () -> service.createDraft(7L));

        verify(draftRepo, never()).save(any());
        verify(auditService, times(2)).auditFailure(eq("review"), eq("create_draft"),
                eq("business_draft"), isNull(), isNull(), any(), contains("ACCEPTED"));
    }

    @Test
    void draftCreationFailureAuditKeepsAdviceIdWithoutFakingDraftTarget() {
        givenAdvice("PENDING_REVIEW");
        BusinessDraftService service = service(expert());

        assertThrows(IllegalStateException.class, () -> service.createDraft(7L));

        verify(auditService).auditFailure(eq("review"), eq("create_draft"), eq("business_draft"),
                isNull(), isNull(), argThat(after -> after instanceof Map<?, ?> values
                        && Long.valueOf(7L).equals(values.get("adviceId"))), contains("ACCEPTED"));
    }

    @Test
    void acceptedAdviceCreatesInternalDraftWithServerIdentityAndStableIdempotencyKey() throws Exception {
        givenAdvice("ACCEPTED");
        when(draftRepo.findByAdviceIdAndAdviceVersion(7L, 2)).thenReturn(Optional.empty());
        BusinessDraftService service = service(expert());

        BusinessDraft result = service.createDraft(7L);

        assertEquals(300L, result.getId());
        assertEquals(7L, result.getAdviceId());
        assertEquals(2, result.getAdviceVersion());
        assertEquals("REPAIR_ADVICE", result.getDraftType());
        assertEquals("DRAFT", result.getStatus());
        assertEquals("advice:7:version:2", result.getIdempotencyKey());
        assertEquals("expert-01", result.getCreatedBy());
        assertNull(result.getExternalReference());
        assertNull(result.getExecutionResult());
        assertNull(result.getCompletedAt());
        assertNotNull(result.getCreatedAt());
        assertNotNull(result.getUpdatedAt());
        assertEquals(10L, mapper.readTree(result.getContentJson()).get("anomalyId").asLong());
        assertEquals("原建议", mapper.readTree(result.getContentJson()).get("content").asText());
        verify(draftRepo).save(result);
        verify(auditService).audit(eq("review"), eq("create_draft"), eq("business_draft"), eq("300"),
                isNull(), any(), eq("SUCCESS"), isNull());
    }

    @Test
    void repeatedDraftRequestReturnsSameRecordWithoutAnotherInsert() {
        givenAdvice("ACCEPTED");
        BusinessDraft existing = draft("DRAFT");
        when(draftRepo.findByAdviceIdAndAdviceVersion(7L, 2)).thenReturn(Optional.of(existing));
        BusinessDraftService service = service(expert());

        BusinessDraft first = service.createDraft(7L);
        BusinessDraft second = service.createDraft(7L);

        assertSame(existing, first);
        assertSame(first, second);
        verify(draftRepo, never()).save(any());
        verify(auditService, times(2)).audit(eq("review"), eq("create_draft"), eq("business_draft"),
                eq("300"), isNull(), any(), eq("SUCCESS"), isNull());
    }

    @Test
    void uniqueConstraintConflictReturnsExistingDraftAfterRollback() {
        givenAdvice("ACCEPTED");
        BusinessDraft existing = draft("DRAFT");
        when(draftRepo.findByAdviceIdAndAdviceVersion(7L, 2))
                .thenReturn(Optional.empty(), Optional.of(existing));
        BusinessDraftService service = service(expert());
        when(draftRepo.save(any(BusinessDraft.class)))
                .thenThrow(new DataIntegrityViolationException("uk_business_draft_advice"));

        BusinessDraft result = service.createDraft(7L);

        assertSame(existing, result);
        verify(draftRepo, times(1)).save(any());
        verify(transactionManager, atLeastOnce()).rollback(any());
        verify(auditService).audit(eq("review"), eq("create_draft"), eq("business_draft"), eq("300"),
                isNull(), any(), eq("SUCCESS"), isNull());
        verify(auditService, never()).auditFailure(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void draftCreationRechecksEquipmentScopeEvenWhenRecordAlreadyExists() {
        givenAdvice("ACCEPTED");
        BusinessDraft existing = draft("DRAFT");
        when(draftRepo.findByAdviceIdAndAdviceVersion(7L, 2)).thenReturn(Optional.of(existing));
        PlatformUser foreign = new PlatformUser("expert-02", "其他专家", Set.of("EXPERT"), Set.of(8L));
        BusinessDraftService service = service(foreign);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.createDraft(7L));

        assertEquals(403, statusOf(error));
        assertFalse(String.valueOf(error.getReason()).contains("原建议"));
        verify(draftRepo, never()).findByAdviceIdAndAdviceVersion(any(), anyInt());
        verify(auditService).auditFailure(eq("review"), eq("create_draft"), eq("business_draft"),
                isNull(), isNull(), any(), contains("无权限"));
    }

    @Test
    void completeDraftSavesResultAndCreatesPendingCaseLinkedToRealAnomalyAndDraft() {
        givenAdvice("ACCEPTED");
        BusinessDraft draft = givenDraft("DRAFT");
        when(caseService.saveInternalCase(any())).thenAnswer(invocation -> {
            KnowledgeCase value = invocation.getArgument(0);
            value.setId(900L);
            value.setReviewStatus("PENDING");
            return value;
        });
        BusinessDraftService service = service(expert());

        BusinessDraft result = service.completeDraft(300L, "  已停机检查并联轴器对中  ");

        assertSame(draft, result);
        assertEquals("COMPLETED", draft.getStatus());
        assertEquals("已停机检查并联轴器对中", draft.getExecutionResult());
        assertNotNull(draft.getCompletedAt());
        ArgumentCaptor<KnowledgeCase> captor = ArgumentCaptor.forClass(KnowledgeCase.class);
        verify(caseService).saveInternalCase(captor.capture());
        KnowledgeCase value = captor.getValue();
        assertEquals(7L, value.getEquipmentId());
        assertEquals(10L, value.getSourceAnomalyId());
        assertEquals(300L, value.getSourceDraftId());
        assertEquals("振动升高", value.getSymptom());
        assertEquals("原建议", value.getAction());
        assertEquals("已停机检查并联轴器对中", value.getRepairResult());
        assertNull(value.getSourceDocumentId());
        assertEquals("PENDING", value.getReviewStatus());
        verify(auditService).audit(eq("review"), eq("complete"), eq("business_draft"), eq("300"),
                any(), any(), eq("SUCCESS"), isNull());
    }

    @Test
    void completedDraftIsIdempotentAndNeverAccumulatesDuplicateCases() {
        givenAdvice("ACCEPTED");
        BusinessDraft draft = givenDraft("DRAFT");
        when(caseService.saveInternalCase(any())).thenAnswer(invocation -> invocation.getArgument(0));
        BusinessDraftService service = service(expert());

        BusinessDraft first = service.completeDraft(300L, "执行完成");
        BusinessDraft second = service.completeDraft(300L, "重复请求不应覆盖结果");

        assertSame(first, second);
        assertEquals("执行完成", second.getExecutionResult());
        verify(caseService, times(1)).saveInternalCase(any());
        verify(draftRepo, times(1)).save(draft);
    }

    @Test
    void caseCreationFailureRollsBackWithoutMarkingDraftCompleted() {
        givenAdvice("ACCEPTED");
        BusinessDraft draft = givenDraft("DRAFT");
        when(caseService.saveInternalCase(any())).thenThrow(new IllegalStateException("案例保存失败"));
        BusinessDraftService service = service(expert());

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.completeDraft(300L, "执行结果"));

        assertTrue(error.getMessage().contains("案例保存失败"));
        assertEquals("DRAFT", draft.getStatus());
        assertNull(draft.getExecutionResult());
        assertNull(draft.getCompletedAt());
        verify(draftRepo, never()).save(any());
        verify(transactionManager, atLeastOnce()).rollback(any());
        verify(auditService).auditFailure(eq("review"), eq("complete"), eq("business_draft"), eq("300"),
                any(), isNull(), contains("案例保存失败"));
    }

    @Test
    void missingOrForeignDraftAssociationCannotBeCompletedOrAccumulated() {
        givenAdvice("ACCEPTED");
        BusinessDraft draft = givenDraft("DRAFT");
        BusinessDraftService service = service(expert());
        when(anomalyRepo.findById(10L)).thenReturn(Optional.empty());

        ResponseStatusException missing = assertThrows(ResponseStatusException.class,
                () -> service.completeDraft(300L, "执行结果"));
        assertEquals(404, statusOf(missing));
        assertEquals("DRAFT", draft.getStatus());

        when(anomalyRepo.findById(10L)).thenReturn(Optional.of(anomaly(10L, 8L)));
        ResponseStatusException foreign = assertThrows(ResponseStatusException.class,
                () -> service.completeDraft(300L, "执行结果"));
        assertEquals(403, statusOf(foreign));
        assertEquals("DRAFT", draft.getStatus());
        verify(caseService, never()).saveInternalCase(any());
        verify(draftRepo, never()).save(any());
    }

    @Test
    void completeDraftRequiresNonBlankExecutionResult() {
        BusinessDraftService service = service(expert());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.completeDraft(300L, " \n "));

        assertTrue(error.getMessage().contains("执行结果"));
        verifyNoInteractions(draftRepo, caseService);
        verify(auditService).auditFailure(eq("review"), eq("complete"), eq("business_draft"), eq("300"),
                isNull(), isNull(), contains("执行结果"));
    }

    @Test
    void manualCaseCannotSetInternalSourcesButInternalServicePreservesThemAsPending() {
        KnowledgeCaseRepository caseRepo = mock(KnowledgeCaseRepository.class);
        KnowledgeDocumentRepository documentRepo = mock(KnowledgeDocumentRepository.class);
        KnowledgeChunkRepository chunkRepo = mock(KnowledgeChunkRepository.class);
        PlatformAuditService caseAudit = mock(PlatformAuditService.class);
        when(caseRepo.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        KnowledgeCaseService realService = new KnowledgeCaseService(caseRepo, documentRepo, chunkRepo,
                new PlatformAccessService(this::expert), caseAudit);
        KnowledgeCase manual = knowledgeCase();
        manual.setSourceAnomalyId(10L);
        manual.setSourceDraftId(300L);
        manual.setReviewStatus("PUBLISHED");

        KnowledgeCase savedManual = realService.saveCase(manual);
        assertNull(savedManual.getSourceAnomalyId());
        assertNull(savedManual.getSourceDraftId());
        assertEquals("PENDING", savedManual.getReviewStatus());

        KnowledgeCase internal = knowledgeCase();
        internal.setSourceAnomalyId(10L);
        internal.setSourceDraftId(300L);
        KnowledgeCase savedInternal = realService.saveInternalCase(internal);
        assertEquals(10L, savedInternal.getSourceAnomalyId());
        assertEquals(300L, savedInternal.getSourceDraftId());
        assertEquals("PENDING", savedInternal.getReviewStatus());
        assertEquals("expert-01", savedInternal.getCreatedBy());
        verify(caseRepo, times(2)).save(any());

        KnowledgeCase invalidInternal = knowledgeCase();
        invalidInternal.setSourceAnomalyId(10L);
        assertThrows(IllegalArgumentException.class, () -> realService.saveInternalCase(invalidInternal));
        verify(caseRepo, times(2)).save(any());
    }

    @Test
    void draftListIsServerScopedAndExcludesForeignAdvice() {
        BusinessDraft visible = draft("DRAFT");
        BusinessDraft foreign = draft("DRAFT");
        foreign.setId(301L);
        foreign.setAdviceId(8L);
        when(draftRepo.findAll()).thenReturn(List.of(foreign, visible));
        givenAdvice("ACCEPTED");
        RepairAdvice foreignAdvice = new RepairAdvice();
        foreignAdvice.setId(8L);
        foreignAdvice.setAnalysisId(101L);
        when(adviceRepo.findById(8L)).thenReturn(Optional.of(foreignAdvice));
        when(reportRepo.findById(101L)).thenReturn(Optional.of(report(101L, 11L)));
        when(anomalyRepo.findById(11L)).thenReturn(Optional.of(anomaly(11L, 8L)));
        BusinessDraftService emptyScope = service(new PlatformUser(
                "expert-01", "设备专家", Set.of("EXPERT"), Set.of()));

        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class, emptyScope::list)));
        verify(draftRepo, never()).findAll();

        List<BusinessDraft> result = service(expert()).list();

        assertEquals(List.of(visible), result);
        assertFalse(result.contains(foreign));
    }

    @Test
    void controllerRejectsObjectsArraysNumbersAndBooleansForStringFields() throws Exception {
        AdviceReviewService reviews = mock(AdviceReviewService.class);
        BusinessDraftService drafts = mock(BusinessDraftService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ReviewController(reviews, drafts)).build();

        for (String invalid : List.of("{}", "[]", "7", "true")) {
            mvc.perform(post("/api/review/advice/7/accept").contentType("application/json")
                            .content("{\"comment\":" + invalid + "}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("comment")));
            mvc.perform(post("/api/review/advice/7/revise").contentType("application/json")
                            .content("{\"content\":" + invalid + ",\"comment\":null}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("content")));
            mvc.perform(post("/api/review/advice/7/revise").contentType("application/json")
                            .content("{\"content\":\"有效建议\",\"comment\":" + invalid + "}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("comment")));
            mvc.perform(post("/api/review/advice/7/reject").contentType("application/json")
                            .content("{\"comment\":" + invalid + "}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("comment")));
            mvc.perform(post("/api/review/drafts/300/complete").contentType("application/json")
                            .content("{\"executionResult\":" + invalid + "}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("executionResult")));
        }

        verifyNoInteractions(reviews, drafts);
    }

    @Test
    void controllerAllowsNullableCommentsButRequiresContentAndExecutionResult() throws Exception {
        AdviceReviewService reviews = mock(AdviceReviewService.class);
        BusinessDraftService drafts = mock(BusinessDraftService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ReviewController(reviews, drafts)).build();

        mvc.perform(post("/api/review/advice/7/accept").contentType("application/json")
                        .content("{\"comment\":null}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/review/advice/7/revise").contentType("application/json")
                        .content("{\"content\":\"有效建议\",\"comment\":null}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/review/advice/7/reject").contentType("application/json")
                        .content("{}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/review/advice/7/revise").contentType("application/json")
                        .content("{\"content\":null,\"comment\":\"无效\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("content")));
        mvc.perform(post("/api/review/drafts/300/complete").contentType("application/json")
                        .content("{\"executionResult\":null}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("executionResult")));

        verify(reviews).accept(7L, null);
        verify(reviews).revise(7L, "有效建议", null);
        verify(reviews).reject(7L, null);
        verify(reviews, never()).revise(eq(7L), isNull(), any());
        verifyNoInteractions(drafts);
    }

    @Test
    void controllerExposesDraftAndCompleteRoutesWithExplicitErrors() throws Exception {
        AdviceReviewService reviews = mock(AdviceReviewService.class);
        BusinessDraftService drafts = mock(BusinessDraftService.class);
        BusinessDraft draft = draft("DRAFT");
        when(drafts.createDraft(7L)).thenReturn(draft);
        when(drafts.completeDraft(300L, "执行完成")).thenReturn(draft);
        when(drafts.list()).thenReturn(List.of(draft));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ReviewController(reviews, drafts)).build();

        mvc.perform(post("/api/review/advice/7/draft").contentType("application/json")
                        .content("{\"createdBy\":\"attacker\",\"status\":\"COMPLETED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(300));
        mvc.perform(post("/api/review/drafts/300/complete").contentType("application/json")
                        .content("{\"executionResult\":\"执行完成\",\"createdBy\":\"attacker\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/review/drafts"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(300));
        verify(drafts).createDraft(7L);
        verify(drafts).completeDraft(300L, "执行完成");
        verifyNoInteractions(reviews);

        reset(drafts);
        when(drafts.createDraft(7L)).thenThrow(new IllegalStateException("仅 ACCEPTED 建议可生成草稿"));
        when(drafts.completeDraft(300L, "越权")).thenThrow(new ResponseStatusException(
                HttpStatus.FORBIDDEN, "无权限访问该草稿"));
        mvc.perform(post("/api/review/advice/7/draft"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("仅 ACCEPTED 建议可生成草稿"));
        mvc.perform(post("/api/review/drafts/300/complete").contentType("application/json")
                        .content("{\"executionResult\":\"越权\",\"content\":\"敏感草稿正文\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value("无权限访问该草稿"))
                .andExpect(jsonPath("$.content").doesNotExist());
    }

    private BusinessDraftService service(PlatformUser user) {
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenAnswer(invocation -> new SimpleTransactionStatus());
        when(draftRepo.save(any(BusinessDraft.class))).thenAnswer(invocation -> {
            BusinessDraft value = invocation.getArgument(0);
            if (value.getId() == null) value.setId(300L);
            return value;
        });
        return new BusinessDraftService(adviceRepo, draftRepo, reportRepo, anomalyRepo, caseService,
                new PlatformAccessService(() -> user), auditService, mapper, transactionManager);
    }

    private RepairAdvice givenAdvice(String status) {
        RepairAdvice advice = new RepairAdvice();
        advice.setId(7L);
        advice.setAnalysisId(100L);
        advice.setContent("原建议");
        advice.setRiskNote("需现场核实");
        advice.setCitationsJson("[]");
        advice.setRuleCheckJson("{\"status\":\"PASSED\"}");
        advice.setVersion(2);
        advice.setReviewStatus(status);
        advice.setCreatedAt(LocalDateTime.now());
        advice.setUpdatedAt(LocalDateTime.now());
        when(adviceRepo.findByIdForUpdate(7L)).thenReturn(Optional.of(advice));
        when(adviceRepo.findById(7L)).thenReturn(Optional.of(advice));
        when(reportRepo.findById(100L)).thenReturn(Optional.of(report(100L, 10L)));
        when(anomalyRepo.findById(10L)).thenReturn(Optional.of(anomaly(10L, 7L)));
        return advice;
    }

    private BusinessDraft givenDraft(String status) {
        BusinessDraft draft = draft(status);
        when(draftRepo.findByIdForUpdate(300L)).thenReturn(Optional.of(draft));
        return draft;
    }

    private BusinessDraft draft(String status) {
        BusinessDraft value = new BusinessDraft();
        value.setId(300L);
        value.setAdviceId(7L);
        value.setAdviceVersion(2);
        value.setDraftType("REPAIR_ADVICE");
        value.setContentJson("{\"content\":\"原建议\"}");
        value.setStatus(status);
        value.setIdempotencyKey("advice:7:version:2");
        value.setCreatedBy("expert-01");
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

    private KnowledgeCase knowledgeCase() {
        KnowledgeCase value = new KnowledgeCase();
        value.setEquipmentId(7L);
        value.setTitle("异常处置案例");
        value.setSymptom("振动升高");
        value.setAction("原建议");
        return value;
    }

    private PlatformUser expert() {
        return new PlatformUser("expert-01", "设备专家", Set.of("EXPERT"), Set.of(7L));
    }

    private int statusOf(ResponseStatusException error) {
        return error.getStatusCode().value();
    }
}
