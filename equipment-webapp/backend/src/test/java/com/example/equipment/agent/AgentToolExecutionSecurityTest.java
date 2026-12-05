package com.example.equipment.agent;

import com.example.equipment.ledger.entity.AgentSession;
import com.example.equipment.ledger.repository.AgentMessageRepository;
import com.example.equipment.ledger.repository.AgentSessionRepository;
import com.example.equipment.ledger.service.LedgerService;
import com.example.equipment.ledger.service.TemplateMaintenanceService;
import com.example.equipment.packageimport.service.PackageService;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.identity.ConfiguredIdentityProvider;
import com.example.equipment.platform.identity.PlatformIdentityProvider;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.repository.EquipmentRepository;
import com.example.equipment.service.EquipmentService;
import com.example.equipment.service.StatsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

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
    private final Map<String, AgentSession> sessions = new ConcurrentHashMap<>();

    @Test
    void unknownToolIsRejectedByServiceExecution() throws Exception {
        AgentService service = service(expert());

        String result = invokeTool(service, "unknown_write_tool", Map.of(), "确认入库");

        assertTrue(result.contains("未知智能体工具"));
        verify(ledgerService, never()).promote(any());
        verify(packageService, never()).execute(any(), anyBoolean());
    }

    @Test
    void unknownRoleCannotExecuteDirectCommand() throws Exception {
        AgentService service = service(new PlatformUser("u-1", "未知角色", Set.of("UNKNOWN")));

        String result = invokeTool(service, "validate_batch", Map.of("batchId", 1), "校验批次 1");

        assertTrue(result.contains("无权限"));
        verify(ledgerService, never()).validate(any());
    }

    @Test
    void anonymousCannotExecuteConfirmedPromotion() throws Exception {
        AgentService service = service((PlatformIdentityProvider) () -> null);

        String result = invokeTool(service, "promote_batch", Map.of("batchId", 1), "确认入库");

        assertTrue(result.contains("无权限"));
        verify(ledgerService, never()).promote(any());
    }

    @Test
    void promotionRequiresExplicitConfirmationInCurrentUserMessage() throws Exception {
        AgentService service = service(expert());

        String result = invokeTool(service, "promote_batch", Map.of("batchId", 1), "请把批次入库");

        assertTrue(result.contains("明确确认"));
        verify(ledgerService, never()).promote(any());
    }

    @Test
    void expertCanPromoteAfterExplicitConfirmation() throws Exception {
        AgentService service = service(expert());
        when(ledgerService.promote(1L)).thenReturn(Map.of("status", "imported"));

        String result = invokeTool(service, "promote_batch", Map.of("batchId", 1), "确认入库");

        assertFalse(result.contains("工具执行失败"));
        verify(ledgerService).promote(1L);
    }

    @Test
    void packageExecutionRequiresItsOwnExplicitConfirmation() throws Exception {
        AgentService denied = service(expert());
        String deniedResult = invokeTool(denied, "execute_package", Map.of("packageId", 3), "执行压缩包");
        assertTrue(deniedResult.contains("明确确认"));
        verify(packageService, never()).execute(any(), anyBoolean());

        reset(llm);
        AgentService allowed = service(expert());
        when(packageService.execute(3L, false)).thenReturn(Map.of("status", "executed"));
        String allowedResult = invokeTool(allowed, "execute_package", Map.of("packageId", 3), "确认执行压缩包");
        assertFalse(allowedResult.contains("工具执行失败"));
        verify(packageService).execute(3L, false);
    }

    @Test
    void directCommandCannotBeReusedForAnotherWriteTool() throws Exception {
        AgentService service = service(expert());

        String result = invokeTool(service, "fix_row", Map.of(
                "batchId", 1, "rowNo", 15, "field", "设备位号", "value", "P-102"), "校验批次 1");

        assertTrue(result.contains("直接命令"));
        verify(ledgerService, never()).fix(any(), anyInt(), any(), any());
        verify(ledgerService, never()).validate(any());
    }

    @Test
    void templateModificationCommandCannotAuthorizeRowFix() throws Exception {
        AgentService service = service(expert());

        String result = invokeTool(service, "fix_row", Map.of(
                "batchId", 1, "rowNo", 15, "field", "设备位号", "value", "P-102"), "修改当前模板字段");

        assertTrue(result.contains("直接命令"));
        verify(ledgerService, never()).fix(any(), anyInt(), any(), any());
    }

    @Test
    void reportCommandCannotAuthorizeBatchValidation() throws Exception {
        AgentService service = service(expert());

        String result = invokeTool(service, "validate_batch", Map.of("batchId", 1), "生成校验报告");

        assertTrue(result.contains("直接命令"));
        verify(ledgerService, never()).validate(any());
    }

    @Test
    void expertDirectValidationCommandExecutes() throws Exception {
        AgentService service = service(expert());
        when(ledgerService.validate(1L)).thenReturn(Map.of("status", "validated"));

        String result = invokeTool(service, "validate_batch", Map.of("batchId", 1), "校验批次 1");

        assertFalse(result.contains("工具执行失败"));
        verify(ledgerService).validate(1L);
    }

    @Test
    void anonymousCanStillUseRegisteredReadOnlyTool() throws Exception {
        AgentService service = service((PlatformIdentityProvider) () -> null);
        when(ledgerService.batches()).thenReturn(List.of());

        String result = invokeTool(service, "list_batches", Map.of(), "查看批次");

        assertTrue(result.contains("当前没有任何批次"));
        verify(ledgerService).batches();
    }

    @Test
    void templateProposalConfirmationAlsoRejectsAnonymous() {
        AtomicReference<PlatformUser> current = new AtomicReference<>(expert());
        AgentService service = service(current::get);
        when(maintenance.preview(eq("T-1"), anyList())).thenReturn(preview());
        service.bindTemplate("s1", "T-1");
        Map<String, Object> proposal = service.proposeTemplatePatch("s1", "T-1", patch());
        current.set(null);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.confirmTemplateProposal("s1", String.valueOf(proposal.get("proposalId"))));

        assertEquals(403, error.getStatusCode().value());
        verify(maintenance, never()).apply(any(), anyList(), any());
    }

    private AgentService service(PlatformUser user) {
        return service(new ConfiguredIdentityProvider(user.userId(), user.displayName(), user.roles()));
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
        AgentTemplateProposalService proposals = new AgentTemplateProposalService(sessionRepo, maintenance);
        AgentToolExecutionGuard guard = new AgentToolExecutionGuard(new PlatformAccessService(identityProvider));
        AgentService service = new AgentService(llm, ledgerService, mock(EquipmentService.class),
                mock(StatsService.class), mock(EquipmentRepository.class), sessionRepo,
                mock(AgentMessageRepository.class), packageService, proposals, guard);
        ReflectionTestUtils.setField(service, "maxRounds", 2);
        return service;
    }

    private String invokeTool(AgentService service, String name, Map<String, Object> args,
                              String userMessage) throws Exception {
        reset(llm);
        when(llm.configured()).thenReturn(true);
        when(llm.chat(anyList(), anyList())).thenReturn(toolResponse(name, args), finalResponse());
        Map<String, Object> response = service.chat("s1", userMessage);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> traces = (List<Map<String, Object>>) response.get("toolCalls");
        assertEquals(1, traces.size());
        return String.valueOf(traces.get(0).get("result"));
    }

    private Map<String, Object> toolResponse(String name, Map<String, Object> args) throws Exception {
        return Map.of("choices", List.of(Map.of("message", Map.of(
                "content", "",
                "tool_calls", List.of(Map.of(
                        "id", "call-1",
                        "function", Map.of("name", name, "arguments", mapper.writeValueAsString(args))))))));
    }

    private Map<String, Object> finalResponse() {
        return Map.of("choices", List.of(Map.of("message", Map.of("content", "完成"))));
    }

    private PlatformUser expert() {
        return new PlatformUser("expert-01", "设备专家", Set.of("EXPERT"));
    }

    private List<Map<String, Object>> patch() {
        return List.of(Map.of("type", "field", "fieldId", 11L, "required", true));
    }

    private Map<String, Object> preview() {
        return Map.of("changeCount", 1, "changes", List.of(Map.of("type", "field")));
    }
}
