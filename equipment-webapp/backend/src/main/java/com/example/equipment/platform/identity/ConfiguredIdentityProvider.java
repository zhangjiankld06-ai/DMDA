package com.example.equipment.platform.identity;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** 从服务端配置读取身份，不接收请求体、请求头或请求参数中的用户信息。 */
@Component
public class ConfiguredIdentityProvider implements PlatformIdentityProvider {

    private final PlatformUser currentUser;

    public ConfiguredIdentityProvider(String userId, String displayName, Set<String> roles) {
        this.currentUser = new PlatformUser(userId, displayName, roles);
    }

    @Autowired
    public ConfiguredIdentityProvider(
            @Value("${platform.identity.user-id:}") String userId,
            @Value("${platform.identity.display-name:}") String displayName,
            @Value("${platform.identity.roles:}") String roles,
            @Value("${platform.identity.dev-enabled:false}") boolean devEnabled) {
        this.currentUser = configuredUser(userId, displayName, parseRoles(roles), devEnabled);
    }

    @Override
    public PlatformUser currentUser() {
        return currentUser;
    }

    private static PlatformUser configuredUser(String userId, String displayName,
                                                Set<String> roles, boolean devEnabled) {
        if (devEnabled) {
            return new PlatformUser(
                    userId == null || userId.isBlank() ? "local-expert" : userId,
                    displayName == null || displayName.isBlank() ? "本地开发专家（仅开发）" : displayName,
                    roles.isEmpty() ? Set.of("EXPERT") : roles);
        }
        if (userId == null || userId.isBlank()) return null;
        return new PlatformUser(userId,
                displayName == null || displayName.isBlank() ? userId : displayName, roles);
    }

    private static Set<String> parseRoles(String roles) {
        return Arrays.stream((roles == null ? "" : roles).split(","))
                .map(String::trim)
                .filter(role -> !role.isEmpty())
                .collect(Collectors.toSet());
    }
}
