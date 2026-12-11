package com.example.equipment.workorder.controller;

import com.example.equipment.agent.AgentPendingAction;
import com.example.equipment.agent.AgentPendingActionService;
import com.example.equipment.agent.AgentToolExecutionGuard;
import com.example.equipment.agent.AgentToolSpec;
import com.example.equipment.integration.workorder.dto.WorkOrderResult;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.workorder.service.WorkOrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** 工单查询与待确认操作入口；外部写入只在现有 Agent 确认路径中执行。 */
@RestController
@RequestMapping("/api/work-orders")
@RequiredArgsConstructor
public class WorkOrderController {

    private final WorkOrderService workOrderService;
    private final AgentPendingActionService pendingActionService;
    private final AgentToolExecutionGuard executionGuard;

    @GetMapping
    public Object query(@RequestParam(required = false) String deviceExternalCode,
                        @RequestParam(required = false) String standardStatus) {
        executionGuard.authorize("work_order.query");
        Map<String, Object> args = new LinkedHashMap<>();
        if (deviceExternalCode != null) args.put("deviceExternalCode", deviceExternalCode);
        if (standardStatus != null) args.put("standardStatus", standardStatus);
        return workOrderService.query(args);
    }

    @GetMapping("/{id}")
    public Object detail(@PathVariable String id) {
        executionGuard.authorize("work_order.sync");
        return workOrderService.sync(id);
    }

    @PostMapping("/{id}/sync")
    public Object sync(@PathVariable String id) {
        executionGuard.authorize("work_order.sync");
        return workOrderService.sync(id);
    }

    @PostMapping("/commands/{commandId}/recover")
    public ResponseEntity<?> recover(@PathVariable String commandId) {
        executionGuard.requirePermission(PlatformAccessService.WORK_ORDER_READ);
        Optional<WorkOrderResult> recovered = workOrderService.recover(commandId);
        if (recovered.isPresent()) return ResponseEntity.ok(recovered.get());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(
                "commandId", commandId, "status", "UNKNOWN", "message", "工单结果仍待核查"));
    }

    @PostMapping("/actions/{tool}")
    public Object action(@PathVariable String tool, @RequestBody Map<String, Object> body) {
        if (!tool.startsWith("work_order.")) throw new IllegalArgumentException("未知工单工具：" + tool);
        AgentToolSpec spec = executionGuard.authorize(tool);
        required(body, "sessionId");
        Map<String, Object> args = arguments(body.get("args"));
        if (spec.write()) {
            args.remove("agentActionId");
            args.put("commandId", UUID.randomUUID().toString());
            AgentPendingAction pending = pendingActionService.createPending(
                    String.valueOf(body.get("sessionId")), spec, args);
            return pendingActionService.response(pending);
        }
        return switch (tool) {
            case "work_order.query" -> workOrderService.query(args);
            case "work_order.sync" -> workOrderService.sync(required(args, "externalWorkOrderId"));
            default -> throw new IllegalArgumentException("未知智能体工具：" + tool);
        };
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of(
                "message", error.getMessage() == null ? "请求参数不合法" : error.getMessage()));
    }

    private Map<String, Object> arguments(Object value) {
        if (!(value instanceof Map<?, ?> source)) throw new IllegalArgumentException("args 必须为对象");
        Map<String, Object> args = new LinkedHashMap<>();
        source.forEach((key, argument) -> {
            if (!(key instanceof String name)) throw new IllegalArgumentException("args 字段名必须为字符串");
            args.put(name, argument);
        });
        return args;
    }

    private String required(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalArgumentException(key + " 不能为空");
        }
        return String.valueOf(value);
    }
}
