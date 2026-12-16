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
    public static final String ARCHIVE_REVIEW = "ARCHIVE_REVIEW";
    public static final String READ_ALL = "READ_ALL";
    public static final String TEMPLATE_APPLY = "TEMPLATE_APPLY";
    public static final String KNOWLEDGE_WRITE = "KNOWLEDGE_WRITE";
    public static final String KNOWLEDGE_REVIEW = "KNOWLEDGE_REVIEW";
    public static final String WORK_ORDER_READ = "WORK_ORDER_READ";
    public static final String WORK_ORDER_CREATE = "WORK_ORDER_CREATE";
    public static final String WORK_ORDER_ACCEPT = "WORK_ORDER_ACCEPT";
    public static final String WORK_ORDER_PROGRESS = "WORK_ORDER_PROGRESS";
    public static final String WORK_ORDER_COMPLETE = "WORK_ORDER_COMPLETE";
    public static final String WORK_ORDER_CLOSE = "WORK_ORDER_CLOSE";

    private static final Set<String> EXPERT_PERMISSIONS = Set.of(
            EQUIPMENT_READ, ARCHIVE_REVIEW, TEMPLATE_APPLY, KNOWLEDGE_WRITE, KNOWLEDGE_REVIEW,
            WORK_ORDER_READ, WORK_ORDER_CREATE, WORK_ORDER_ACCEPT, WORK_ORDER_PROGRESS, WORK_ORDER_COMPLETE,
            "BATCH_PROMOTE", "PACKAGE_EXECUTE", "ROW_FIX",
            "BATCH_VALIDATE", "REPORT_GENERATE", "TEMPLATE_PROPOSE");
    private static final Set<String> ADMIN_PERMISSIONS = Set.of(
            EQUIPMENT_READ, ARCHIVE_REVIEW, READ_ALL, TEMPLATE_APPLY, KNOWLEDGE_WRITE, KNOWLEDGE_REVIEW,
            WORK_ORDER_READ, WORK_ORDER_CREATE, WORK_ORDER_ACCEPT, WORK_ORDER_PROGRESS, WORK_ORDER_COMPLETE,
            WORK_ORDER_CLOSE,
            "BATCH_PROMOTE", "PACKAGE_EXECUTE", "ROW_FIX",
            "BATCH_VALIDATE", "REPORT_GENERATE", "TEMPLATE_PROPOSE");

    private final PlatformIdentityProvider identityProvider;

    public void requirePermission(String permission) {
        PlatformUser user = requireAuthenticated();
        boolean allowed = user.roles().stream().anyMatch(role ->
                ("EXPERT".equals(role) && EXPERT_PERMISSIONS.contains(permission))
                        || ("PLATFORM_ADMIN".equals(role) && ADMIN_PERMISSIONS.contains(permission)));
        if (!allowed) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限执行操作：" + permission);
        }
    }

    public PlatformUser requireAuthenticated() {
        PlatformUser user = identityProvider.currentUser();
        if (user == null || user.userId() == null || user.userId().isBlank()
                || "anonymous".equalsIgnoreCase(user.userId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限：缺少有效的平台身份");
        }
        return user;
    }

    public void requireEquipmentRead(Long equipmentId) {
        PlatformUser user = requireAuthenticated();
        if (user.hasRole("PLATFORM_ADMIN")) return;
        if (user.hasRole("EXPERT") && equipmentId != null && user.equipmentIds().contains(equipmentId)) {
            return;
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限读取设备：" + equipmentId);
    }
}
