package com.example.equipment.agent;

import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.platform.identity.PlatformUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 在工具注册或真正执行前检查服务端身份和权限，不使用自然语言授权。 */
@Component
@RequiredArgsConstructor
public class AgentToolExecutionGuard {

    private final PlatformAccessService accessService;

    public AgentToolSpec authorize(String name) {
        AgentToolSpec spec = AgentToolPolicy.of(name);
        accessService.requirePermission(spec.permission());
        return spec;
    }

    public void requirePermission(String permission) {
        accessService.requirePermission(permission);
    }

    public PlatformUser requireAuthenticated() {
        return accessService.requireAuthenticated();
    }
}
