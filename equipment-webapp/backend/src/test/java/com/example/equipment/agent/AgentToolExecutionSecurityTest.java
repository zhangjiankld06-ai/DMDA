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
import com.example.equipment.integration.workorder.dto.WorkOrderResult;
import com.example.equipment.packageimport.service.PackageService;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.identity.ConfiguredIdentityProvider;
import com.example.equipment.platform.identity.PlatformIdentityProvider;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.repository.EquipmentRepository;
import com.example.equipment.workorder.model.StandardWorkOrderStatus;
import com.example.equipment.workorder.model.WorkOrderCommandType;
import com.example.equipment.workorder.service.WorkOrderService;
import com.example.equipment.service.EquipmentService;
import com.example.equipment.service.StatsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import java.util.UUID;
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
    private final WorkOrderService workOrderService = mock(WorkOrderService.class);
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

    @Test
    void workOrderToolsDeclarePermissionsConfirmationAndStrictSchemas() {
        Map<String, String> permissions = new LinkedHashMap<>();
        permissions.put("work_order.query", "WORK_ORDER_READ");
        permissions.put("work_order.sync", "WORK_ORDER_READ");
        permissions.put("work_order.create", "WORK_ORDER_CREATE");
        permissions.put("work_order.accept", "WORK_ORDER_ACCEPT");
        permissions.put("work_order.progress", "WORK_ORDER_PROGRESS");
        permissions.put("work_order.complete", "WORK_ORDER_COMPLETE");
        permissions.put("work_order.close", "WORK_ORDER_CLOSE");

        permissions.forEach((name, permission) -> {
            AgentToolSpec spec = AgentToolPolicy.of(name);
            boolean write = !name.endsWith(".query") && !name.endsWith(".sync");
            assertEquals(permission, spec.permission(), name);
            assertEquals(write, spec.write(), name);
            assertEquals(write ? "SERVER_PENDING_ACTION" : "NONE", spec.confirmationPolicy(), name);
            assertEquals(false, spec.inputSchema().get("additionalProperties"), name);
            @SuppressWarnings("unchecked")
            Map<String, Object> properties = (Map<String, Object>) spec.inputSchema().get("properties");
            assertFalse(properties.containsKey("commandId"), name + " 不能允许模型指定 commandId");
            assertFalse(properties.containsKey("agentActionId"), name + " 不能暴露内部审批关联字段");
        });
        assertEquals(List.of(), AgentToolPolicy.of("work_order.query").inputSchema().get("required"));
        assertEquals(List.of("externalWorkOrderId"),
                AgentToolPolicy.of("work_order.sync").inputSchema().get("required"));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void exposedWorkOrderSchemasAreStrictWithoutRequiringQueryFilters() throws Exception {
        AgentService service = service(expert());
        invokeTool(service, "schema-session", "work_order.query", Map.of(), "查询工单");
        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(llm, times(2)).chat(anyList(), captor.capture());

        Map<String, Map<String, Object>> schemas = new LinkedHashMap<>();
        for (Map<String, Object> tool : captor.getAllValues().get(0)) {
            Map<String, Object> function = (Map<String, Object>) tool.get("function");
            String name = String.valueOf(function.get("name"));
            if (name.startsWith("work_order.")) {
                schemas.put(name, (Map<String, Object>) function.get("parameters"));
            }
        }

        assertEquals(Set.of("work_order.query", "work_order.sync", "work_order.create",
                "work_order.accept", "work_order.progress", "work_order.complete", "work_order.close"),
                schemas.keySet());
        schemas.forEach((name, schema) -> {
            assertEquals(false, schema.get("additionalProperties"), name);
            assertFalse(((Map<String, Object>) schema.get("properties")).containsKey("commandId"), name);
            assertFalse(((Map<String, Object>) schema.get("properties")).containsKey("agentActionId"), name);
        });
        assertEquals(List.of(), schemas.get("work_order.query").get("required"));
        assertEquals(List.of("externalWorkOrderId"), schemas.get("work_order.sync").get("required"));
        Map<String, Object> legacy = (Map<String, Object>) captor.getAllValues().get(0).stream()
                .filter(tool -> "list_issues".equals(((Map<String, Object>) tool.get("function")).get("name")))
                .findFirst().orElseThrow().get("function");
        assertNull(((Map<String, Object>) legacy.get("parameters")).get("additionalProperties"));
    }

    @Test
    void workOrderReadToolsDelegateWithoutCreatingPendingActions() throws Exception {
        AgentService service = service(expert());

        Map<String, Object> query = invokeTool(service, "query-session", "work_order.query",
                Map.of(), "查询全部工单");
        Map<String, Object> sync = invokeTool(service, "sync-session", "work_order.sync",
                Map.of("externalWorkOrderId", "WO-1"), "同步工单");

        assertNull(query.get("pendingAction"));
        assertNull(sync.get("pendingAction"));
        verify(workOrderService).query(Map.of());
        verify(workOrderService).sync("WO-1");
        assertTrue(actions.isEmpty());
    }

    @Test
    void everyExpertWorkOrderWriteCreatesPendingWithServerCommandId() throws Exception {
        AgentService service = service(expert());
        int session = 1;
        for (String name : List.of("work_order.create", "work_order.accept",
                "work_order.progress", "work_order.complete")) {
            Map<String, Object> response = invokeTool(service, "work-order-" + session++, name,
                    workOrderArgs(name), "请执行工单操作");
            Map<String, Object> stored = pending(response);
            @SuppressWarnings("unchecked")
            Map<String, Object> storedArgs = (Map<String, Object>) stored.get("args");
            assertNotEquals("model-command-id", storedArgs.get("commandId"), name);
            assertDoesNotThrow(() -> UUID.fromString(String.valueOf(storedArgs.get("commandId"))), name);
            assertFalse(storedArgs.containsKey("agentActionId"), name);
        }

        verifyNoInteractions(workOrderService);
    }

    @Test
    void closeIsRestrictedToPlatformAdmin() throws Exception {
        AgentService expertService = service(expert());
        Map<String, Object> rejected = invokeTool(expertService, "expert-close", "work_order.close",
                workOrderArgs("work_order.close"), "关闭工单");
        assertTrue(String.valueOf(rejected.get("toolCalls")).contains("无权限"));
        assertNull(rejected.get("pendingAction"));

        AgentService adminService = service(new PlatformUser(
                "admin-01", "平台管理员", Set.of("PLATFORM_ADMIN")));
        Map<String, Object> accepted = invokeTool(adminService, "admin-close", "work_order.close",
                workOrderArgs("work_order.close"), "关闭工单");
        assertNotNull(accepted.get("pendingAction"));
        verifyNoInteractions(workOrderService);
    }

    @Test
    void workOrderConfirmationUsesStoredParametersAndExistingEndpoint() throws Exception {
        AgentService service = service(expert());
        Map<String, Object> created = invokeTool(service, "work-order-confirm", "work_order.create",
                workOrderArgs("work_order.create"), "创建工单");
        String actionId = String.valueOf(pending(created).get("id"));
        @SuppressWarnings("unchecked")
        Map<String, Object> storedArgs = (Map<String, Object>) pending(created).get("args");
        String serverCommandId = String.valueOf(storedArgs.get("commandId"));
        assertFalse(storedArgs.containsKey("agentActionId"));
        when(workOrderService.create(anyMap())).thenReturn(new WorkOrderResult(serverCommandId, "WO-1",
                StandardWorkOrderStatus.CREATED, "REMOTE_CREATED", LocalDateTime.now(), "correlation-1"));
        clearInvocations(llm);
        Map<String, Object> body = new HashMap<>();
        body.put("sessionId", "work-order-confirm");
        body.put("actionId", actionId);
        body.put("args", Map.of("commandId", "attacker-command", "agentActionId", "attacker-action",
                "title", "篡改标题"));

        Map<String, Object> confirmed = new AgentController(service).confirmPendingAction(body);

        assertEquals("SUCCESS", confirmed.get("status"));
        ArgumentCaptor<Map<String, Object>> args = ArgumentCaptor.forClass(Map.class);
        verify(workOrderService).create(args.capture());
        assertEquals(serverCommandId, args.getValue().get("commandId"));
        assertEquals(actionId, args.getValue().get("agentActionId"));
        assertEquals("检修原油泵", args.getValue().get("title"));
        verify(llm, never()).chat(anyList(), anyList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"work_order.accept", "work_order.progress", "work_order.complete", "work_order.close"})
    void everyTransitionConfirmationBindsTheClaimedPendingAction(String tool) throws Exception {
        AgentService service = service(tool.endsWith(".close")
                ? new PlatformUser("admin-01", "平台管理员", Set.of("PLATFORM_ADMIN")) : expert());
        String sessionId = tool.substring(tool.lastIndexOf('.') + 1) + "-confirm";
        Map<String, Object> created = invokeTool(service, sessionId, tool, workOrderArgs(tool), "流转工单");
        String actionId = String.valueOf(pending(created).get("id"));
        @SuppressWarnings("unchecked")
        Map<String, Object> storedArgs = (Map<String, Object>) pending(created).get("args");
        assertFalse(storedArgs.containsKey("agentActionId"));
        WorkOrderCommandType expectedType = switch (tool) {
            case "work_order.accept" -> WorkOrderCommandType.ACCEPT;
            case "work_order.progress" -> WorkOrderCommandType.PROGRESS;
            case "work_order.complete" -> WorkOrderCommandType.COMPLETE;
            case "work_order.close" -> WorkOrderCommandType.CLOSE;
            default -> throw new IllegalArgumentException("未知工单流转工具：" + tool);
        };

        Map<String, Object> confirmed = service.confirmPendingAction(sessionId, actionId);

        assertEquals("SUCCESS", confirmed.get("status"));
        ArgumentCaptor<Map<String, Object>> args = ArgumentCaptor.forClass(Map.class);
        verify(workOrderService).transition(eq(expectedType), args.capture());
        assertEquals(actionId, args.getValue().get("agentActionId"));
        assertNotEquals("model-action-id", args.getValue().get("agentActionId"));
    }

    @Test
    void workOrderPendingParameterTamperingIsRejected() throws Exception {
        AgentService service = service(expert());
        Map<String, Object> created = invokeTool(service, "work-order-tamper", "work_order.create",
                workOrderArgs("work_order.create"), "创建工单");
        String actionId = String.valueOf(pending(created).get("id"));
        actions.get(actionId).setArgsJson("{\"commandId\":\"attacker-command\",\"title\":\"篡改标题\"}");

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.confirmPendingAction("work-order-tamper", actionId));

        assertEquals(409, error.getStatusCode().value());
        verifyNoInteractions(workOrderService);
    }

    private Map<String, Object> workOrderArgs(String name) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("commandId", "model-command-id");
        args.put("agentActionId", "model-action-id");
        if ("work_order.create".equals(name)) {
            args.put("deviceExternalCode", "P-101");
            args.put("title", "检修原油泵");
            args.put("description", "检查机械密封");
            args.put("workType", "REPAIR");
            args.put("professional", "MECHANICAL");
            args.put("plannedStart", "2026-12-12T08:00:00");
            args.put("plannedEnd", "2026-12-12T10:00:00");
            args.put("attachments", List.of());
            return args;
        }
        args.put("externalWorkOrderId", "WO-1");
        args.put("expectedRemoteStatus", "REMOTE_STATUS");
        Map<String, Object> parameters = switch (name) {
            case "work_order.accept" -> new LinkedHashMap<>(Map.of("assignee", "expert-01"));
            case "work_order.progress" -> new LinkedHashMap<>(Map.of("feedback", "已开始", "progressPercent", 20));
            case "work_order.complete" -> new LinkedHashMap<>(Map.of("result", "检修完成"));
            case "work_order.close" -> new LinkedHashMap<>(Map.of("closeComment", "确认关闭"));
            default -> throw new IllegalArgumentException("未知工单写工具：" + name);
        };
        args.put("parameters", parameters);
        return args;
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
                mock(KnowledgeSearchService.class), mock(AnomalyAnalysisService.class), auditService, workOrderService);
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
