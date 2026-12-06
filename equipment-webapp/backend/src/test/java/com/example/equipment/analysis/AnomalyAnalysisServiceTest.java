package com.example.equipment.analysis;

import com.example.equipment.agent.DeepSeekClient;
import com.example.equipment.analysis.controller.AnalysisController;
import com.example.equipment.analysis.entity.AnalysisReport;
import com.example.equipment.analysis.entity.AnomalyEvent;
import com.example.equipment.analysis.entity.RepairAdvice;
import com.example.equipment.analysis.repository.AnalysisReportRepository;
import com.example.equipment.analysis.repository.AnomalyEventRepository;
import com.example.equipment.analysis.repository.RepairAdviceRepository;
import com.example.equipment.analysis.service.AnomalyAnalysisService;
import com.example.equipment.analysis.service.DeepSeekModelGateway;
import com.example.equipment.analysis.service.ModelGateway;
import com.example.equipment.entity.Equipment;
import com.example.equipment.knowledge.entity.KnowledgeCase;
import com.example.equipment.knowledge.entity.KnowledgeChunk;
import com.example.equipment.knowledge.entity.KnowledgeDocument;
import com.example.equipment.knowledge.repository.KnowledgeCaseRepository;
import com.example.equipment.knowledge.repository.KnowledgeChunkRepository;
import com.example.equipment.knowledge.repository.KnowledgeDocumentRepository;
import com.example.equipment.knowledge.service.KnowledgeSearchService;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.repository.EquipmentRepository;
import com.example.equipment.review.entity.ReviewTask;
import com.example.equipment.review.repository.ReviewTaskRepository;
import com.example.equipment.review.service.AdviceReviewService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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

class AnomalyAnalysisServiceTest {

    private final AnomalyEventRepository anomalyRepo = mock(AnomalyEventRepository.class);
    private final AnalysisReportRepository reportRepo = mock(AnalysisReportRepository.class);
    private final RepairAdviceRepository adviceRepo = mock(RepairAdviceRepository.class);
    private final ReviewTaskRepository reviewTaskRepo = mock(ReviewTaskRepository.class);
    private final EquipmentRepository equipmentRepo = mock(EquipmentRepository.class);
    private final KnowledgeSearchService knowledgeSearch = mock(KnowledgeSearchService.class);
    private final KnowledgeDocumentRepository documentRepo = mock(KnowledgeDocumentRepository.class);
    private final KnowledgeChunkRepository chunkRepo = mock(KnowledgeChunkRepository.class);
    private final KnowledgeCaseRepository caseRepo = mock(KnowledgeCaseRepository.class);
    private final ModelGateway modelGateway = mock(ModelGateway.class);
    private final PlatformAuditService auditService = mock(PlatformAuditService.class);
    private final DeepSeekClient llm = mock(DeepSeekClient.class);
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void registerUsesServerIdentityEquipmentAccessAndUniqueEventNumbers() {
        givenEquipment();
        AnomalyAnalysisService service = service(expert());

        AnomalyEvent first = service.register(7L, "  振动升高  ");
        AnomalyEvent second = service.register(7L, "轴承温度波动");

        assertTrue(first.getEventNo().matches("^ANOM-[0-9a-f-]{36}$"));
        assertTrue(second.getEventNo().startsWith("ANOM-"));
        assertNotEquals(first.getEventNo(), second.getEventNo());
        assertEquals("振动升高", first.getDescription());
        assertEquals("REGISTERED", first.getStatus());
        assertEquals("MANUAL", first.getSource());
        assertEquals("expert-01", first.getCreatedBy());
        assertNotNull(first.getCreatedAt());
        assertNotNull(first.getUpdatedAt());
        verify(auditService, times(2)).audit(eq("analysis"), eq("register"), eq("anomaly"),
                eq("10"), isNull(), any(), eq("SUCCESS"), isNull());
    }

    @Test
    void registerRejectsBlankAndOverlongDescriptionWithExplicitLimit() {
        givenEquipment();
        AnomalyAnalysisService service = service(expert());

        IllegalArgumentException blank = assertThrows(IllegalArgumentException.class,
                () -> service.register(7L, " \n\t "));
        IllegalArgumentException overlong = assertThrows(IllegalArgumentException.class,
                () -> service.register(7L, "振".repeat(2001)));

        assertTrue(blank.getMessage().contains("不能为空"));
        assertTrue(overlong.getMessage().contains("2000"));
        verify(anomalyRepo, never()).save(any());
    }

