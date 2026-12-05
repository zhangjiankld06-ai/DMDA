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
            @Value("${platform.identity.user-id:local-expert}") String userId,
            @Value("${platform.identity.display-name:本地开发专家（仅开发）}") String displayName,
            @Value("${platform.identity.roles:EXPERT}") String roles) {
        this(userId, displayName, Arrays.stream(roles.split(","))
                .map(String::trim)
                .filter(role -> !role.isEmpty())
                .collect(Collectors.toSet()));
    }

    @Override
    public PlatformUser currentUser() {
        return currentUser;
    }
}
