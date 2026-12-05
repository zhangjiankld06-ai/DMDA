package com.example.equipment.platform.access;

import com.example.equipment.platform.identity.PlatformIdentityProvider;
import com.example.equipment.platform.identity.PlatformUser;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.Set;

/** 将服务端用户角色映射为平台权限，未知角色和匿名身份默认拒绝。 */
@Service
@RequiredArgsConstructor
public class PlatformAccessService {

    public static final String EQUIPMENT_READ = "EQUIPMENT_READ";
    public static final String TEMPLATE_APPLY = "TEMPLATE_APPLY";

    private static final Set<String> EXPERT_PERMISSIONS = Set.of(
            EQUIPMENT_READ, TEMPLATE_APPLY, "BATCH_PROMOTE", "PACKAGE_EXECUTE", "ROW_FIX",
            "BATCH_VALIDATE", "REPORT_GENERATE", "TEMPLATE_PROPOSE");

    private final PlatformIdentityProvider identityProvider;

    public void requirePermission(String permission) {
        PlatformUser user = identityProvider.currentUser();
        if (user == null || user.userId() == null || user.userId().isBlank()
                || "anonymous".equalsIgnoreCase(user.userId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限：缺少有效的平台身份");
        }
        boolean allowed = user.roles().stream().anyMatch(role ->
                "EXPERT".equals(role) && EXPERT_PERMISSIONS.contains(permission));
        if (!allowed) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限执行操作：" + permission);
        }
    }
}
