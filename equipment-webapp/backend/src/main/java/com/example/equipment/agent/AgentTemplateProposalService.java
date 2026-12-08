package com.example.equipment.agent;

import com.example.equipment.ledger.entity.AgentSession;
import com.example.equipment.ledger.repository.AgentSessionRepository;
import com.example.equipment.ledger.repository.ImportBatchRepository;
import com.example.equipment.ledger.service.TemplateMaintenanceService;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.identity.PlatformUser;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;

/** 模板方案状态机。所有读写都锁定同一会话行，确认与模板切换不能交叉执行。 */
@Service
@RequiredArgsConstructor
public class AgentTemplateProposalService {

    private final AgentSessionRepository sessionRepo;
    private final ImportBatchRepository batchRepo;
    private final TemplateMaintenanceService templateMaintenanceService;
    private final PlatformAccessService accessService;
    private final ObjectMapper mapper = new ObjectMapper();

    @Transactional
    public void bindTemplate(String sessionId, String templateCode) {
        PlatformUser user = accessService.requireAuthenticated();
        AgentSession session = getOrCreateSession(sessionId);
        if (templateCode == null || templateCode.isBlank()) {
            requireProposalOwnerIfPresent(session, user.userId());
            clearPendingProposal(session);
            session.setCurrentTemplateCode(null);
        } else {
            String code = templateCode.trim();
            if (!code.equals(session.getCurrentTemplateCode())) {
                requireProposalOwnerIfPresent(session, user.userId());
                clearPendingProposal(session);
            }
            session.setCurrentTemplateCode(code);
        }
        session.setUpdatedAt(LocalDateTime.now());
        sessionRepo.save(session);
    }

    /** 批次上下文按批次→会话顺序加锁，与批次删除保持一致。 */
    @Transactional
    public void updateBatchContext(String sessionId, Long batchId) {
        if (batchId != null) {
            batchRepo.findByIdForUpdate(batchId)
                    .orElseThrow(() -> new IllegalArgumentException("批次不存在：" + batchId));
        }
        AgentSession session = getOrCreateSession(sessionId);
        session.setCurrentBatchId(batchId);
        session.setUpdatedAt(LocalDateTime.now());
        sessionRepo.save(session);
    }

    /** 只暂存服务端预览和操作，不执行模板写入；模型参数不能建立模板上下文。 */
    @Transactional
    public Map<String, Object> proposeTemplatePatch(
            String sessionId, String templateCode, List<Map<String, Object>> changes) {
        PlatformUser user = accessService.requireAuthenticated();
        AgentSession session = getOrCreateSession(sessionId);
        requireProposalOwnerIfPresent(session, user.userId());
        if (session.getCurrentTemplateCode() == null) {
            throw new IllegalStateException("请先在数据池选择当前模板，再生成修改方案");
        }
        if (templateCode == null || !templateCode.equals(session.getCurrentTemplateCode())) {
            throw new IllegalArgumentException("只能修改当前模板：" + session.getCurrentTemplateCode());
        }
        Map<String, Object> preview = templateMaintenanceService.preview(templateCode, changes);
        Map<String, Object> proposal = new LinkedHashMap<>();
        String proposalId = UUID.randomUUID().toString();
        proposal.put("proposalId", proposalId);
        proposal.put("templateCode", templateCode);
        proposal.put("status", "pending");
        proposal.put("changeCount", preview.get("changeCount"));
        proposal.put("changes", preview.get("changes"));

        Map<String, Object> stored = new LinkedHashMap<>();
        stored.put("proposal", proposal);
        stored.put("patch", changes);
        session.setPendingProposalId(proposalId);
        session.setPendingProposalJson(toJson(stored));
        session.setPendingProposalOwnerId(user.userId());
        session.setUpdatedAt(LocalDateTime.now());
        sessionRepo.save(session);
        return proposal;
    }

