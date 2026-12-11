package com.example.equipment.agent;

import com.example.equipment.ledger.entity.AgentSession;
import com.example.equipment.ledger.entity.ImportBatch;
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
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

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

class AgentTemplateProposalTest {

    private final DeepSeekClient llm = mock(DeepSeekClient.class);
    private final TemplateMaintenanceService maintenance = mock(TemplateMaintenanceService.class);
    private final AgentSessionRepository sessionRepo = mock(AgentSessionRepository.class);
    private final ImportBatchRepository batchRepo = mock(ImportBatchRepository.class);
    private final Map<String, AgentSession> sessions = new ConcurrentHashMap<>();

    @Test
    void proposalDoesNotWriteUntilUserConfirms() {
        AgentService service = service();
        List<Map<String, Object>> patch = patch(11L);
        Map<String, Object> preview = preview("T-1");
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview);
        when(maintenance.apply(eq("T-1"), anyList(), eq("agent"))).thenReturn(preview);

        Map<String, Object> proposal = proposeBound(service, "s1", "T-1", patch);

        assertEquals("pending", proposal.get("status"));
        assertEquals("T-1", proposal.get("templateCode"));
        assertNotNull(proposal.get("proposalId"));
        verify(maintenance, never()).apply(anyString(), anyList(), anyString());
        AgentSession pending = sessions.get("s1");
        assertNotNull(pending.getPendingProposalJson());

        Map<String, Object> confirmed = service.confirmTemplateProposal(
                "s1", String.valueOf(proposal.get("proposalId")));

