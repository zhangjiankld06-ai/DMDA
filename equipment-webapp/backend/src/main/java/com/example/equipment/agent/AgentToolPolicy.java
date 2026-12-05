package com.example.equipment.agent;

/** 智能体工具的确定性安全元数据。 */
public final class AgentToolPolicy {

    private AgentToolPolicy() {
    }

    public static AgentToolSpec of(String name) {
        return switch (name) {
            case "promote_batch" -> new AgentToolSpec(name, true, "BATCH_PROMOTE", "EXPLICIT_CONFIRM");
            case "execute_package", "fix_row" ->
                    new AgentToolSpec(name, true, "BATCH_WRITE", "EXPLICIT_CONFIRM");
            default -> new AgentToolSpec(name, false, "READ", "NONE");
        };
    }
}