    /** 确认使用服务端暂存 patch；模板写入和方案核销在同一个数据库事务中完成。 */
    @Transactional
    public Map<String, Object> confirmTemplateProposal(String sessionId, String proposalId) {
        PlatformUser user = accessService.requireAuthenticated();
        AgentSession session = getOrCreateSession(sessionId);
        Map<String, Object> stored = pendingProposalWrapper(session, user.userId());
        Map<String, Object> proposal = asMap(stored.get("proposal"));
        if (proposalId == null || !proposalId.equals(session.getPendingProposalId())
                || !proposalId.equals(str(proposal.get("proposalId")))) {
            throw new IllegalStateException("待确认方案不存在或已失效，请重新生成");
        }
        String templateCode = str(proposal.get("templateCode"));
        if (!templateCode.equals(session.getCurrentTemplateCode())) {
            clearPendingProposal(session);
            sessionRepo.save(session);
            throw new IllegalStateException("当前模板已切换，旧方案已失效");
        }
        List<Map<String, Object>> patch = asList(stored.get("patch"));
        if (patch == null) throw new IllegalStateException("待确认方案内容不完整，请重新生成");
        Map<String, Object> result = new LinkedHashMap<>(
                templateMaintenanceService.apply(templateCode, patch, "agent"));
        clearPendingProposal(session);
        session.setUpdatedAt(LocalDateTime.now());
        sessionRepo.save(session);
        result.put("proposalId", proposalId);
        return result;
    }

    @Transactional
    public Map<String, Object> cancelTemplateProposal(String sessionId, String proposalId) {
        PlatformUser user = accessService.requireAuthenticated();
        AgentSession session = getOrCreateSession(sessionId);
        pendingProposalWrapper(session, user.userId());
        if (proposalId == null || !proposalId.equals(session.getPendingProposalId())) {
            throw new IllegalStateException("待确认方案已失效");
        }
        String cancelledId = session.getPendingProposalId();
        clearPendingProposal(session);
        session.setUpdatedAt(LocalDateTime.now());
        sessionRepo.save(session);
        return Map.of("cancelled", true, "proposalId", cancelledId);
    }

    @Transactional
    public String newSession(String previousSessionId) {
        PlatformUser user = accessService.requireAuthenticated();
        if (previousSessionId != null && !previousSessionId.isBlank()) {
            AgentSession previous = getOrCreateSession(previousSessionId);
            requireProposalOwnerIfPresent(previous, user.userId());
            clearPendingProposal(previous);
            previous.setUpdatedAt(LocalDateTime.now());
            sessionRepo.save(previous);
        }
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private AgentSession getOrCreateSession(String sessionId) {
        return sessionRepo.findBySessionIdForUpdate(sessionId).orElseGet(() -> {
            AgentSession session = new AgentSession();
            session.setSessionId(sessionId);
            session.setCreatedAt(LocalDateTime.now());
            session.setUpdatedAt(LocalDateTime.now());
            return sessionRepo.save(session);
        });
    }

    private Map<String, Object> pendingProposalWrapper(AgentSession session, String userId) {
        if (session.getPendingProposalJson() == null || session.getPendingProposalJson().isBlank()) {
            throw new IllegalStateException("当前没有待确认的模板修改方案");
        }
        requireProposalOwnerIfPresent(session, userId);
        Map<String, Object> stored = parseArgs(session.getPendingProposalJson());
        if (stored.isEmpty()) throw new IllegalStateException("待确认方案无法读取，请重新生成");
        return stored;
    }

    private void requireProposalOwnerIfPresent(AgentSession session, String userId) {
        boolean hasPending = session.getPendingProposalId() != null
                || (session.getPendingProposalJson() != null && !session.getPendingProposalJson().isBlank());
        if (!hasPending) return;
        String ownerId = session.getPendingProposalOwnerId();
        if (ownerId == null || ownerId.isBlank() || !ownerId.equals(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "模板方案不属于当前用户或缺少所有者");
        }
    }

    private void clearPendingProposal(AgentSession session) {
        session.setPendingProposalId(null);
        session.setPendingProposalJson(null);
        session.setPendingProposalOwnerId(null);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> asList(Object value) {
        return value instanceof List ? (List<Map<String, Object>>) value : null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseArgs(String json) {
        try {
            return mapper.readValue(json, Map.class);
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("模板方案序列化失败", e);
        }
    }

    private String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
