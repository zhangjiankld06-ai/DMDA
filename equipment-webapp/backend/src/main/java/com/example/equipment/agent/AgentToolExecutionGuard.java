package com.example.equipment.agent;

import com.example.equipment.platform.access.PlatformAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 在工具真正执行前检查服务端权限和本轮用户命令。 */
@Component
@RequiredArgsConstructor
public class AgentToolExecutionGuard {

    private final PlatformAccessService accessService;

    public AgentToolSpec authorize(String name, String userMessage) {
        AgentToolSpec spec = AgentToolPolicy.of(name);
        if (!spec.write()) return spec;
        accessService.requirePermission(spec.permission());
        String message = userMessage == null ? "" : userMessage.trim();
        switch (spec.confirmationPolicy()) {
            case "DIRECT_COMMAND" -> requireDirectCommand(name, message);
            case "EXPLICIT_CONFIRM" -> requireExplicitConfirmation(name, message);
            default -> throw new IllegalStateException("写工具确认策略无效：" + name);
        }
        return spec;
    }

    public void requirePermission(String permission) {
        accessService.requirePermission(permission);
    }

    private void requireDirectCommand(String name, String message) {
        boolean direct = switch (name) {
            case "fix_row" -> containsAny(message, "行", "数据池")
                    && containsAny(message, "修正", "修改", "改成", "改为");
            case "validate_batch" -> message.contains("校验") && !message.contains("报告");
            case "generate_report" -> message.contains("报告")
                    && containsAny(message, "生成", "导出", "下载");
            case "propose_template_patch" -> message.contains("模板")
                    && containsAny(message, "修改", "调整", "变更", "新增", "删除", "启用", "停用");
            default -> false;
        };
        if (!direct) {
            throw new IllegalStateException("本轮用户消息未给出该工具所需的直接命令：" + name);
        }
    }

    private void requireExplicitConfirmation(String name, String message) {
        boolean confirmed = switch (name) {
            case "promote_batch" -> containsAny(message, "确认入库", "可以导入");
            case "execute_package" -> message.contains("确认执行");
            default -> false;
        };
        if (!confirmed) {
            throw new IllegalStateException("写操作需要用户本轮明确确认：" + name);
        }
    }

    private boolean containsAny(String message, String... candidates) {
        for (String candidate : candidates) {
            if (message.contains(candidate)) return true;
        }
        return false;
    }
}
