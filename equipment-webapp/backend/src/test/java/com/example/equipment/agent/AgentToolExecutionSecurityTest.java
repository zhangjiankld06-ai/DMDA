package com.example.equipment.agent;

import com.example.equipment.ledger.entity.AgentSession;
import com.example.equipment.ledger.entity.ImportBatch;
import com.example.equipment.analysis.service.AnomalyAnalysisService;
import com.example.equipment.knowledge.service.KnowledgeSearchService;
import com.example.equipment.ledger.repository.AgentMessageRepository;
import com.example.equipment.ledger.repository.AgentSessionRepository;
import com.example.equipment.ledger.repository.ImportBatchRepository;
import com.example.equipment.ledger.service.LedgerService;
import com.example.equipment.ledger.service.TemplateMaintenanceService;
import com.example.equipment.packageimport.service.PackageService;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.identity.ConfiguredIdentityProvider;
import com.example.equipment.platform.identity.PlatformIdentityProvider;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.repository.EquipmentRepository;
import com.example.equipment.service.EquipmentService;
import com.example.equipment.service.StatsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AgentToolExecutionSecurityTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final DeepSeekClient llm = mock(DeepSeekClient.class);
    private final LedgerService ledgerService = mock(LedgerService.class);
    private final PackageService packageService = mock(PackageService.class);
    private final TemplateMaintenanceService maintenance = mock(TemplateMaintenanceService.class);
    private final AgentSessionRepository sessionRepo = mock(AgentSessionRepository.class);
    private final ImportBatchRepository batchRepo = mock(ImportBatchRepository.class);
    private final AgentPendingActionRepository pendingRepo = mock(AgentPendingActionRepository.class);
    private final PlatformAuditService auditService = mock(PlatformAuditService.class);
    private final Map<String, AgentSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, AgentPendingAction> actions = new ConcurrentHashMap<>();

    @Test
    void firstPromotionOnlyCreatesCanonicalPendingAction() throws Exception {
        AgentService service = service(expert());

        Map<String, Object> response = invokeTool(service, "s1", "promote_batch",
                Map.of("batchId", 1), "确认入库");

        verify(ledgerService, never()).promote(any());
        Map<String, Object> pending = pending(response);
        assertEquals("s1", pending.get("sessionId"));
        assertEquals("promote_batch", pending.get("tool"));
        assertEquals(Map.of("batchId", 1), pending.get("args"));
        assertNotNull(pending.get("summary"));
        assertNotNull(pending.get("expiresAt"));
        AgentPendingAction action = action(response);
        assertEquals("expert-01", action.getUserId());
        assertEquals("PENDING", action.getStatus());
        assertEquals("{\"batchId\":1}", action.getArgsJson());
        assertEquals("831762bd0465a8b7e74e5f4d5c14803116d2cd39239ad980e8810da087f76237",
                action.getArgsHash());
        assertNotNull(action.getCreatedAt());
        assertNull(action.getConsumedAt());
        assertEquals(List.of("PENDING_CONFIRMATION"), auditResults());
    }

    @Test
    void everyBusinessWriteToolCreatesPendingInsteadOfExecuting() throws Exception {
        AgentService service = service(expert());
        Map<String, Map<String, Object>> calls = new LinkedHashMap<>();
        calls.put("promote_batch", Map.of("batchId", 1));
        calls.put("execute_package", Map.of("packageId", 2));
        calls.put("fix_row", Map.of("batchId", 1, "rowNo", 15, "field", "位号", "value", "P-102"));
        calls.put("validate_batch", Map.of("batchId", 1));
        calls.put("generate_report", Map.of("batchId", 1));

        int session = 1;
        for (Map.Entry<String, Map<String, Object>> call : calls.entrySet()) {
            Map<String, Object> response = invokeTool(service, "s" + session++, call.getKey(),
                    call.getValue(), "请执行");
            assertNotNull(response.get("pendingAction"), call.getKey());
        }

        verify(ledgerService, never()).promote(any());
        verify(ledgerService, never()).fix(any(), anyInt(), any(), any());
        verify(ledgerService, never()).validate(any());
        verify(ledgerService, never()).generateReport(any());
        verify(packageService, never()).execute(any(), anyBoolean());
    }

    @Test
    void negativeStatementNeverExecutesPromotion() throws Exception {
        AgentService service = service(expert());

        Map<String, Object> response = invokeTool(service, "s1", "promote_batch",
                Map.of("batchId", 1), "请不要确认入库");

        verify(ledgerService, never()).promote(any());
        assertEquals("PENDING", action(response).getStatus());
    }

    @Test
    void confirmationExecutesStoredActionOnceWithoutCallingLlm() throws Exception {
        AgentService service = service(expert());
        Map<String, Object> created = invokeTool(service, "s1", "promote_batch",
                Map.of("batchId", 1), "确认入库");
        String actionId = String.valueOf(pending(created).get("id"));
        when(ledgerService.promote(1L)).thenReturn(Map.of("status", "imported"));
        clearInvocations(llm);

        Map<String, Object> confirmed = new AgentController(service).confirmPendingAction(Map.of(
                "sessionId", "s1", "actionId", actionId));

        assertEquals("SUCCESS", confirmed.get("status"));
        verify(ledgerService).promote(1L);
        verify(llm, never()).chat(anyList(), anyList());
        assertEquals("SUCCEEDED", actions.get(actionId).getStatus());
        assertNotNull(actions.get(actionId).getConsumedAt());
        assertTrue(auditResults().containsAll(List.of("PENDING_CONFIRMATION", "CONFIRMED", "SUCCESS")));

        ResponseStatusException repeated = assertThrows(ResponseStatusException.class,
                () -> service.confirmPendingAction("s1", actionId));
        assertEquals(409, repeated.getStatusCode().value());
        verify(ledgerService).promote(1L);
    }

    @Test
    void multipleWritesInOneModelRoundStopAfterFirstPending() throws Exception {
        AgentService service = service(expert());
        when(llm.configured()).thenReturn(true);
        when(llm.chat(anyList(), anyList())).thenReturn(twoWriteToolResponse());

        Map<String, Object> response = service.chat("s1", "请执行");

        assertNotNull(response.get("pendingAction"));
        assertEquals(1, actions.size());
        assertEquals(1, ((List<?>) response.get("toolCalls")).size());
        verify(ledgerService, never()).promote(any());
        verify(ledgerService, never()).fix(any(), anyInt(), any(), any());
        verify(llm).chat(anyList(), anyList());
    }

    @Test
    void crossSessionConfirmationIsRejected() throws Exception {
        AgentService service = service(expert());
        String actionId = createPromotion(service);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.confirmPendingAction("s2", actionId));

        assertEquals(403, error.getStatusCode().value());
        verify(ledgerService, never()).promote(any());
        assertEquals("PENDING", actions.get(actionId).getStatus());
    }

    @Test
    void crossUserConfirmationIsRejected() throws Exception {
        AtomicReference<PlatformUser> current = new AtomicReference<>(expert());
        AgentService service = service(current::get);
        String actionId = createPromotion(service);
        current.set(new PlatformUser("expert-02", "另一位专家", Set.of("EXPERT")));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.confirmPendingAction("s1", actionId));

        assertEquals(403, error.getStatusCode().value());
        verify(ledgerService, never()).promote(any());
    }

    @Test
    void revokedPermissionCannotConsumeSubmittedAction() throws Exception {
        AtomicReference<PlatformUser> current = new AtomicReference<>(expert());
        AgentService service = service(current::get);
        String actionId = createPromotion(service);
        current.set(new PlatformUser("expert-01", "设备专家", Set.of()));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.confirmPendingAction("s1", actionId));

        assertEquals(403, error.getStatusCode().value());
        assertEquals("PENDING", actions.get(actionId).getStatus());
        verify(ledgerService, never()).promote(any());
    }

    @Test
    void expiredActionIsRejected() throws Exception {
        AgentService service = service(expert());
        String actionId = createPromotion(service);
        actions.get(actionId).setExpiresAt(LocalDateTime.now().minusSeconds(1));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.confirmPendingAction("s1", actionId));

        assertEquals(410, error.getStatusCode().value());
        assertEquals("EXPIRED", actions.get(actionId).getStatus());
        verify(ledgerService, never()).promote(any());
    }

    @Test
    void storedParameterTamperingIsRejectedByHash() throws Exception {
        AgentService service = service(expert());
        String actionId = createPromotion(service);
        actions.get(actionId).setArgsJson("{\"batchId\":2}");

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.confirmPendingAction("s1", actionId));

        assertEquals(409, error.getStatusCode().value());
        verify(ledgerService, never()).promote(any());
    }

    @Test
    void confirmationIgnoresReplacementToolAndArguments() throws Exception {
        AgentService service = service(expert());
        String actionId = createPromotion(service);
        when(ledgerService.promote(1L)).thenReturn(Map.of("status", "imported"));
        Map<String, Object> body = new HashMap<>();
        body.put("sessionId", "s1");
        body.put("actionId", actionId);
        body.put("toolName", "fix_row");
        body.put("args", Map.of("batchId", 2, "rowNo", 99, "field", "位号", "value", "HACK"));

        new AgentController(service).confirmPendingAction(body);

        verify(ledgerService).promote(1L);
        verify(ledgerService, never()).fix(any(), anyInt(), any(), any());
    }

    @Test
    void cancelledActionCannotBeConfirmed() throws Exception {
        AgentService service = service(expert());
        String actionId = createPromotion(service);

        new AgentController(service).cancelPendingAction(Map.of("sessionId", "s1", "actionId", actionId));

        assertEquals("CANCELLED", actions.get(actionId).getStatus());
        assertThrows(ResponseStatusException.class, () -> service.confirmPendingAction("s1", actionId));
        verify(ledgerService, never()).promote(any());
    }

    @Test
    void newSessionCancelsPreviousPendingAction() throws Exception {
        AgentService service = service(expert());
        String actionId = createPromotion(service);

        service.newSession("s1");

        assertEquals("CANCELLED", actions.get(actionId).getStatus());
        assertThrows(ResponseStatusException.class, () -> service.confirmPendingAction("s1", actionId));
        verify(ledgerService, never()).promote(any());
    }

    @Test
    void pendingActionAndTemplateProposalCannotConfirmEachOther() throws Exception {
        AgentService service = service(expert());
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview());
        service.bindTemplate("s1", "T-1");
        Map<String, Object> proposal = service.proposeTemplatePatch("s1", "T-1", patch());
        String actionId = createPromotion(service);

        assertThrows(ResponseStatusException.class, () -> service.confirmPendingAction(
                "s1", String.valueOf(proposal.get("proposalId"))));
        assertThrows(IllegalStateException.class, () -> service.confirmTemplateProposal("s1", actionId));
        verify(maintenance, never()).apply(any(), anyList(), any());
        verify(ledgerService, never()).promote(any());
    }

    @Test
    void templateProposalKeepsItsOwnPendingMechanism() throws Exception {
        AgentService service = service(expert());
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview());
        service.bindTemplate("s1", "T-1");

        Map<String, Object> response = invokeTool(service, "s1", "propose_template_patch",
                Map.of("templateCode", "T-1", "changes", patch()), "修改模板");

        assertNull(response.get("pendingAction"));
        assertNotNull(response.get("pendingProposal"));
        assertTrue(actions.isEmpty());
        verify(maintenance).preview(eq("T-1"), anyList());
        verify(maintenance, never()).apply(any(), anyList(), any());
    }

    @Test
    void failedBusinessExecutionIsAuditedAsFailureNotSuccess() throws Exception {
        AgentService service = service(expert());
        String actionId = createPromotion(service);
        when(ledgerService.promote(1L)).thenThrow(new IllegalStateException("database unavailable"));

        Map<String, Object> response = service.confirmPendingAction("s1", actionId);

        assertEquals("FAILURE", response.get("status"));
        verify(auditService).auditFailure(eq("agent"), eq("promote_batch.execute"),
                eq("pending_action"), eq(actionId), any(), any(), contains("database unavailable"));
        assertFalse(auditResults().contains("SUCCESS"));
        assertEquals("FAILED", actions.get(actionId).getStatus());
    }

    @Test
    void businessFailureUsesSeparateClaimAndCompletionTransactions() throws Exception {
        RecordingTransactionManager transactions = new RecordingTransactionManager();
        AgentService service = service(expert(), transactions);
        String actionId = createPromotion(service);
        transactions.clear();
        when(ledgerService.promote(1L)).thenAnswer(invocation -> {
            assertEquals(0, transactions.active, "业务执行不能处于 pending action 外层事务中");
            throw new IllegalStateException("business transaction failed");
        });

        Map<String, Object> response = service.confirmPendingAction("s1", actionId);

        assertEquals("FAILURE", response.get("status"));
        assertEquals("FAILED", actions.get(actionId).getStatus());
        assertEquals(List.of("begin:3", "commit", "begin:3", "commit"), transactions.events);
        assertEquals(0, transactions.active);
        assertThrows(ResponseStatusException.class, () -> service.confirmPendingAction("s1", actionId));
        verify(ledgerService).promote(1L);
    }

    @Test
    void anonymousAndUnknownRolesCannotCreatePendingActions() throws Exception {
        AgentService anonymous = service((PlatformIdentityProvider) () -> null);
        Map<String, Object> anonymousResult = invokeTool(anonymous, "s1", "promote_batch",
                Map.of("batchId", 1), "确认入库");
        assertTrue(String.valueOf(anonymousResult.get("toolCalls")).contains("无权限"));

        AgentService unknown = service(new PlatformUser("u-1", "未知角色", Set.of("UNKNOWN")));
        Map<String, Object> unknownResult = invokeTool(unknown, "s2", "validate_batch",
                Map.of("batchId", 1), "校验批次");
        assertTrue(String.valueOf(unknownResult.get("toolCalls")).contains("无权限"));

        assertTrue(actions.isEmpty());
        verify(ledgerService, never()).promote(any());
        verify(ledgerService, never()).validate(any());
        verify(auditService, atLeast(2)).auditFailure(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void anonymousReadOnlyToolIsRejected() throws Exception {
        AgentService service = service((PlatformIdentityProvider) () -> null);

        Map<String, Object> response = invokeTool(service, "s1", "list_batches", Map.of(), "查看批次");

        assertTrue(String.valueOf(response.get("toolCalls")).contains("无权限"));
        verify(ledgerService, never()).batches();
    }

    @Test
    void expertCannotUseBroadReadAllTool() throws Exception {
        AgentService service = service(expert());

        Map<String, Object> response = invokeTool(service, "s1", "list_batches", Map.of(), "查看批次");

        assertTrue(String.valueOf(response.get("toolCalls")).contains("无权限"));
        verify(ledgerService, never()).batches();
    }

    @Test
    void platformAdminCanUseReadAllTool() throws Exception {
        AgentService service = service(new PlatformUser("admin-01", "平台管理员", Set.of("PLATFORM_ADMIN")));
        when(ledgerService.batches()).thenReturn(List.of());

        Map<String, Object> response = invokeTool(service, "s1", "list_batches", Map.of(), "查看批次");

        assertTrue(String.valueOf(response.get("toolCalls")).contains("当前没有任何批次"));
        verify(ledgerService).batches();
    }

    @Test
    void unknownToolIsRejectedWithoutCreatingPendingAction() throws Exception {
        AgentService service = service(expert());

        Map<String, Object> response = invokeTool(service, "s1", "unknown_write_tool", Map.of(), "确认入库");

        assertTrue(String.valueOf(response.get("toolCalls")).contains("未知智能体工具"));
        assertTrue(actions.isEmpty());
    }

    private String createPromotion(AgentService service) throws Exception {
        Map<String, Object> response = invokeTool(service, "s1", "promote_batch",
                Map.of("batchId", 1), "确认入库");
        return String.valueOf(pending(response).get("id"));
    }

    private AgentService service(PlatformUser user) {
        return service(new ConfiguredIdentityProvider(user.userId(), user.displayName(), user.roles(),
                user.equipmentIds()), null);
    }

    private AgentService service(PlatformUser user, RecordingTransactionManager transactions) {
        return service(new ConfiguredIdentityProvider(user.userId(), user.displayName(), user.roles(),
                user.equipmentIds()), transactions);
    }

    private AgentService service(PlatformIdentityProvider identityProvider) {
        return service(identityProvider, null);
    }

    private AgentService service(PlatformIdentityProvider identityProvider,
                                 RecordingTransactionManager transactions) {
        when(sessionRepo.findBySessionId(anyString())).thenAnswer(inv ->
                Optional.ofNullable(sessions.get(inv.getArgument(0))));
        when(sessionRepo.findBySessionIdForUpdate(anyString())).thenAnswer(inv ->
                Optional.ofNullable(sessions.get(inv.getArgument(0))));
        when(sessionRepo.save(any(AgentSession.class))).thenAnswer(inv -> {
            AgentSession session = inv.getArgument(0);
            sessions.put(session.getSessionId(), session);
            return session;
        });
        when(pendingRepo.save(any(AgentPendingAction.class))).thenAnswer(inv -> {
            AgentPendingAction action = inv.getArgument(0);
            actions.put(action.getId(), action);
            return action;
        });
        when(pendingRepo.findByIdForUpdate(anyString())).thenAnswer(inv ->
                Optional.ofNullable(actions.get(inv.getArgument(0))));
        when(pendingRepo.findBySessionIdAndStatus(anyString(), anyString())).thenAnswer(inv -> {
            String sessionId = inv.getArgument(0);
            String status = inv.getArgument(1);
            return actions.values().stream()
                    .filter(action -> sessionId.equals(action.getSessionId()) && status.equals(action.getStatus()))
                    .sorted((a, b) -> a.getCreatedAt().compareTo(b.getCreatedAt()))
                    .toList();
        });
        PlatformAccessService accessService = new PlatformAccessService(identityProvider);
        when(batchRepo.findByIdForUpdate(anyLong())).thenAnswer(inv -> {
            ImportBatch batch = new ImportBatch();
            batch.setId(inv.getArgument(0));
            return Optional.of(batch);
        });
        AgentTemplateProposalService proposals = new AgentTemplateProposalService(
                sessionRepo, batchRepo, maintenance, accessService);
        AgentToolExecutionGuard guard = new AgentToolExecutionGuard(accessService);
        AgentPendingActionService pendingActions = new AgentPendingActionService(
                pendingRepo, mapper, accessService, auditService);
        if (transactions != null) {
            ProxyFactory proxyFactory = new ProxyFactory(pendingActions);
            proxyFactory.addAdvice(new TransactionInterceptor(
                    transactions, new AnnotationTransactionAttributeSource()));
            pendingActions = (AgentPendingActionService) proxyFactory.getProxy();
        }
        AgentService service = new AgentService(llm, ledgerService, mock(EquipmentService.class),
                mock(StatsService.class), mock(EquipmentRepository.class), sessionRepo,
                mock(AgentMessageRepository.class), packageService, proposals, guard, pendingActions,
                mock(KnowledgeSearchService.class), mock(AnomalyAnalysisService.class), auditService);
        ReflectionTestUtils.setField(service, "maxRounds", 2);
        return service;
    }

    private Map<String, Object> invokeTool(AgentService service, String sessionId, String name,
                                           Map<String, Object> args, String userMessage) throws Exception {
        reset(llm);
        when(llm.configured()).thenReturn(true);
        when(llm.chat(anyList(), anyList())).thenReturn(toolResponse(name, args), finalResponse());
        return service.chat(sessionId, userMessage);
    }

    private Map<String, Object> toolResponse(String name, Map<String, Object> args) throws Exception {
        return Map.of("choices", List.of(Map.of("message", Map.of(
                "content", "",
                "tool_calls", List.of(toolCall("call-1", name, args))))));
    }

    private Map<String, Object> twoWriteToolResponse() throws Exception {
        return Map.of("choices", List.of(Map.of("message", Map.of(
                "content", "",
                "tool_calls", List.of(
                        toolCall("call-1", "promote_batch", Map.of("batchId", 1)),
                        toolCall("call-2", "fix_row", Map.of(
                                "batchId", 1, "rowNo", 15, "field", "位号", "value", "P-102")))))));
    }

    private Map<String, Object> toolCall(String id, String name, Map<String, Object> args) throws Exception {
        return Map.of("id", id, "function", Map.of(
                "name", name, "arguments", mapper.writeValueAsString(args)));
    }

    private Map<String, Object> finalResponse() {
        return Map.of("choices", List.of(Map.of("message", Map.of("content", "完成"))));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> pending(Map<String, Object> response) {
        assertNotNull(response.get("pendingAction"), String.valueOf(response));
        return (Map<String, Object>) response.get("pendingAction");
    }

    private AgentPendingAction action(Map<String, Object> response) {
        return actions.get(String.valueOf(pending(response).get("id")));
    }

    private List<String> auditResults() {
        ArgumentCaptor<String> results = ArgumentCaptor.forClass(String.class);
        verify(auditService, atLeastOnce()).audit(any(), any(), any(), any(), any(), any(),
                results.capture(), any());
        return new ArrayList<>(results.getAllValues());
    }

    private PlatformUser expert() {
        return new PlatformUser("expert-01", "设备专家", Set.of("EXPERT"), Set.of(7L));
    }

    private List<Map<String, Object>> patch() {
        return List.of(Map.of("type", "field", "fieldId", 11L, "required", true));
    }

    private Map<String, Object> preview() {
        return Map.of("changeCount", 1, "changes", List.of(Map.of("type", "field")));
    }

    private static class RecordingTransactionManager implements PlatformTransactionManager {
        private final List<String> events = new ArrayList<>();
        private int active;

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            events.add("begin:" + definition.getPropagationBehavior());
            active++;
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
            events.add("commit");
            active--;
        }

        @Override
        public void rollback(TransactionStatus status) {
            events.add("rollback");
            active--;
        }

        private void clear() {
            events.clear();
        }
    }
}