    @Test
    void anonymousOrForeignEquipmentRegistrationFailsBeforeDeviceDataRead() {
        AnomalyAnalysisService anonymous = service(null);
        AnomalyAnalysisService foreign = service(expert());

        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> anonymous.register(7L, "振动升高"))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class,
                () -> foreign.register(8L, "其他设备异常"))));

        verifyNoInteractions(equipmentRepo, anomalyRepo);
        verify(auditService, times(2)).auditFailure(eq("analysis"), eq("register"), eq("anomaly"),
                isNull(), isNull(), any(), contains("无权限"));
    }

    @Test
    void noPublishedEvidenceReturnsInsufficientInsteadOfDiagnosis() {
        givenAnomaly();
        when(knowledgeSearch.search(7L, "振动升高", 8)).thenReturn(List.of());
        AnomalyAnalysisService service = service(expert());

        Map<String, Object> result = service.analyze(10L);

        assertEquals("INSUFFICIENT_EVIDENCE", result.get("status"));
        assertNull(result.get("advice"));
        AnalysisReport report = (AnalysisReport) result.get("report");
        assertEquals("INSUFFICIENT_EVIDENCE", report.getStatus());
        assertEquals("[]", report.getEvidenceJson());
        assertNull(report.getModelVersion());
        assertEquals("INSUFFICIENT_EVIDENCE", anomalyRepo.findById(10L).orElseThrow().getStatus());
        verifyNoInteractions(modelGateway);
        verify(adviceRepo, never()).save(any());
        verify(auditService).audit(eq("analysis"), eq("analyze"), eq("analysis_report"),
                eq("100"), isNull(), any(), eq("INSUFFICIENT_EVIDENCE"), isNull());
    }

    @Test
    void adviceEndpointCannotGenerateAdviceWithoutReliableEvidence() {
        givenAnomaly();
        when(knowledgeSearch.search(7L, "振动升高", 8)).thenReturn(List.of());
        AnomalyAnalysisService service = service(expert());

        Map<String, Object> result = service.advice(10L);

        assertEquals("INSUFFICIENT_EVIDENCE", result.get("status"));
        assertNull(result.get("advice"));
        verifyNoInteractions(modelGateway);
        verify(adviceRepo, never()).save(any());
    }

    @Test
    void modelCannotInventCitationOutsideEvidenceSet() {
        givenAnomaly();
        when(knowledgeSearch.search(7L, "振动升高", 8)).thenReturn(List.of(caseEvidence(11L)));
        when(modelGateway.generateAdvice(any())).thenReturn(validOutput("CASE-FAKE"));
        when(modelGateway.modelVersion()).thenReturn("test-model-v1");
        AnomalyAnalysisService service = service(expert());

        ModelGateway.OutputRejectedException error = assertThrows(ModelGateway.OutputRejectedException.class,
                () -> service.analyze(10L));

        assertTrue(error.getMessage().contains("引用"));
        ArgumentCaptor<AnalysisReport> captor = ArgumentCaptor.forClass(AnalysisReport.class);
        verify(reportRepo).save(captor.capture());
        AnalysisReport report = captor.getValue();
        assertEquals("MODEL_OUTPUT_REJECTED", report.getStatus());
        assertNull(report.getSummary());
        assertTrue(report.getFailureReason().contains("引用"));
        assertEquals("test-model-v1", report.getModelVersion());
        assertEquals("MODEL_OUTPUT_REJECTED", anomalyRepo.findById(10L).orElseThrow().getStatus());
        verify(adviceRepo, never()).save(any());
        verify(auditService).audit(eq("analysis"), eq("analyze"), eq("analysis_report"),
                eq("100"), isNull(), any(), eq("MODEL_OUTPUT_REJECTED"), contains("引用"));
    }

    @Test
    void missingFieldsWrongTypesAndEmptyAdviceAreRejectedWithoutPersistingDiagnosis() {
        givenAnomaly();
        when(knowledgeSearch.search(7L, "振动升高", 8)).thenReturn(List.of(caseEvidence(11L)));
        List<Map<String, Object>> invalidOutputs = new ArrayList<>();
        invalidOutputs.add(null);
        invalidOutputs.add(new LinkedHashMap<>(Map.of("summary", "建议检查", "checkItems", List.of("检查"),
                "riskNote", "需审核")));
        Map<String, Object> emptyItems = validOutput("CASE-11");
        emptyItems.put("checkItems", List.of());
        invalidOutputs.add(emptyItems);
        Map<String, Object> blankSummary = validOutput("CASE-11");
        blankSummary.put("summary", " ");
        invalidOutputs.add(blankSummary);
        Map<String, Object> emptyCitations = validOutput("CASE-11");
        emptyCitations.put("citationIds", List.of());
        invalidOutputs.add(emptyCitations);
        Map<String, Object> wrongItems = validOutput("CASE-11");
        wrongItems.put("checkItems", "检查联轴器");
        invalidOutputs.add(wrongItems);
        int[] nextOutput = {0};
        when(modelGateway.generateAdvice(any())).thenAnswer(invocation ->
                invalidOutputs.get(nextOutput[0]++));
        AnomalyAnalysisService service = service(expert());

        for (Map<String, Object> ignored : invalidOutputs) {
            assertThrows(ModelGateway.OutputRejectedException.class, () -> service.analyze(10L));
        }

        verify(reportRepo, times(invalidOutputs.size())).save(argThat(report ->
                "MODEL_OUTPUT_REJECTED".equals(report.getStatus()) && report.getSummary() == null));
        verify(adviceRepo, never()).save(any());
    }

    @Test
    void invalidJsonFromDeepSeekIsRejectedAndRecordedWithoutRealModelCall() {
        givenAnomaly();
        when(knowledgeSearch.search(7L, "振动升高", 8)).thenReturn(List.of(caseEvidence(11L)));
        when(llm.configured()).thenReturn(true);
        when(llm.chat(anyList(), anyList(), isNull(), eq(true))).thenReturn(llmResponse("{not-json"));
        AnomalyAnalysisService service = service(expert(), new DeepSeekModelGateway(llm, mapper));

        assertThrows(ModelGateway.OutputRejectedException.class, () -> service.analyze(10L));

        verify(reportRepo).save(argThat(report -> "MODEL_OUTPUT_REJECTED".equals(report.getStatus())
                && report.getFailureReason().contains("JSON")));
        verify(adviceRepo, never()).save(any());
    }

    @Test
    void modelUnavailableReturnsOnlyCasesAndProfessionalReviewMessage() {
        givenAnomaly();
        Map<String, Object> historicalCase = caseEvidence(11L);
        historicalCase.put("caseSummary", "历史案例原因：联轴器不对中；历史措施：停机检查");
        when(knowledgeSearch.search(7L, "振动升高", 8))
                .thenReturn(List.of(historicalCase, documentEvidence(90L)));
        when(modelGateway.generateAdvice(any())).thenThrow(new ModelGateway.UnavailableException("模型断连"));
        AnomalyAnalysisService service = service(expert());

        Map<String, Object> result = service.analyze(10L);

        assertEquals("CASE_SEARCH_ONLY", result.get("status"));
        assertEquals("请专业人员结合现场情况判断", result.get("message"));
        assertNull(result.get("advice"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> cases = (List<Map<String, Object>>) result.get("cases");
        assertEquals(1, cases.size());
        assertEquals("CASE-11", cases.get(0).get("citationId"));
        assertTrue(String.valueOf(cases.get(0).get("caseSummary")).contains("历史案例原因"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> evidence = (List<Map<String, Object>>) result.get("evidence");
        assertEquals(cases, evidence);
        AnalysisReport report = (AnalysisReport) result.get("report");
        assertEquals("请专业人员结合现场情况判断", report.getSummary());
        assertFalse(report.getSummary().contains("当前故障为"));
        verify(adviceRepo, never()).save(any());
    }

    @Test
    void validAdviceIsPendingReviewWithEvidenceRulesModelVersionAndTime() throws Exception {
        givenAnomaly();
        when(knowledgeSearch.search(7L, "振动升高", 8)).thenReturn(List.of(caseEvidence(11L)));
        when(modelGateway.generateAdvice(any())).thenReturn(validOutput("CASE-11"));
        when(modelGateway.modelVersion()).thenReturn("test-model-v1");
        AnomalyAnalysisService service = service(expert());

        Map<String, Object> result = service.analyze(10L);

        assertEquals("COMPLETED", result.get("status"));
        AnalysisReport report = (AnalysisReport) result.get("report");
        RepairAdvice advice = (RepairAdvice) result.get("advice");
        assertEquals("test-model-v1", report.getModelVersion());
        assertNotNull(report.getCreatedAt());
        assertEquals("PENDING_REVIEW", advice.getReviewStatus());
        assertEquals(1, advice.getVersion());
        assertNotNull(advice.getCreatedAt());
        assertTrue(advice.getContent().contains("检查联轴器"));
        assertEquals("CASE-11", mapper.readTree(advice.getCitationsJson()).get(0).get("citationId").asText());
        assertEquals("PASSED", mapper.readTree(advice.getRuleCheckJson()).get("status").asText());
        assertTrue(mapper.readTree(report.getEvidenceJson()).get(0).get("excerpt").asText().contains("历史案例"));
        verify(auditService).audit(eq("analysis"), eq("analyze"), eq("analysis_report"),
                eq("100"), isNull(), any(), eq("SUCCESS"), isNull());
    }

    @Test
    void generatedAdviceCreatesPendingTaskVisibleThroughReviewService() {
        givenAnomaly();
        when(knowledgeSearch.search(7L, "振动升高", 8)).thenReturn(List.of(caseEvidence(11L)));
        when(modelGateway.generateAdvice(any())).thenReturn(validOutput("CASE-11"));
        when(modelGateway.modelVersion()).thenReturn("test-model-v1");
        List<ReviewTask> storedTasks = new ArrayList<>();
        when(reviewTaskRepo.save(any(ReviewTask.class))).thenAnswer(invocation -> {
            ReviewTask value = invocation.getArgument(0);
            value.setId(300L);
            storedTasks.add(value);
            return value;
        });
        when(reviewTaskRepo.findAllByOrderByIdDesc()).thenAnswer(invocation ->
                storedTasks.stream().map(this::storedTaskCopy).toList());
        AnomalyAnalysisService analysis = service(expert());

        Map<String, Object> generated = analysis.analyze(10L);
        RepairAdvice advice = (RepairAdvice) generated.get("advice");
        AnalysisReport report = (AnalysisReport) generated.get("report");
        when(adviceRepo.findById(200L)).thenReturn(Optional.of(advice));
        when(reportRepo.findById(100L)).thenReturn(Optional.of(report));
        AdviceReviewService reviews = new AdviceReviewService(adviceRepo, reviewTaskRepo, reportRepo,
                anomalyRepo, new PlatformAccessService(this::expert), auditService);

        List<ReviewTask> tasks = reviews.tasks();

        assertEquals(1, tasks.size(), "生成建议后必须立即存在审核任务");
        ReviewTask task = tasks.get(0);
        assertEquals("REPAIR_ADVICE", task.getTargetType());
        assertEquals(200L, task.getTargetId());
        assertEquals(1, task.getVersion());
        assertEquals("PENDING_REVIEW", task.getStatus());
        assertNull(task.getReviewerId());
        assertNotNull(task.getCreatedAt());
        assertEquals(7L, task.getEquipmentId());
        assertEquals("expert-01", task.getCreatedBy());
    }

    @Test
    void analysisRollbackIncludesTheInitialReviewTask() {
        givenAnomaly();
        when(knowledgeSearch.search(7L, "振动升高", 8)).thenReturn(List.of(caseEvidence(11L)));
        when(modelGateway.generateAdvice(any())).thenReturn(validOutput("CASE-11"));
        when(modelGateway.modelVersion()).thenReturn("test-model-v1");
        AnomalyAnalysisService analysis = service(expert());
        doThrow(new IllegalStateException("异常状态更新失败")).when(anomalyRepo).save(any(AnomalyEvent.class));
        RecordingTransactionManager transactionManager = new RecordingTransactionManager();
        ProxyFactory proxyFactory = new ProxyFactory(analysis);
        proxyFactory.addAdvice(new TransactionInterceptor(
                transactionManager, new AnnotationTransactionAttributeSource()));
        AnomalyAnalysisService transactionalAnalysis = (AnomalyAnalysisService) proxyFactory.getProxy();

        assertThrows(IllegalStateException.class, () -> transactionalAnalysis.analyze(10L));

        verify(reviewTaskRepo).save(argThat(task -> task.getTargetId().equals(200L)
                && task.getVersion() == 1 && "PENDING_REVIEW".equals(task.getStatus())));
        assertEquals(0, transactionManager.commits);
        assertEquals(1, transactionManager.rollbacks);
    }

    @Test
    void analysisAndAdviceReadsRecheckStoredEvidencePermissionScope() throws Exception {
        givenAnomaly();
        AnalysisReport report = storedReport();
        RepairAdvice advice = storedAdvice();
        KnowledgeCase published = publishedCase();
        when(reportRepo.findFirstByAnomalyIdOrderByIdDesc(10L)).thenReturn(Optional.of(report));
        when(adviceRepo.findFirstByAnalysisIdOrderByVersionDesc(100L)).thenReturn(Optional.of(advice));
        when(caseRepo.findById(11L)).thenReturn(Optional.of(published));
        AnomalyAnalysisService service = service(expert(), modelGateway, realKnowledgeSearch(expert()));

        Map<String, Object> visible = service.get(10L);
        assertSame(advice, visible.get("advice"));
        assertEquals("CASE-11", service.evidence(10L).get(0).get("citationId"));

        published.setPermissionScope("PLATFORM_ADMIN");
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class, () -> service.get(10L))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class, () -> service.evidence(10L))));
        verify(caseRepo, never()).findSearchable(any(), any());
    }

    @Test
    void historicalCaseFallingOutOfCurrentTopEightRemainsReadable() throws Exception {
        givenAnomaly();
        AnalysisReport report = storedReport();
        RepairAdvice advice = storedAdvice();
        when(reportRepo.findFirstByAnomalyIdOrderByIdDesc(10L)).thenReturn(Optional.of(report));
        when(adviceRepo.findFirstByAnalysisIdOrderByVersionDesc(100L)).thenReturn(Optional.of(advice));
        when(caseRepo.findById(11L)).thenReturn(Optional.of(publishedCase()));
        when(caseRepo.findSearchable(7L, List.of("EXPERT"))).thenReturn(List.of());
        AnomalyAnalysisService service = service(expert(), modelGateway, realKnowledgeSearch(expert()));

        Map<String, Object> result = service.get(10L);

        assertSame(advice, result.get("advice"));
        assertEquals("CASE-11", service.evidence(10L).get(0).get("citationId"));
        verify(caseRepo, never()).findSearchable(any(), any());
        verify(documentRepo, never()).findSearchable(any(), any());
    }

    @Test
    void historicalDocumentEvidenceIsRejectedAfterPublicationIsWithdrawn() throws Exception {
        givenAnomaly();
        AnalysisReport report = storedDocumentReport();
        KnowledgeDocument withdrawn = document(5L, "REVIEWED", "PARSED");
        withdrawn.setTitle("振动升高取消发布文档");
        KnowledgeChunk chunk = chunk(90L, 5L, "振动升高取消发布原文");
        when(reportRepo.findFirstByAnomalyIdOrderByIdDesc(10L)).thenReturn(Optional.of(report));
        when(documentRepo.findById(5L)).thenReturn(Optional.of(withdrawn));
        when(documentRepo.findSearchable(7L, List.of("EXPERT"))).thenReturn(List.of(withdrawn));
        when(chunkRepo.findById(90L)).thenReturn(Optional.of(chunk));
        when(chunkRepo.findByDocumentIdInOrderByDocumentIdAscChunkNoAsc(List.of(5L)))
                .thenReturn(List.of(chunk));
        AnomalyAnalysisService service = service(expert(), modelGateway, realKnowledgeSearch(expert()));

        ResponseStatusException getError = assertThrows(ResponseStatusException.class, () -> service.get(10L));
        ResponseStatusException evidenceError = assertThrows(ResponseStatusException.class,
                () -> service.evidence(10L));

        assertEquals(403, statusOf(getError));
        assertEquals(403, statusOf(evidenceError));
        assertFalse(String.valueOf(getError.getReason()).contains("取消发布原文"));
    }

    @Test
    void earlyAnalyzeFailureAuditsAnomalyTargetInsteadOfReportTarget() {
        givenAnomaly();
        when(knowledgeSearch.search(7L, "振动升高", 8))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "证据读取失败"));
        AnomalyAnalysisService service = service(expert());

        assertThrows(ResponseStatusException.class, () -> service.analyze(10L));

        verify(auditService).auditFailure(eq("analysis"), eq("analyze"), eq("anomaly"),
                eq("10"), isNull(), isNull(), contains("证据读取失败"));
    }

    @Test
    void anonymousOrForeignEquipmentCannotReadAnalysisEvidenceOrAdvice() {
        AnomalyEvent foreignAnomaly = anomaly();
        foreignAnomaly.setEquipmentId(8L);
        when(anomalyRepo.findById(10L)).thenReturn(Optional.of(foreignAnomaly));
        AnomalyAnalysisService anonymous = service(null);
        AnomalyAnalysisService foreign = service(expert());

        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class, () -> anonymous.get(10L))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class, () -> anonymous.evidence(10L))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class, () -> foreign.get(10L))));
        assertEquals(403, statusOf(assertThrows(ResponseStatusException.class, () -> foreign.evidence(10L))));

        verifyNoInteractions(reportRepo, adviceRepo, knowledgeSearch);
    }

    @Test
    void deepSeekGatewayReturnsStructuredOutputAndModelVersionWithoutTools() {
        when(llm.configured()).thenReturn(true);
        when(llm.model()).thenReturn("deepseek-chat-test");
        when(llm.chat(anyList(), anyList(), isNull(), eq(true))).thenReturn(llmResponse(
                "{\"summary\":\"依据证据建议检查\",\"checkItems\":[\"检查联轴器\"],"
                        + "\"riskNote\":\"需专业人员审核\",\"citationIds\":[\"CASE-11\"]}"));
        DeepSeekModelGateway gateway = new DeepSeekModelGateway(llm, mapper);

        Map<String, Object> result = gateway.generateAdvice("异常与证据");

        assertEquals("依据证据建议检查", result.get("summary"));
        assertEquals(List.of("检查联轴器"), result.get("checkItems"));
        assertEquals("deepseek-chat-test", gateway.modelVersion());
        verify(llm).chat(argThat(messages -> messages.size() == 2), eq(List.of()), isNull(), eq(true));
    }

    @Test
    void deepSeekGatewayFailsClosedWhenUnconfiguredOrEnvelopeIsInvalid() {
        when(llm.configured()).thenReturn(false);
        DeepSeekModelGateway unavailable = new DeepSeekModelGateway(llm, mapper);
        assertThrows(ModelGateway.UnavailableException.class, () -> unavailable.generateAdvice("异常与证据"));
        verify(llm, never()).chat(anyList(), anyList(), any(), anyBoolean());

        when(llm.configured()).thenReturn(true);
        when(llm.chat(anyList(), anyList(), isNull(), eq(true))).thenReturn(Map.of("choices", List.of()));
        DeepSeekModelGateway malformed = new DeepSeekModelGateway(llm, mapper);
        assertThrows(ModelGateway.OutputRejectedException.class, () -> malformed.generateAdvice("异常与证据"));
    }

    @Test
    void controllerExposesPlannedRoutes() throws Exception {
        AnomalyAnalysisService service = mock(AnomalyAnalysisService.class);
        AnomalyEvent anomaly = anomaly();
        when(service.register(7L, "振动升高")).thenReturn(anomaly);
        when(service.analyze(10L)).thenReturn(Map.of("status", "COMPLETED"));
        when(service.get(10L)).thenReturn(Map.of("anomaly", anomaly));
        when(service.evidence(10L)).thenReturn(List.of(Map.of("citationId", "CASE-11")));
        when(service.advice(10L)).thenReturn(Map.of("status", "COMPLETED"));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AnalysisController(service)).build();

        mvc.perform(post("/api/analysis/anomalies").contentType("application/json")
                        .content("{\"equipmentId\":7,\"description\":\"振动升高\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.eventNo").value("ANOM-TEST-10"));
        mvc.perform(post("/api/analysis/anomalies/10/analyze"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        mvc.perform(get("/api/analysis/anomalies/10"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.anomaly.id").value(10));
        mvc.perform(get("/api/analysis/anomalies/10/evidence"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].citationId").value("CASE-11"));
        mvc.perform(post("/api/analysis/anomalies/10/advice"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    @Test
    void controllerReturnsExplicitBadRequestForbiddenAndModelRejectedErrors() throws Exception {
        AnomalyAnalysisService service = mock(AnomalyAnalysisService.class);
        when(service.register(eq(7L), any())).thenThrow(new IllegalArgumentException("异常描述不能为空"));
        when(service.get(10L)).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限读取设备"));
        when(service.analyze(10L)).thenThrow(new ModelGateway.OutputRejectedException("模型输出引用无效"));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AnalysisController(service)).build();

        mvc.perform(post("/api/analysis/anomalies").contentType("application/json")
                        .content("{\"equipmentId\":7,\"description\":\" \"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("异常描述不能为空"));
        mvc.perform(get("/api/analysis/anomalies/10"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").value("无权限读取设备"));
        mvc.perform(post("/api/analysis/anomalies/10/analyze"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("MODEL_OUTPUT_REJECTED"));
        mvc.perform(post("/api/analysis/anomalies").contentType("application/json")
                        .content("{\"equipmentId\":7.5,\"description\":\"振动\"}"))
                .andExpect(status().isBadRequest());
    }

    private AnomalyAnalysisService service(PlatformUser user) {
        return service(user, modelGateway);
    }

    private AnomalyAnalysisService service(PlatformUser user, ModelGateway gateway) {
        return service(user, gateway, knowledgeSearch);
    }

    private AnomalyAnalysisService service(PlatformUser user, ModelGateway gateway,
                                           KnowledgeSearchService searchService) {
        when(anomalyRepo.save(any(AnomalyEvent.class))).thenAnswer(invocation -> {
            AnomalyEvent value = invocation.getArgument(0);
            if (value.getId() == null) value.setId(10L);
            return value;
        });
        when(reportRepo.save(any(AnalysisReport.class))).thenAnswer(invocation -> {
            AnalysisReport value = invocation.getArgument(0);
            if (value.getId() == null) value.setId(100L);
            return value;
        });
        when(adviceRepo.save(any(RepairAdvice.class))).thenAnswer(invocation -> {
            RepairAdvice value = invocation.getArgument(0);
            if (value.getId() == null) value.setId(200L);
            return value;
        });
        return new AnomalyAnalysisService(anomalyRepo, reportRepo, adviceRepo, reviewTaskRepo, equipmentRepo,
                searchService, gateway, new PlatformAccessService(() -> user), auditService, mapper);
    }

    private KnowledgeSearchService realKnowledgeSearch(PlatformUser user) {
        return new KnowledgeSearchService(documentRepo, chunkRepo, caseRepo,
                new PlatformAccessService(() -> user));
    }

    private void givenEquipment() {
        Equipment equipment = new Equipment();
        equipment.setId(7L);
        when(equipmentRepo.findById(7L)).thenReturn(Optional.of(equipment));
    }

    private void givenAnomaly() {
        when(anomalyRepo.findById(10L)).thenReturn(Optional.of(anomaly()));
    }

    private AnomalyEvent anomaly() {
        AnomalyEvent value = new AnomalyEvent();
        value.setId(10L);
        value.setEventNo("ANOM-TEST-10");
        value.setEquipmentId(7L);
        value.setDescription("振动升高");
        value.setStatus("REGISTERED");
        value.setCreatedBy("expert-01");
        value.setCreatedAt(LocalDateTime.now());
        value.setUpdatedAt(LocalDateTime.now());
        return value;
    }

    private AnalysisReport storedReport() throws Exception {
        AnalysisReport value = new AnalysisReport();
        value.setId(100L);
        value.setAnomalyId(10L);
        value.setStatus("COMPLETED");
        value.setEvidenceJson(mapper.writeValueAsString(List.of(normalizedCaseEvidence())));
        value.setModelVersion("test-model-v1");
        value.setCreatedAt(LocalDateTime.now());
        return value;
    }

    private AnalysisReport storedDocumentReport() throws Exception {
        AnalysisReport value = new AnalysisReport();
        value.setId(100L);
        value.setAnomalyId(10L);
        value.setStatus("COMPLETED");
        value.setEvidenceJson(mapper.writeValueAsString(List.of(normalizedDocumentEvidence())));
        value.setModelVersion("test-model-v1");
        value.setCreatedAt(LocalDateTime.now());
        return value;
    }

    private RepairAdvice storedAdvice() throws Exception {
        RepairAdvice value = new RepairAdvice();
        value.setId(200L);
        value.setAnalysisId(100L);
        value.setContent("依据已发布证据检查联轴器");
        value.setCitationsJson(mapper.writeValueAsString(List.of(normalizedCaseEvidence())));
        value.setRuleCheckJson("{\"status\":\"PASSED\"}");
        value.setReviewStatus("PENDING_REVIEW");
        value.setVersion(1);
        value.setCreatedAt(LocalDateTime.now());
        return value;
    }

    private Map<String, Object> caseEvidence(long id) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("citationId", id);
        value.put("sourceType", "CASE");
        value.put("excerpt", "历史案例：泵振动升高，检查联轴器");
        value.put("caseSummary", "历史案例：泵振动升高");
        value.put("score", 1);
        return value;
    }

    private Map<String, Object> documentEvidence(long id) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("citationId", id);
        value.put("documentId", 5L);
        value.put("sourceType", "DOCUMENT");
        value.put("excerpt", "检修规程原文");
        value.put("score", 1);
        return value;
    }

    private Map<String, Object> normalizedCaseEvidence() {
        Map<String, Object> value = caseEvidence(11L);
        value.put("citationId", "CASE-11");
        return value;
    }

    private Map<String, Object> normalizedDocumentEvidence() {
        Map<String, Object> value = documentEvidence(90L);
        value.put("citationId", "DOCUMENT-90");
        return value;
    }

    private KnowledgeCase publishedCase() {
        KnowledgeCase value = new KnowledgeCase();
        value.setId(11L);
        value.setEquipmentId(7L);
        value.setTitle("历史案例");
        value.setSymptom("振动升高");
        value.setPermissionScope("EXPERT");
        value.setReviewStatus("PUBLISHED");
        return value;
    }

    private KnowledgeDocument document(Long id, String reviewStatus, String parseStatus) {
        KnowledgeDocument value = new KnowledgeDocument();
        value.setId(id);
        value.setEquipmentId(7L);
        value.setTitle("检修文档");
        value.setPermissionScope("EXPERT");
        value.setReviewStatus(reviewStatus);
        value.setParseStatus(parseStatus);
        return value;
    }

    private KnowledgeChunk chunk(Long id, Long documentId, String content) {
        KnowledgeChunk value = new KnowledgeChunk();
        value.setId(id);
        value.setDocumentId(documentId);
        value.setContent(content);
        value.setPageNo(1);
        return value;
    }

    private Map<String, Object> validOutput(String... citationIds) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("summary", "依据已发布证据，建议检查联轴器");
        value.put("checkItems", List.of("检查联轴器"));
        value.put("riskNote", "需停机并由专业人员审核");
        value.put("citationIds", List.of(citationIds));
        return value;
    }

    private Map<String, Object> llmResponse(String content) {
        return Map.of("choices", List.of(Map.of("message", Map.of("content", content))));
    }

    private ReviewTask storedTaskCopy(ReviewTask source) {
        ReviewTask value = new ReviewTask();
        value.setId(source.getId());
        value.setTargetType(source.getTargetType());
        value.setTargetId(source.getTargetId());
        value.setReviewerId(source.getReviewerId());
        value.setStatus(source.getStatus());
        value.setComment(source.getComment());
        value.setVersion(source.getVersion());
        value.setCreatedAt(source.getCreatedAt());
        value.setUpdatedAt(source.getUpdatedAt());
        return value;
    }

    private PlatformUser expert() {
        return new PlatformUser("expert-01", "设备专家", Set.of("EXPERT"), Set.of(7L));
    }

    private int statusOf(ResponseStatusException error) {
        return error.getStatusCode().value();
    }

    private static class RecordingTransactionManager implements PlatformTransactionManager {
        private int commits;
        private int rollbacks;

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
            commits++;
        }

        @Override
        public void rollback(TransactionStatus status) {
            rollbacks++;
        }
    }
}