        assertEquals("T-1", confirmed.get("templateCode"));
        verify(maintenance).apply(eq("T-1"), argThat(actual ->
                actual.size() == 1
                        && "11".equals(String.valueOf(actual.get(0).get("fieldId")))
                        && Boolean.TRUE.equals(actual.get(0).get("required"))), eq("agent"));
        assertNull(sessions.get("s1").getPendingProposalJson());
        assertNull(sessions.get("s1").getPendingProposalId());
        verify(sessionRepo, atLeastOnce()).findBySessionIdForUpdate("s1");
    }

    @Test
    void switchingTemplateInvalidatesOldProposalBeforeConfirmation() {
        AgentService service = service();
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview("T-1"));
        Map<String, Object> proposal = proposeBound(service, "s1", "T-1", patch(11L));

        service.bindTemplate("s1", "T-2");

        AgentSession session = sessions.get("s1");
        assertEquals("T-2", session.getCurrentTemplateCode());
        assertNull(session.getPendingProposalJson());
        String proposalId = String.valueOf(proposal.get("proposalId"));
        assertThrows(IllegalStateException.class,
                () -> service.confirmTemplateProposal("s1", proposalId));
        verify(maintenance, never()).apply(anyString(), anyList(), anyString());
    }

    @Test
    void clearingTemplateSelectionAlsoInvalidatesProposal() {
        AgentService service = service();
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview("T-1"));
        Map<String, Object> proposal = proposeBound(service, "s1", "T-1", patch(11L));

        service.bindTemplate("s1", null);

        assertNull(sessions.get("s1").getCurrentTemplateCode());
        assertNull(sessions.get("s1").getPendingProposalJson());
        assertThrows(IllegalStateException.class,
                () -> service.confirmTemplateProposal("s1", String.valueOf(proposal.get("proposalId"))));
        verify(maintenance, never()).apply(anyString(), anyList(), anyString());
    }

    @Test
    void cancelInvalidatesProposal() {
        AgentService service = service();
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview("T-1"));
        Map<String, Object> proposal = proposeBound(service, "s1", "T-1", patch(11L));

        service.cancelTemplateProposal("s1", String.valueOf(proposal.get("proposalId")));

        assertNull(sessions.get("s1").getPendingProposalJson());
        assertThrows(IllegalStateException.class,
                () -> service.confirmTemplateProposal("s1", String.valueOf(proposal.get("proposalId"))));
        verify(maintenance, never()).apply(anyString(), anyList(), anyString());
    }

    @Test
    void creatingNewSessionInvalidatesPreviousPendingProposal() {
        AgentService service = service();
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview("T-1"));
        proposeBound(service, "old", "T-1", patch(11L));

        String newSession = service.newSession("old");

        assertNotEquals("old", newSession);
        assertNull(sessions.get("old").getPendingProposalJson());
    }

    @Test
    void typedConfirmationUsesServerSideProposalWithoutCallingLlm() {
        AgentService service = service();
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview("T-1"));
        when(maintenance.apply(eq("T-1"), anyList(), eq("agent"))).thenReturn(preview("T-1"));
        Map<String, Object> proposal = proposeBound(service, "s1", "T-1", patch(11L));
        when(llm.configured()).thenReturn(false);

        Map<String, Object> response = service.chat("s1", "确认修改", "T-1");

        assertTrue(String.valueOf(response.get("reply")).contains("已完成"));
        verify(maintenance).apply(eq("T-1"), anyList(), eq("agent"));
        verify(llm, never()).chat(anyList(), anyList());
        assertNotNull(proposal.get("proposalId"));
    }

    @Test
    void unboundSessionCannotLetModelChooseATemplate() {
        AgentService service = service();

        assertThrows(IllegalStateException.class,
                () -> service.proposeTemplatePatch("s1", "T-1", patch(11L)));
        assertNull(sessions.get("s1").getCurrentTemplateCode());
        verify(maintenance, never()).preview(anyString(), anyList());
        verify(maintenance, never()).apply(anyString(), anyList(), anyString());
    }

    @Test
    void batchContextUpdateCannotOverwritePendingTemplateProposal() {
        AgentService service = service();
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview("T-1"));
        Map<String, Object> proposal = proposeBound(service, "s1", "T-1", patch(11L));
        String pendingJson = sessions.get("s1").getPendingProposalJson();

        service.updateBatchContext("s1", 99L);

        AgentSession session = sessions.get("s1");
        assertEquals(99L, session.getCurrentBatchId());
        assertEquals("T-1", session.getCurrentTemplateCode());
        assertEquals(pendingJson, session.getPendingProposalJson());
        assertEquals(proposal.get("proposalId"), session.getPendingProposalId());
        verify(sessionRepo, atLeastOnce()).findBySessionIdForUpdate("s1");
    }

    @Test
    void batchContextRejectsMissingBatchBeforeTakingSessionLock() {
        AgentService service = service();
        when(batchRepo.findByIdForUpdate(404L)).thenReturn(Optional.empty());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.updateBatchContext("missing", 404L));

        assertTrue(error.getMessage().contains("批次不存在"));
        verify(sessionRepo, never()).findBySessionIdForUpdate("missing");
        assertNull(sessions.get("missing"));
    }

    @Test
    void batchContextLocksBatchBeforeSessionAndThenPersistsContext() {
        AgentService service = service();
        AgentSession existing = new AgentSession();
        existing.setSessionId("lock-order");
        sessions.put("lock-order", existing);

        service.updateBatchContext("lock-order", 55L);

        org.mockito.InOrder order = inOrder(batchRepo, sessionRepo);
        order.verify(batchRepo).findByIdForUpdate(55L);
        order.verify(sessionRepo).findBySessionIdForUpdate("lock-order");
        order.verify(sessionRepo).save(argThat(session ->
                "lock-order".equals(session.getSessionId()) && Long.valueOf(55L).equals(session.getCurrentBatchId())));
    }

    @Test
    void nullBatchContextOnlyClearsSessionWithoutBatchLock() {
        AgentService service = service();
        AgentSession existing = new AgentSession();
        existing.setSessionId("clear");
        existing.setCurrentBatchId(55L);
        sessions.put("clear", existing);

        service.updateBatchContext("clear", null);

        assertNull(existing.getCurrentBatchId());
        verify(batchRepo, never()).findByIdForUpdate(anyLong());
        verify(sessionRepo).findBySessionIdForUpdate("clear");
    }

    @Test
    void genericConfirmationPhraseDoesNotApplyTemplateProposal() {
        AgentService service = service();
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview("T-1"));
        proposeBound(service, "s1", "T-1", patch(11L));
        when(llm.configured()).thenReturn(false);

        service.chat("s1", "确认执行", "T-1");

        verify(maintenance, never()).apply(anyString(), anyList(), anyString());
        assertNotNull(sessions.get("s1").getPendingProposalJson());
    }

    @Test
    void proposalCannotTargetAnotherTemplateThanSessionContext() {
        AgentService service = service();
        service.bindTemplate("s1", "T-1");

        assertThrows(IllegalArgumentException.class,
                () -> service.proposeTemplatePatch("s1", "T-2", patch(11L)));
        verify(maintenance, never()).preview(anyString(), anyList());
        verify(maintenance, never()).apply(anyString(), anyList(), anyString());
    }

    @Test
    void crossUserCannotConfirmProposalThroughController() {
        AtomicReference<PlatformUser> current = new AtomicReference<>(expert("expert-01"));
        AgentService service = service(current::get);
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview("T-1"));
        Map<String, Object> proposal = proposeBound(service, "s1", "T-1", patch(11L));
        current.set(expert("expert-02"));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> new AgentController(service).confirmProposal(Map.of(
                        "sessionId", "s1", "proposalId", proposal.get("proposalId"))));

        assertEquals(403, error.getStatusCode().value());
        assertNotNull(sessions.get("s1").getPendingProposalJson());
        verify(maintenance, never()).apply(anyString(), anyList(), anyString());
    }

    @Test
    void crossUserCannotCancelProposalThroughController() {
        AtomicReference<PlatformUser> current = new AtomicReference<>(expert("expert-01"));
        AgentService service = service(current::get);
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview("T-1"));
        Map<String, Object> proposal = proposeBound(service, "s1", "T-1", patch(11L));
        current.set(expert("expert-02"));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> new AgentController(service).cancelProposal(Map.of(
                        "sessionId", "s1", "proposalId", proposal.get("proposalId"))));

        assertEquals(403, error.getStatusCode().value());
        assertNotNull(sessions.get("s1").getPendingProposalJson());
    }

    @Test
    void crossUserCannotInvalidateProposalThroughContextEndpoints() {
        AtomicReference<PlatformUser> current = new AtomicReference<>(expert("expert-01"));
        AgentService service = service(current::get);
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview("T-1"));
        proposeBound(service, "s1", "T-1", patch(11L));
        current.set(expert("expert-02"));
        AgentController controller = new AgentController(service);

        assertThrows(ResponseStatusException.class, () -> controller.bindTemplate(Map.of(
                "sessionId", "s1", "templateCode", "T-2")));
        assertThrows(ResponseStatusException.class, () -> controller.bindTemplate(Map.of(
                "sessionId", "s1")));

        assertEquals("T-1", sessions.get("s1").getCurrentTemplateCode());
        assertNotNull(sessions.get("s1").getPendingProposalJson());
    }

    @Test
    void crossUserCannotInvalidateProposalThroughNewSession() {
        AtomicReference<PlatformUser> current = new AtomicReference<>(expert("expert-01"));
        AgentService service = service(current::get);
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview("T-1"));
        proposeBound(service, "s1", "T-1", patch(11L));
        current.set(expert("expert-02"));

        assertThrows(ResponseStatusException.class, () -> new AgentController(service).newSession(
                Map.of("previousSessionId", "s1")));

        assertNotNull(sessions.get("s1").getPendingProposalJson());
    }

    @Test
    void anonymousCannotConfirmCancelOrInvalidateProposal() {
        AtomicReference<PlatformUser> current = new AtomicReference<>(expert("expert-01"));
        AgentService service = service(current::get);
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview("T-1"));
        Map<String, Object> proposal = proposeBound(service, "s1", "T-1", patch(11L));
        current.set(null);
        AgentController controller = new AgentController(service);

        assertThrows(ResponseStatusException.class, () -> controller.confirmProposal(Map.of(
                "sessionId", "s1", "proposalId", proposal.get("proposalId"))));
        assertThrows(ResponseStatusException.class, () -> controller.cancelProposal(Map.of(
                "sessionId", "s1", "proposalId", proposal.get("proposalId"))));
        assertThrows(ResponseStatusException.class, () -> controller.bindTemplate(Map.of(
                "sessionId", "s1", "templateCode", "T-2")));
        assertThrows(ResponseStatusException.class, () -> controller.newSession(Map.of(
                "previousSessionId", "s1")));

        assertNotNull(sessions.get("s1").getPendingProposalJson());
        verify(maintenance, never()).apply(anyString(), anyList(), anyString());
    }

    @Test
    void missingProposalOwnerCannotConfirmCancelOrInvalidate() {
        AgentService service = service();
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview("T-1"));
        Map<String, Object> proposal = proposeBound(service, "s1", "T-1", patch(11L));
        sessions.get("s1").setPendingProposalOwnerId(null);
        AgentController controller = new AgentController(service);

        assertThrows(ResponseStatusException.class, () -> controller.confirmProposal(Map.of(
                "sessionId", "s1", "proposalId", proposal.get("proposalId"))));
        assertThrows(ResponseStatusException.class, () -> controller.cancelProposal(Map.of(
                "sessionId", "s1", "proposalId", proposal.get("proposalId"))));
        assertThrows(ResponseStatusException.class, () -> controller.bindTemplate(Map.of(
                "sessionId", "s1", "templateCode", "T-2")));

        assertNotNull(sessions.get("s1").getPendingProposalJson());
        verify(maintenance, never()).apply(anyString(), anyList(), anyString());
    }

    @Test
    void bindingWithoutPendingProposalRemainsAvailable() {
        AgentService service = service();

        new AgentController(service).bindTemplate(Map.of("sessionId", "new-session", "templateCode", "T-1"));

        assertEquals("T-1", sessions.get("new-session").getCurrentTemplateCode());
        assertNull(sessions.get("new-session").getPendingProposalId());
    }

    private PlatformUser expert(String userId) {
        return new PlatformUser(userId, "设备专家", Set.of("EXPERT"));
    }

    private Map<String, Object> proposeBound(AgentService service, String sessionId,
                                             String code, List<Map<String, Object>> patch) {
        service.bindTemplate(sessionId, code);
        return service.proposeTemplatePatch(sessionId, code, patch);
    }

    private AgentService service() {
        return service(new ConfiguredIdentityProvider("expert-01", "设备专家", Set.of("EXPERT")));
    }

    private AgentService service(PlatformIdentityProvider identityProvider) {
        when(sessionRepo.findBySessionId(anyString())).thenAnswer(inv ->
                Optional.ofNullable(sessions.get(inv.getArgument(0))));
        when(sessionRepo.findBySessionIdForUpdate(anyString())).thenAnswer(inv ->
                Optional.ofNullable(sessions.get(inv.getArgument(0))));
        when(sessionRepo.save(any(AgentSession.class))).thenAnswer(inv -> {
            AgentSession session = inv.getArgument(0);
            sessions.put(session.getSessionId(), session);
            return session;
        });
        PlatformAccessService accessService = new PlatformAccessService(identityProvider);
        when(batchRepo.findByIdForUpdate(anyLong())).thenAnswer(inv -> {
            ImportBatch batch = new ImportBatch();
            batch.setId(inv.getArgument(0));
            return Optional.of(batch);
        });
        AgentTemplateProposalService proposals = new AgentTemplateProposalService(
                sessionRepo, batchRepo, maintenance, accessService);
        return new AgentService(llm, mock(LedgerService.class), mock(EquipmentService.class),
                mock(StatsService.class), mock(EquipmentRepository.class), sessionRepo,
                mock(AgentMessageRepository.class), mock(PackageService.class), proposals,
                new AgentToolExecutionGuard(accessService),
                mock(AgentPendingActionService.class), mock(com.example.equipment.knowledge.service.KnowledgeSearchService.class),
                mock(com.example.equipment.analysis.service.AnomalyAnalysisService.class), mock(PlatformAuditService.class),
                mock(com.example.equipment.workorder.service.WorkOrderService.class));
    }

    private List<Map<String, Object>> patch(Long fieldId) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "field");
        field.put("fieldId", fieldId);
        field.put("required", true);
        return List.of(field);
    }

    private Map<String, Object> preview(String code) {
        Map<String, Object> diff = new LinkedHashMap<>();
        diff.put("type", "field");
        diff.put("target", "设备编码");
        diff.put("property", "required");
        diff.put("before", false);
        diff.put("after", true);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("templateCode", code);
        result.put("changeCount", 1);
        result.put("changes", List.of(diff));
        return result;
    }
}
