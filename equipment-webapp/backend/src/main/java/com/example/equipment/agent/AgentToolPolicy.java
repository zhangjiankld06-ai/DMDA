package com.example.equipment.agent;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 智能体工具的确定性安全元数据；未注册工具一律拒绝。 */
public final class AgentToolPolicy {

    private AgentToolPolicy() {
    }

    public static AgentToolSpec of(String name) {
        return switch (name) {
            case "list_packages" -> read(name, "列出最近的压缩包导入包", Map.of());
            case "execute_package" -> write(name, "执行压缩包处理并写入数据池", "PACKAGE_EXECUTE",
                    "SERVER_PENDING_ACTION", Map.of("packageId", type("integer")));
            case "list_batches" -> read(name, "列出最近导入批次", Map.of());
            case "validate_batch" -> write(name, "执行批次规则校验并保存问题明细", "BATCH_VALIDATE",
                    "SERVER_PENDING_ACTION", Map.of("batchId", type("integer")));
            case "list_issues" -> read(name, "查看批次问题明细", Map.of(
                    "batchId", type("integer"), "severity", type("string"), "limit", type("integer")));
            case "generate_report" -> write(name, "生成并保存批次 Excel 校验报告", "REPORT_GENERATE",
                    "SERVER_PENDING_ACTION", Map.of("batchId", type("integer")));
            case "fix_row" -> write(name, "修正并保存数据池行字段", "ROW_FIX", "SERVER_PENDING_ACTION", Map.of(
                    "batchId", type("integer"), "rowNo", type("integer"),
                    "field", type("string"), "value", type("string")));
            case "promote_batch" -> write(name, "将批次数据正式写入台账", "BATCH_PROMOTE",
                    "SERVER_PENDING_ACTION", Map.of("batchId", type("integer")));
            case "query_equipments" -> read(name, "按条件查询设备主数据", Map.of(
                    "keyword", type("string"), "specialty", type("string"),
                    "status", type("string"), "grade", type("string")));
            case "get_stats" -> read(name, "获取设备主数据总览统计", Map.of());
            case "search_knowledge" -> scopedRead(name, "检索当前用户设备范围内已发布知识与引用", Map.of(
                    "equipmentId", type("integer"), "query", type("string"), "limit", type("integer")));
            case "get_analysis" -> scopedRead(name, "读取当前用户设备范围内的异常分析、证据与建议状态", Map.of(
                    "anomalyId", type("integer")));
            case "create_business_draft" -> spec(name, "生成平台内部业务草稿", true,
                    com.example.equipment.platform.access.PlatformAccessService.KNOWLEDGE_REVIEW,
                    "EXPLICIT_CONFIRM", Map.of("adviceId", type("integer")));
            case "list_dict_values" -> read(name, "查询模板字段字典允许值", Map.of(
                    "templateCode", type("string"), "fieldName", type("string")));
            case "list_rules" -> read(name, "查看模板规则包摘要", Map.of(
                    "templateCode", type("string")));
            case "propose_template_patch" -> write(name, "暂存服务端模板修改方案供后续确认",
                    "TEMPLATE_PROPOSE", "SERVER_PROPOSAL", Map.of("changes", Map.of(
                            "type", "array", "items", Map.of("type", "object"))));
            case "work_order.query" -> workOrder(name, "查询当前用户设备范围内的工单", false,
                    "WORK_ORDER_READ", Map.of(
                            "deviceExternalCode", type("string"),
                            "standardStatus", Map.of("type", "string", "enum", java.util.Arrays.asList(
                                    "CREATED", "ACCEPTED", "IN_PROGRESS", "COMPLETED", "CLOSED"))), List.of());
            case "work_order.sync" -> workOrder(name, "从设备完整性平台同步指定工单", false,
                    "WORK_ORDER_READ", Map.of("externalWorkOrderId", type("string")),
                    List.of("externalWorkOrderId"));
            case "work_order.create" -> workOrder(name, "创建工单，需用户确认", true,
                    "WORK_ORDER_CREATE", Map.of(
                            "deviceExternalCode", type("string"), "title", type("string"),
                            "description", type("string"), "workType", type("string"),
                            "professional", type("string"), "plannedStart", type("string"),
                            "plannedEnd", type("string"), "attachments", Map.of(
                                    "type", "array", "items", type("string"))),
                    List.of("deviceExternalCode", "title", "description", "workType", "professional",
                            "plannedStart", "plannedEnd"));
            case "work_order.accept" -> workOrder(name, "接收工单，需用户确认", true,
                    "WORK_ORDER_ACCEPT", transitionProperties("accept"), transitionRequired());
            case "work_order.progress" -> workOrder(name, "反馈工单执行进度，需用户确认", true,
                    "WORK_ORDER_PROGRESS", transitionProperties("progress"), transitionRequired());
            case "work_order.complete" -> workOrder(name, "完成工单，需用户确认", true,
                    "WORK_ORDER_COMPLETE", transitionProperties("complete"), transitionRequired());
            case "work_order.close" -> workOrder(name, "关闭工单，需平台管理员和用户当次确认", true,
                    "WORK_ORDER_CLOSE", transitionProperties("close"), transitionRequired());
            default -> throw new IllegalArgumentException("未知智能体工具：" + name);
        };
    }

