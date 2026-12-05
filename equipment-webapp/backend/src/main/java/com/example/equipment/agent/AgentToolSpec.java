package com.example.equipment.agent;

import java.util.Map;

public record AgentToolSpec(
        String name,
        boolean write,
        String permission,
        String confirmationPolicy,
        String purpose,
        Map<String, Object> inputSchema,
        String auditPolicy) {
}
