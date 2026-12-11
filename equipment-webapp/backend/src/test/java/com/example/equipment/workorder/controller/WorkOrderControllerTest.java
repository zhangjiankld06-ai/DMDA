package com.example.equipment.workorder.controller;

import com.example.equipment.agent.AgentPendingAction;
import com.example.equipment.agent.AgentPendingActionService;
import com.example.equipment.agent.AgentToolExecutionGuard;
import com.example.equipment.agent.AgentToolSpec;
import com.example.equipment.integration.workorder.dto.WorkOrderResult;
import com.example.equipment.integration.workorder.dto.WorkOrderView;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.workorder.model.StandardWorkOrderStatus;
import com.example.equipment.workorder.service.WorkOrderService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkOrderControllerTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final WorkOrderService workOrders = mock(WorkOrderService.class);
    private final AgentPendingActionService pendingActions = mock(AgentPendingActionService.class);
    private final AtomicReference<PlatformUser> currentUser = new AtomicReference<>(expert());

    @Test
    void queryDetailAndSyncUseTheExistingReadServiceContract() throws Exception {
        WorkOrderView view = view();
        when(workOrders.query(anyMap())).thenReturn(List.of(view));
        when(workOrders.sync("WO-1")).thenReturn(view);
        MockMvc mvc = mvc();

        mvc.perform(get("/api/work-orders"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].externalWorkOrderId").value("WO-1"));
        mvc.perform(get("/api/work-orders")
                        .param("deviceExternalCode", "P-101")
                        .param("standardStatus", "CREATED"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/work-orders/WO-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.externalWorkOrderId").value("WO-1"));
        mvc.perform(post("/api/work-orders/WO-1/sync"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.standardStatus").value("CREATED"));

        verify(workOrders).query(Map.of());
        verify(workOrders).query(Map.of("deviceExternalCode", "P-101", "standardStatus", "CREATED"));
        verify(workOrders, times(2)).sync("WO-1");
        verifyNoInteractions(pendingActions);
    }

    @Test
    void readActionsDelegateToQueryAndSync() throws Exception {
        when(workOrders.query(anyMap())).thenReturn(List.of(view()));
        when(workOrders.sync("WO-1")).thenReturn(view());
        MockMvc mvc = mvc();

        mvc.perform(post("/api/work-orders/actions/work_order.query")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("sessionId", "session-1", "args", Map.of()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].externalWorkOrderId").value("WO-1"));
        mvc.perform(post("/api/work-orders/actions/work_order.sync")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("sessionId", "session-1", "args",
                                Map.of("externalWorkOrderId", "WO-1")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.externalWorkOrderId").value("WO-1"));

        verify(workOrders).query(Map.of());
        verify(workOrders).sync("WO-1");
        verifyNoInteractions(pendingActions);
    }

    @ParameterizedTest
    @ValueSource(strings = {"work_order.create", "work_order.accept", "work_order.progress",
            "work_order.complete", "work_order.close"})
    void writeActionsOnlyCreatePendingAndOverrideCommandId(String tool) throws Exception {
        if (!tool.endsWith(".close")) {
            currentUser.set(expert());
        } else {
            currentUser.set(admin());
        }
        stubPending();
        MockMvc mvc = mvc();

        mvc.perform(post("/api/work-orders/actions/" + tool)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("sessionId", "session-1", "args", workOrderArgs(tool)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("action-1"))
                .andExpect(jsonPath("$.tool").value(tool));

        ArgumentCaptor<AgentToolSpec> spec = ArgumentCaptor.forClass(AgentToolSpec.class);
        ArgumentCaptor<Map<String, Object>> args = ArgumentCaptor.forClass(Map.class);
        verify(pendingActions).createPending(eq("session-1"), spec.capture(), args.capture());
        assertEquals(tool, spec.getValue().name());
        assertEquals("SERVER_PENDING_ACTION", spec.getValue().confirmationPolicy());
        assertNotEquals("browser-command-id", args.getValue().get("commandId"));
        assertDoesNotThrow(() -> UUID.fromString(String.valueOf(args.getValue().get("commandId"))));
        assertFalse(args.getValue().containsKey("agentActionId"));
        verifyNoInteractions(workOrders);
    }

    @Test
    void unknownActionReturns400WithoutServiceOrPendingCalls() throws Exception {
        mvc().perform(post("/api/work-orders/actions/work_order.delete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("sessionId", "session-1", "args", Map.of()))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("未知智能体工具")));
        mvc().perform(post("/api/work-orders/actions/promote_batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("sessionId", "session-1", "args", Map.of("batchId", 1)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("未知工单工具")));

        verifyNoInteractions(workOrders, pendingActions);
    }

    @Test
    void anonymousUnknownRolesAndExpertCloseAreForbidden() throws Exception {
        MockMvc mvc = mvc();
        currentUser.set(null);
        mvc.perform(get("/api/work-orders")).andExpect(status().isForbidden());

        currentUser.set(new PlatformUser("viewer-1", "未知角色", Set.of("VIEWER")));
        mvc.perform(post("/api/work-orders/actions/work_order.create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("sessionId", "session-1", "args", workOrderArgs("work_order.create")))))
                .andExpect(status().isForbidden());

        currentUser.set(expert());
        mvc.perform(post("/api/work-orders/actions/work_order.close")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("sessionId", "session-1", "args", workOrderArgs("work_order.close")))))
                .andExpect(status().isForbidden());

        verifyNoInteractions(workOrders, pendingActions);
    }

    @Test
    void recoverMapsPresentResultTo200AndUnresolvedTo202() throws Exception {
        WorkOrderResult result = new WorkOrderResult("command-1", "WO-1", StandardWorkOrderStatus.CREATED,
                "REMOTE_CREATED", LocalDateTime.now(), "correlation-1");
        when(workOrders.recover("command-1")).thenReturn(Optional.of(result), Optional.empty());
        MockMvc mvc = mvc();

        mvc.perform(post("/api/work-orders/commands/command-1/recover"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commandId").value("command-1"))
                .andExpect(jsonPath("$.correlationId").value("correlation-1"));
        mvc.perform(post("/api/work-orders/commands/command-1/recover"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("UNKNOWN"));

        verify(workOrders, times(2)).recover("command-1");
    }

    @Test
    void malformedActionArgumentsReturn400() throws Exception {
        mvc().perform(post("/api/work-orders/actions/work_order.create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionId\":\"session-1\",\"args\":\"not-an-object\"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(workOrders, pendingActions);
    }

    private MockMvc mvc() {
        PlatformAccessService access = new PlatformAccessService(currentUser::get);
        return MockMvcBuilders.standaloneSetup(new WorkOrderController(
                workOrders, pendingActions, new AgentToolExecutionGuard(access))).build();
    }

    private void stubPending() {
        when(pendingActions.createPending(anyString(), any(), anyMap())).thenAnswer(invocation -> {
            AgentToolSpec spec = invocation.getArgument(1);
            AgentPendingAction action = new AgentPendingAction();
            action.setId("action-1");
            action.setSessionId(invocation.getArgument(0));
            action.setToolName(spec.name());
            return action;
        });
        when(pendingActions.response(any())).thenAnswer(invocation -> {
            AgentPendingAction action = invocation.getArgument(0);
            return Map.of("id", action.getId(), "sessionId", action.getSessionId(), "tool", action.getToolName());
        });
    }

    private Map<String, Object> workOrderArgs(String tool) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("commandId", "browser-command-id");
        args.put("agentActionId", "browser-action-id");
        if (tool.endsWith(".create")) {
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
        if (tool.endsWith(".accept")) args.put("parameters", Map.of("assignee", "expert-01"));
        if (tool.endsWith(".progress")) args.put("parameters", Map.of("feedback", "已开始"));
        if (tool.endsWith(".complete")) args.put("parameters", Map.of("result", "已完成"));
        if (tool.endsWith(".close")) args.put("parameters", Map.of("closeComment", "确认关闭"));
        return args;
    }

    private WorkOrderView view() {
        return new WorkOrderView("SIMULATED", "WO-1", "P-101", "检修原油泵", "检查机械密封",
                "REPAIR", "MECHANICAL", LocalDateTime.parse("2026-12-12T08:00:00"),
                LocalDateTime.parse("2026-12-12T10:00:00"), List.of(), StandardWorkOrderStatus.CREATED,
                "REMOTE_CREATED", LocalDateTime.parse("2026-12-11T12:00:00"), "command-1",
                "correlation-1", LocalDateTime.parse("2026-12-11T11:00:00"));
    }

    private String json(Object value) throws Exception {
        return mapper.writeValueAsString(value);
    }

    private PlatformUser expert() {
        return new PlatformUser("expert-01", "设备专家", Set.of("EXPERT"), Set.of(7L));
    }

    private PlatformUser admin() {
        return new PlatformUser("admin-01", "平台管理员", Set.of("PLATFORM_ADMIN"));
    }
}