    private static AgentToolSpec read(String name, String purpose, Map<String, Object> properties) {
        return spec(name, purpose, false, "READ_ALL", "NONE", properties);
    }

    private static AgentToolSpec scopedRead(String name, String purpose, Map<String, Object> properties) {
        return spec(name, purpose, false,
                com.example.equipment.platform.access.PlatformAccessService.EQUIPMENT_READ, "NONE", properties);
    }

    private static AgentToolSpec write(String name, String purpose, String permission,
                                       String confirmation, Map<String, Object> properties) {
        return spec(name, purpose, true, permission, confirmation, properties);
    }

    private static AgentToolSpec spec(String name, String purpose, boolean write, String permission,
                                      String confirmation, Map<String, Object> properties) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("type", "object");
        input.put("properties", properties);
        input.put("required", List.copyOf(properties.keySet()));
        return new AgentToolSpec(name, write, permission, confirmation, purpose, Map.copyOf(input),
                write ? "SUCCESS_AND_FAILURE" : "READ_ONLY");
    }

    private static AgentToolSpec workOrder(String name, String purpose, boolean write, String permission,
                                           Map<String, Object> properties, List<String> required) {
        return new AgentToolSpec(name, write, permission, write ? "SERVER_PENDING_ACTION" : "NONE", purpose,
                strictObject(properties, required), write ? "SUCCESS_AND_FAILURE" : "READ_ONLY");
    }

    private static Map<String, Object> transitionProperties(String action) {
        return Map.of(
                "externalWorkOrderId", type("string"),
                "expectedRemoteStatus", type("string"),
                "parameters", strictObject(switch (action) {
                    case "accept" -> Map.of("assignee", type("string"), "comment", type("string"));
                    case "progress" -> Map.of(
                            "feedback", type("string"),
                            "progressPercent", Map.of("type", "number", "minimum", 0, "maximum", 100),
                            "hours", Map.of("type", "number", "minimum", 0));
                    case "complete" -> Map.of(
                            "result", type("string"), "actualFinish", type("string"),
                            "acceptanceComment", type("string"));
                    case "close" -> Map.of("closeComment", type("string"));
                    default -> throw new IllegalArgumentException("未知工单流转动作：" + action);
                }, List.of()));
    }

    private static List<String> transitionRequired() {
        return List.of("externalWorkOrderId", "expectedRemoteStatus", "parameters");
    }

    private static Map<String, Object> strictObject(Map<String, Object> properties, List<String> required) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("type", "object");
        input.put("properties", properties);
        input.put("required", required);
        input.put("additionalProperties", false);
        return input;
    }

    private static Map<String, Object> type(String type) {
        return Map.of("type", type);
    }
}
