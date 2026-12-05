package com.example.equipment.agent;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** 智能体对话接口 */
@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
public class AgentController {

    private final AgentService agentService;

    /**
     * 对话入口
     * 请求：{sessionId, message}；sessionId 为空时自动生成
     */
    @PostMapping("/chat")
    public Map<String, Object> chat(@RequestBody Map<String, Object> body) {
        String sessionId = body.get("sessionId") == null ? null : String.valueOf(body.get("sessionId"));
        if (sessionId == null || sessionId.isBlank()) {
            sessionId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        String message = body.get("message") == null ? "" : String.valueOf(body.get("message"));
        String templateCode = body.get("templateCode") == null ? null : String.valueOf(body.get("templateCode"));
        return agentService.chat(sessionId, message, templateCode);
    }

    /** 同步当前模板；切换模板会使旧模板的待确认方案失效。 */
    @PostMapping("/template-context")
    public Map<String, Object> bindTemplate(@RequestBody Map<String, Object> body) {
        String sessionId = required(body, "sessionId");
        String templateCode = body.get("templateCode") == null
                ? null : String.valueOf(body.get("templateCode"));
        agentService.bindTemplate(sessionId, templateCode);
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("sessionId", sessionId);
        result.put("currentTemplateCode", templateCode);
        return result;
    }

    @PostMapping("/proposals/confirm")
    public Map<String, Object> confirmProposal(@RequestBody Map<String, Object> body) {
        return agentService.confirmTemplateProposal(
                required(body, "sessionId"), required(body, "proposalId"));
    }

    @PostMapping("/proposals/cancel")
    public Map<String, Object> cancelProposal(@RequestBody Map<String, Object> body) {
        return agentService.cancelTemplateProposal(
                required(body, "sessionId"), required(body, "proposalId"));
    }

    @PostMapping("/actions/confirm")
    public Map<String, Object> confirmPendingAction(@RequestBody Map<String, Object> body) {
        return agentService.confirmPendingAction(required(body, "sessionId"), required(body, "actionId"));
    }

    @PostMapping("/actions/cancel")
    public Map<String, Object> cancelPendingAction(@RequestBody Map<String, Object> body) {
        return agentService.cancelPendingAction(required(body, "sessionId"), required(body, "actionId"));
    }

    /** 新建会话，并作废上一个会话尚未确认的模板方案。 */
    @PostMapping("/session")
    public Map<String, Object> newSession(@RequestBody(required = false) Map<String, Object> body) {
        String previous = body == null || body.get("previousSessionId") == null
                ? null : String.valueOf(body.get("previousSessionId"));
        return Map.of("sessionId", agentService.newSession(previous));
    }

    private String required(Map<String, Object> body, String key) {
        Object value = body.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalArgumentException(key + " 不能为空");
        }
        return String.valueOf(value);
    }
}
