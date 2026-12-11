package com.example.equipment.workorder.service;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 工单参数与审计的统一敏感键边界。 */
final class WorkOrderAuditSanitizer {

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "url", "uri", "token", "password", "cookie", "authorization", "secret", "apikey", "accesskey");

    private WorkOrderAuditSanitizer() {
    }

    static void rejectSensitiveKeys(Object value) {
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() instanceof String key && isSensitive(key)) {
                    throw new IllegalArgumentException("工单参数禁止包含敏感字段：" + key);
                }
                rejectSensitiveKeys(entry.getValue());
            }
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            iterable.forEach(WorkOrderAuditSanitizer::rejectSensitiveKeys);
            return;
        }
        if (value != null && value.getClass().isArray()) {
            for (int i = 0; i < Array.getLength(value); i++) {
                rejectSensitiveKeys(Array.get(value, i));
            }
        }
    }

    static Object sanitize(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, nested) -> {
                String name = String.valueOf(key);
                result.put(name, isSensitive(name) ? "[REDACTED]" : sanitize(nested));
            });
            return result;
        }
        if (value instanceof Iterable<?> iterable) {
            List<Object> result = new ArrayList<>();
            iterable.forEach(item -> result.add(sanitize(item)));
            return result;
        }
        if (value != null && value.getClass().isArray()) {
            List<Object> result = new ArrayList<>();
            for (int i = 0; i < Array.getLength(value); i++) result.add(sanitize(Array.get(value, i)));
            return result;
        }
        return value;
    }

    static String sanitizeMessage(String message) {
        if (message == null || message.isBlank()) return "未知外部错误";
        if (message.matches("(?is).*(authorization|bearer|token|password|secret|cookie|api[-_]?key|access[-_]?key).*")) {
            return "[REDACTED SENSITIVE MESSAGE]";
        }
        return message.length() <= 4000 ? message : message.substring(0, 4000);
    }

    private static boolean isSensitive(String key) {
        String normalized = key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
        return SENSITIVE_KEYS.stream().anyMatch(normalized::contains);
    }
}
