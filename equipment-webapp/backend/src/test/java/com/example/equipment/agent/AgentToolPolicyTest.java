package com.example.equipment.agent;

import com.example.equipment.analysis.service.AnomalyAnalysisService;
import com.example.equipment.knowledge.service.KnowledgeSearchService;
import com.example.equipment.ledger.entity.AgentSession;
import com.example.equipment.ledger.repository.AgentMessageRepository;
import com.example.equipment.ledger.repository.AgentSessionRepository;
import com.example.equipment.ledger.service.LedgerService;
import com.example.equipment.packageimport.service.PackageService;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.identity.PlatformIdentityProvider;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.repository.EquipmentRepository;
import com.example.equipment.service.EquipmentService;
import com.example.equipment.service.StatsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class AgentToolPolicyTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void knowledgeAndAnalysisToolsAreReadOnlyWhileDraftMetadataRequiresConfirmation() {
        AgentToolSpec search = AgentToolPolicy.of("search_knowledge");
        AgentToolSpec analysis = AgentToolPolicy.of("get_analysis");

        assertFalse(search.write());
        assertFalse(analysis.write());
        assertEquals(PlatformAccessService.EQUIPMENT_READ, search.permission());
        assertEquals(PlatformAccessService.EQUIPMENT_READ, analysis.permission());
        assertEquals("NONE", search.confirmationPolicy());
        assertEquals("NONE", analysis.confirmationPolicy());
        assertEquals("EXPLICIT_CONFIRM",
                AgentToolPolicy.of("create_business_draft").confirmationPolicy());
    }

    @Test
    void expertCanReadScopedKnowledgeAndAnalysisWithoutCreatingPendingActions() throws Exception {
        KnowledgeSearchService knowledge = mock(KnowledgeSearchService.class);
        AnomalyAnalysisService analyses = mock(AnomalyAnalysisService.class);
        when(knowledge.search(7L, "振动", 5)).thenReturn(List.of(Map.of(
                "citationId", 12L, "documentId", 8L, "pageNo", 3,
                "excerpt", "历史检修原文", "score", 1, "version", 2, "sourceType", "DOCUMENT")));
        when(analyses.get(55L)).thenReturn(Map.of(
                "status", "INSUFFICIENT_EVIDENCE", "report", Map.of("id", 54L),
                "advice", "", "evidence", List.of(), "cases", List.of()));
        AgentService service = service(new PlatformUser(
                "expert-01", "设备专家", Set.of("EXPERT"), Set.of(7L)), knowledge, analyses);

        Map<String, Object> search = invokeTool(service, "search-session", "search_knowledge",
                Map.of("equipmentId", 7L, "query", "振动", "limit", 5));
        Map<String, Object> analysis = invokeTool(service, "analysis-session", "get_analysis",
                Map.of("anomalyId", 55L));

        assertNull(search.get("pendingAction"));
        assertNull(analysis.get("pendingAction"));
        assertTrue(String.valueOf(search.get("toolCalls")).contains("历史检修原文"), String.valueOf(search));
        assertTrue(String.valueOf(analysis.get("toolCalls")).contains("INSUFFICIENT_EVIDENCE"), String.valueOf(analysis));
        verify(knowledge).search(7L, "振动", 5);
        verify(analyses).get(55L);
    }

    @Test
    void anonymousCannotReadKnowledgeOrAnalysisThroughAgentTools() throws Exception {
        KnowledgeSearchService knowledge = mock(KnowledgeSearchService.class);
        AnomalyAnalysisService analyses = mock(AnomalyAnalysisService.class);
        AgentService service = service(null, knowledge, analyses);

        Map<String, Object> search = invokeTool(service, "anonymous-search", "search_knowledge",
                Map.of("equipmentId", 7L, "query", "振动", "limit", 5));
        Map<String, Object> analysis = invokeTool(service, "anonymous-analysis", "get_analysis",
                Map.of("anomalyId", 55L));

        assertTrue(String.valueOf(search.get("toolCalls")).contains("无权限"), String.valueOf(search));
        assertTrue(String.valueOf(analysis.get("toolCalls")).contains("无权限"), String.valueOf(analysis));
        assertNull(search.get("pendingAction"));
        assertNull(analysis.get("pendingAction"));
        verifyNoInteractions(knowledge, analyses);
    }

    private AgentService service(PlatformUser user, KnowledgeSearchService knowledge,
                                 AnomalyAnalysisService analyses) {
        PlatformIdentityProvider identities = () -> user;
        Map<String, AgentSession> sessions = new ConcurrentHashMap<>();
        AgentSessionRepository sessionRepo = mock(AgentSessionRepository.class);
        when(sessionRepo.findBySessionId(anyString())).thenAnswer(invocation ->
                Optional.ofNullable(sessions.get(invocation.getArgument(0))));
        when(sessionRepo.save(any(AgentSession.class))).thenAnswer(invocation -> {
            AgentSession session = invocation.getArgument(0);
            sessions.put(session.getSessionId(), session);
            return session;
        });
        PlatformAccessService access = new PlatformAccessService(identities);
        DeepSeekClient llm = mock(DeepSeekClient.class);
        when(llm.configured()).thenReturn(true);
        AgentService service = new AgentService(llm, mock(LedgerService.class),
                mock(EquipmentService.class), mock(StatsService.class), mock(EquipmentRepository.class),
                sessionRepo, mock(AgentMessageRepository.class), mock(PackageService.class),
                mock(AgentTemplateProposalService.class), new AgentToolExecutionGuard(access),
                mock(AgentPendingActionService.class), knowledge, analyses, mock(PlatformAuditService.class),
                mock(com.example.equipment.workorder.service.WorkOrderService.class));
        ReflectionTestUtils.setField(service, "llm", llm);
        ReflectionTestUtils.setField(service, "maxRounds", 2);
        return service;
    }

    private Map<String, Object> invokeTool(AgentService service, String sessionId, String name,
                                           Map<String, Object> args) throws Exception {
        DeepSeekClient llm = (DeepSeekClient) ReflectionTestUtils.getField(service, "llm");
        reset(llm);
        when(llm.configured()).thenReturn(true);
        Map<String, Object> call = Map.of("id", "call-1", "function", Map.of(
                "name", name, "arguments", mapper.writeValueAsString(args)));
        Map<String, Object> toolResponse = Map.of("choices", List.of(Map.of("message", Map.of(
                "content", "", "tool_calls", List.of(call)))));
        Map<String, Object> finalResponse = Map.of("choices", List.of(Map.of(
                "message", Map.of("content", "完成"))));
        when(llm.chat(anyList(), anyList())).thenReturn(toolResponse, finalResponse);
        return service.chat(sessionId, "读取数据");
    }
}
