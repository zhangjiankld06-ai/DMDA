package com.example.equipment.platform.identity;

import java.util.Set;

/** 平台当前用户，只能由服务端身份提供器构造和提供。 */
public record PlatformUser(String userId, String displayName, Set<String> roles, Set<Long> equipmentIds) {

    public PlatformUser(String userId, String displayName, Set<String> roles) {
        this(userId, displayName, roles, Set.of());
    }

    public PlatformUser {
        roles = Set.copyOf(roles);
        equipmentIds = Set.copyOf(equipmentIds);
    }

    public boolean hasRole(String role) {
        return roles.contains(role);
    }
}
