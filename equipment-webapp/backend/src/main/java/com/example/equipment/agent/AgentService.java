package com.example.equipment.agent;

import com.example.equipment.entity.Equipment;
import com.example.equipment.analysis.service.AnomalyAnalysisService;
import com.example.equipment.knowledge.service.KnowledgeSearchService;
import com.example.equipment.ledger.entity.*;
import com.example.equipment.ledger.repository.AgentMessageRepository;
import com.example.equipment.ledger.repository.AgentSessionRepository;
import com.example.equipment.ledger.service.LedgerService;
import com.example.equipment.platform.audit.PlatformAuditService;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.repository.EquipmentRepository;
import com.example.equipment.workorder.model.WorkOrderCommandType;
import com.example.equipment.workorder.service.WorkOrderService;
import com.example.equipment.service.EquipmentService;
import com.example.equipment.service.StatsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;

/**
 * 智能体内核：手写 Agent Loop
 *
 * 循环：发消息+工具清单 → 模型返回 tool_calls → 本地执行工具 → 结果回填 → 再发
 * 直到模型返回普通文本（或达到轮次上限）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentService {

    private final DeepSeekClient llm;
    private final LedgerService ledgerService;
    private final EquipmentService equipmentService;
    private final StatsService statsService;
    private final EquipmentRepository equipmentRepository;
    private final AgentSessionRepository sessionRepo;
    private final AgentMessageRepository messageRepo;
    private final com.example.equipment.packageimport.service.PackageService packageService;
    private final AgentTemplateProposalService templateProposalService;
    private final AgentToolExecutionGuard executionGuard;
    private final AgentPendingActionService pendingActionService;
    private final KnowledgeSearchService knowledgeSearchService;
    private final AnomalyAnalysisService analysisService;
    private final PlatformAuditService auditService;
    private final WorkOrderService workOrderService;
    private final ObjectMapper mapper = new ObjectMapper();

    @Value("${agent.llm.max-rounds:6}")
    private int maxRounds;

    /** 工具定义：名称 → (schema, 执行函数) */
    private record ToolDef(Map<String, Object> schema, Function<Map<String, Object>, String> fn) {}
    private record ToolExecution(String message, AgentPendingAction pendingAction) {}

    private Map<String, ToolDef> tools;

    // ==================== 入口 ====================

    public Map<String, Object> chat(String sessionId, String userMessage) {
        return chat(sessionId, userMessage, null);
    }

    public Map<String, Object> chat(String sessionId, String userMessage, String currentTemplateCode) {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("sessionId", sessionId);
        AgentSession session = getOrCreateSession(sessionId);
        if (currentTemplateCode != null) {
            templateProposalService.bindTemplate(sessionId, currentTemplateCode);
            session = getOrCreateSession(sessionId);
        }
        saveMessage(sessionId, "user", userMessage, null);

        // 确认动作由后端确定性处理，不让模型决定何时真正写入。
        if (isTemplateConfirmation(userMessage)) {
            try {
                Map<String, Object> applied = confirmTemplateProposal(sessionId, session.getPendingProposalId());
                res.put("reply", "已完成当前模板修改，并保存了修改前后差异。历史数据未改动，也不会自动重新校验或入库。");
                res.put("templateChange", applied);
            } catch (Exception e) {
                res.put("reply", "未能确认模板修改：" + e.getMessage());
            }
            session = getOrCreateSession(sessionId);
            saveMessage(sessionId, "assistant", String.valueOf(res.get("reply")), null);
            fillContext(res, session);
            return res;
        }

        // 未配置密钥：优雅降级（前端仍可看到界面与能力说明）
        if (!llm.configured()) {
            res.put("reply", "我还没接通大模型。请在 backend/src/main/resources/agent-llm.properties 里填写 "
                    + "agent.llm.api-key（你的 DeepSeek 密钥）、把 agent.llm.enabled 改成 true，重启后端后我就能开始工作。\n\n"
                    + "接通后我可以帮你做这些事：\n"
                    + "• 查设备数据（「在用高危泵有多少台」）\n"
                    + "• 校验台账批次（「校验最新批次」）\n"
                    + "• 生成/下载校验报告\n"
                    + "• 修正数据池里的具体字段（「第 15 行位号改成 P-102/A」）\n"
                    + "• 确认入库并留痕（「确认入库」）");
            res.put("toolCalls", Collections.emptyList());
            fillContext(res, session);
            return res;
        }

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", systemPrompt(session)));
        for (AgentMessage m : history(sessionId)) {
            if ("user".equals(m.getRole()) || "assistant".equals(m.getRole())) {
                Map<String, Object> msg = new LinkedHashMap<>();
                msg.put("role", m.getRole());
                msg.put("content", m.getContent() == null ? "" : m.getContent());
                messages.add(msg);
            }
        }

        List<Map<String, Object>> toolDefs = toolSchemas();
        List<Map<String, Object>> traces = new ArrayList<>();
        String reply = null;

        try {
            for (int round = 0; round < maxRounds; round++) {
                Map<String, Object> resp = llm.chat(messages, toolDefs);
                Map<String, Object> choice = firstChoice(resp);
                Map<String, Object> msg = asMap(choice.get("message"));
                List<Map<String, Object>> toolCalls = asList(msg.get("tool_calls"));

                if (toolCalls != null && !toolCalls.isEmpty()) {
                    // 回填 assistant 的工具调用消息
                    Map<String, Object> assistantMsg = new LinkedHashMap<>();
                    assistantMsg.put("role", "assistant");
                    assistantMsg.put("content", msg.get("content"));
                    assistantMsg.put("tool_calls", toolCalls);
                    messages.add(assistantMsg);

                    for (Map<String, Object> tc : toolCalls) {
                        Map<String, Object> fn = asMap(tc.get("function"));
                        String name = String.valueOf(fn.get("name"));
                        String argsJson = fn.get("arguments") == null ? "{}" : String.valueOf(fn.get("arguments"));
                        Map<String, Object> args = parseArgs(argsJson);
                        // 模型没给批次号/模板号时，自动补上会话上下文。
                        if (args.get("batchId") == null && session.getCurrentBatchId() != null) {
                            args.put("batchId", session.getCurrentBatchId());
                        }
                        if (args.get("templateCode") == null && session.getCurrentTemplateCode() != null) {
                            args.put("templateCode", session.getCurrentTemplateCode());
                        }
                        ToolExecution execution = execute(name, args, session);
                        String result = execution.message();

                        Map<String, Object> trace = new LinkedHashMap<>();
                        trace.put("name", name);
                        trace.put("args", args);
                        trace.put("result", result.length() > 800 ? result.substring(0, 800) + "…" : result);
                        traces.add(trace);

                        Map<String, Object> toolMsg = new LinkedHashMap<>();
                        toolMsg.put("role", "tool");
                        toolMsg.put("tool_call_id", tc.get("id"));
                        toolMsg.put("content", result);
                        messages.add(toolMsg);
                        if (execution.pendingAction() != null) {
                            String pendingReply = "写操作已暂存，请在有效期内通过待确认操作入口确认。";
                            saveMessage(sessionId, "assistant", pendingReply, toJson(traces));
                            res.put("reply", pendingReply);
                            res.put("toolCalls", traces);
                            res.put("pendingAction", pendingActionService.response(execution.pendingAction()));
                            session = getOrCreateSession(sessionId);
                            fillContext(res, session);
                            return res;
                        }
                    }
                    continue;
                }

                reply = msg.get("content") == null ? "（模型未返回内容）" : String.valueOf(msg.get("content"));
                break;
            }
        } catch (Exception e) {
            log.warn("智能体调用失败", e);
            reply = "调用大模型失败：" + e.getMessage() + "\n请检查网络（公司代理/家庭网络）与 API Key 配置。";
        }

        if (reply == null) {
            reply = "这个问题我处理了 " + maxRounds + " 轮还没得出结论，可以换个问法，或直接告诉我批次号。";
        }

        saveMessage(sessionId, "assistant", reply, toJson(traces));
        res.put("reply", reply);
        res.put("toolCalls", traces);
        session = getOrCreateSession(sessionId);
        fillContext(res, session);
        return res;
    }

    // ==================== 工具注册 ====================

    private Map<String, ToolDef> tools() {
        if (tools != null) return tools;
        Map<String, ToolDef> t = new LinkedHashMap<>();

        t.put("list_packages", tool("列出最近的压缩包导入包（含文件数、已知/未知Excel、附件数、状态）",
                props(Map.of()),
                args -> {
                    List<Map<String, Object>> ps = packageService.list();
                    if (ps.isEmpty()) return "还没有导入过压缩包。请到「资料上传 → 压缩包导入」上传 .zip。";
                    return toJson(ps);
                }));

        t.put("execute_package", tool("执行压缩包处理：把已识别模板的 Excel 入数据池（写操作，需用户确认）",
                props(Map.of("packageId", Map.of("type", "integer", "description", "导入包ID"))),
                args -> {
                    Long id = Long.parseLong(String.valueOf(args.get("packageId")));
                    try {
                        return toJson(packageService.execute(id, false));
                    } catch (Exception e) {
                        return "执行失败：" + e.getMessage();
                    }
                }));

        t.put("list_batches", tool("列出最近导入批次（含批次号、文件名、行数、问题数、状态）",
                props(Map.of()),
                args -> {
                    List<ImportBatch> bs = ledgerService.batches();
                    if (bs.isEmpty()) return "当前没有任何批次。请先在「资料上传」页上传 Excel。";
                    Map<String, String> statusCn = Map.of(
                            "parsed", "已解析", "validated", "已校验",
                            "confirmed", "已确认", "imported", "已入库");
                    List<Map<String, Object>> out = new ArrayList<>();
                    for (ImportBatch b : bs) {
                        out.add(Map.of("batchId", b.getId(), "batchNo", b.getBatchNo(),
                                "fileName", String.valueOf(b.getFileName()),
                                "templateCode", String.valueOf(b.getTemplateCode()),
                                "totalRows", b.getTotalRows() == null ? 0 : b.getTotalRows(),
                                "problemCount", b.getProblemCount() == null ? 0 : b.getProblemCount(),
                                "status", statusCn.getOrDefault(String.valueOf(b.getStatus()), String.valueOf(b.getStatus()))));
                    }
                    return toJson(out);
                }));

        t.put("validate_batch", tool("对指定批次执行规则校验，返回问题统计",
                props(Map.of("batchId", Map.of("type", "integer", "description", "批次ID；不传则用当前批次"))),
                args -> {
                    Long id = batchId(args);
                    try {
                        return toJson(ledgerService.validate(id));
                    } catch (Exception e) {
                        return "校验失败：" + e.getMessage();
                    }
                }));

        t.put("list_issues", tool("查看某批次的问题明细",
                props(Map.of(
                        "batchId", Map.of("type", "integer", "description", "批次ID；不传则用当前批次"),
                        "severity", Map.of("type", "string", "description", "严重/一般/改进建议；不传为全部"),
                        "limit", Map.of("type", "integer", "description", "返回条数，默认20"))),
                args -> {
                    Long id = batchId(args);
                    String sev = str(args.get("severity"));
                    int limit = args.get("limit") == null ? 20 : Integer.parseInt(String.valueOf(args.get("limit")));
                    List<StagingIssue> all = ledgerService.allIssues(id);
                    List<StagingIssue> filtered = new ArrayList<>();
                    for (StagingIssue i : all) {
                        if (sev == null || sev.isBlank() || sev.equals(i.getSeverity())) filtered.add(i);
                    }
                    List<Map<String, Object>> out = new ArrayList<>();
                    for (int k = 0; k < Math.min(limit, filtered.size()); k++) {
                        StagingIssue i = filtered.get(k);
                        out.add(Map.of("rowNo", i.getRowNo(), "field", String.valueOf(i.getFieldName()),
                                "severity", String.valueOf(i.getSeverity()),
                                "message", String.valueOf(i.getMessage()),
                                "value", String.valueOf(i.getCurrentValue())));
                    }
                    return toJson(Map.of("total", filtered.size(), "returned", out.size(), "issues", out));
                }));

        t.put("generate_report", tool("为批次生成 Excel 校验报告并返回下载地址",
                props(Map.of("batchId", Map.of("type", "integer", "description", "批次ID；不传则用当前批次"))),
                args -> {
                    Long id = batchId(args);
                    try {
                        String path = ledgerService.generateReport(id);
                        return toJson(Map.of("reportPath", path,
                                "downloadUrl", "/api/ledger/batches/" + id + "/report/download"));
                    } catch (Exception e) {
                        return "生成报告失败：" + e.getMessage();
                    }
                }));

        t.put("fix_row", tool("修正数据池中某一行的某个字段（会立即保存，需重新校验才生效）",
                props(Map.of(
                        "batchId", Map.of("type", "integer", "description", "批次ID；不传则用当前批次"),
                        "rowNo", Map.of("type", "integer", "description", "Excel 行号"),
                        "field", Map.of("type", "string", "description", "字段中文名，如「设备位号」"),
                        "value", Map.of("type", "string", "description", "新值"))),
                args -> {
                    Long id = batchId(args);
                    int rowNo = Integer.parseInt(String.valueOf(args.get("rowNo")));
                    try {
                        return toJson(ledgerService.fix(id, rowNo, str(args.get("field")), str(args.get("value"))));
                    } catch (Exception e) {
                        return "修正失败：" + e.getMessage();
                    }
                }));

        t.put("promote_batch", tool("把批次数据正式入库（设备主数据写 equipment 主表，其他台账写各自专表 tpl_xxx）。写操作！必须用户明确确认后才能调用",
                props(Map.of("batchId", Map.of("type", "integer", "description", "批次ID；不传则用当前批次"))),
                args -> {
                    Long id = batchId(args);
                    try {
                        return toJson(ledgerService.promote(id));
                    } catch (Exception e) {
                        return "入库失败：" + e.getMessage();
                    }
                }));

        t.put("query_equipments", tool("按条件查询设备主数据（最多返回 20 条样本 + 总数）",
                props(Map.of(
                        "keyword", Map.of("type", "string", "description", "名称/位号/编码关键字"),
                        "specialty", Map.of("type", "string", "description", "专业：动设备/静设备/电气设备/仪表设备/其他"),
                        "status", Map.of("type", "string", "description", "状态：在用/停用/闲置/待报废/备用"),
                        "grade", Map.of("type", "string", "description", "等级：A/B/C"))),
                args -> {
                    var page = equipmentService.search(str(args.get("keyword")), str(args.get("specialty")),
                            str(args.get("status")), str(args.get("grade")), null, null, 1, 20);
                    List<Map<String, Object>> sample = new ArrayList<>();
                    int n = 0;
                    for (Equipment e : page.getContent()) {
                        if (n++ >= 20) break;
                        sample.add(Map.of("设备编码", String.valueOf(e.getEquipmentCode()),
                                "设备名称", String.valueOf(e.getEquipmentName()),
                                "专业", String.valueOf(e.getSpecialty()),
                                "位号", String.valueOf(e.getTagNumber()),
                                "等级", String.valueOf(e.getGrade()),
                                "状态", String.valueOf(e.getStatus())));
                    }
                    return toJson(Map.of("total", page.getTotalElements(), "sample", sample));
                }));

        t.put("get_stats", tool("获取设备主数据总览统计（总数/特种设备/高危泵/专业分布/状态分布）",
                props(Map.of()),
                args -> toJson(statsService.getStats())));

        t.put("search_knowledge", tool("检索当前用户设备范围内已发布知识、历史案例与原文引用（只读）",
                props(Map.of(
                        "equipmentId", Map.of("type", "integer", "description", "设备ID"),
                        "query", Map.of("type", "string", "description", "异常现象或检索关键词"),
                        "limit", Map.of("type", "integer", "description", "最多返回条数，建议5，最大20"))),
                args -> {
                    Long equipmentId = Long.parseLong(String.valueOf(args.get("equipmentId")));
                    String query = str(args.get("query"));
                    int limit = args.get("limit") == null ? 5 : Integer.parseInt(String.valueOf(args.get("limit")));
                    limit = Math.max(1, Math.min(20, limit));
                    return toJson(knowledgeSearchService.search(equipmentId, query, limit));
                }));

        t.put("get_analysis", tool("读取异常事件的分析状态、证据、案例、建议版本与审核状态（只读）",
                props(Map.of("anomalyId", Map.of("type", "integer", "description", "异常事件ID"))),
                args -> toJson(analysisService.get(Long.parseLong(String.valueOf(args.get("anomalyId")))))));

        t.put("list_dict_values", tool("查询某模板某字段的完整字典允许值（规则包严格匹配口径）",
                props(Map.of(
                        "templateCode", Map.of("type", "string", "description", "模板编码，如 SBZSJ-02"),
                        "fieldName", Map.of("type", "string", "description", "字段名，如 设备状态"))),
                args -> {
                    String code = str(args.get("templateCode"));
                    String field = str(args.get("fieldName"));
                    if (code == null || code.isBlank() || field == null || field.isBlank()) {
                        return "请提供 templateCode 与 fieldName";
                    }
                    Map<String, Object> d = ledgerService.dicts(code, field);
                    Object values = d.get("values");
                    if (values == null) return "字段「" + field + "」没有字典值配置";
                    return toJson(Map.of("templateCode", code, "field", field, "values", values));
                }));

        t.put("list_rules", tool("查看某模板的规则包摘要（字段数/字典数/关联数/条件数/特殊规则）",
                props(Map.of("templateCode", Map.of("type", "string", "description", "模板编码，如 SBZSJ-02"))),
                args -> {
                    String code = str(args.get("templateCode"));
                    if (code == null || code.isBlank()) {
                        List<Map<String, Object>> tpls = ledgerService.templates();
                        List<Map<String, Object>> out = new ArrayList<>();
                        for (int i = 0; i < Math.min(20, tpls.size()); i++) out.add(tpls.get(i));
                        return toJson(Map.of("total", tpls.size(), "templates", out));
                    }
                    Map<String, Object> pack = ledgerService.rulePack(code);
                    @SuppressWarnings("unchecked")
                    List<Object> fields = (List<Object>) pack.get("fields");
                    @SuppressWarnings("unchecked")
                    List<Object> rels = (List<Object>) pack.get("relations");
                    @SuppressWarnings("unchecked")
                    List<Object> conds = (List<Object>) pack.get("conditions");
                    @SuppressWarnings("unchecked")
                    List<Object> specs = (List<Object>) pack.get("specials");
                    List<Map<String, Object>> required = new ArrayList<>();
                    for (Object o : fields) {
                        Map<String, Object> f = (Map<String, Object>) o;
                        if (Boolean.TRUE.equals(f.get("required"))) {
                            required.add(Map.of("field", String.valueOf(f.get("nameNorm")),
                                    "type", String.valueOf(f.get("dataType")),
                                    "dictValues", f.get("dictValues") == null ? 0 : f.get("dictValues")));
                        }
                    }
                    return toJson(Map.of(
                            "templateCode", code,
                            "fieldCount", fields.size(),
                            "dictTotal", pack.get("dictTotal") == null ? 0 : pack.get("dictTotal"),
                            "relationCount", rels.size(),
                            "conditionCount", conds.size(),
                            "specialCount", specs.size(),
                            "requiredFields", required));
                }));

        t.put("propose_template_patch", tool(
                "为当前模板准备字段与校验配置修改方案。只生成前后差异供用户确认，绝不直接修改模板。"
                        + "changes 每项支持 template、field、dict_add、dict_delete、rule_enabled；"
                        + "字段用 fieldId 定位，模板编码和字段名不可改。",
                props(Map.of("changes", Map.of(
                        "type", "array",
                        "description", "修改操作数组；field 可改 dataType/required/maxLength/regex/ruleDescription/fieldDescription",
                        "items", Map.of("type", "object")))),
                args -> "模板修改方案必须由会话上下文创建"));

        t.put("work_order.query", workOrderTool("work_order.query", "查询当前用户设备范围内的工单",
                args -> toJson(workOrderService.query(args))));
        t.put("work_order.sync", workOrderTool("work_order.sync", "从设备完整性平台同步指定工单",
                args -> toJson(workOrderService.sync(str(args.get("externalWorkOrderId"))))));
        t.put("work_order.create", workOrderTool("work_order.create", "创建工单，需用户确认",
                args -> toJson(workOrderService.create(args))));
        t.put("work_order.accept", workOrderTool("work_order.accept", "接收工单，需用户确认",
                args -> toJson(workOrderService.transition(WorkOrderCommandType.ACCEPT, args))));
        t.put("work_order.progress", workOrderTool("work_order.progress", "反馈工单执行进度，需用户确认",
                args -> toJson(workOrderService.transition(WorkOrderCommandType.PROGRESS, args))));
        t.put("work_order.complete", workOrderTool("work_order.complete", "完成工单，需用户确认",
                args -> toJson(workOrderService.transition(WorkOrderCommandType.COMPLETE, args))));
        t.put("work_order.close", workOrderTool("work_order.close", "关闭工单，需平台管理员和用户当次确认",
                args -> toJson(workOrderService.transition(WorkOrderCommandType.CLOSE, args))));

        tools = t;
        return tools;
    }

    private ToolDef workOrderTool(String name, String desc, Function<Map<String, Object>, String> fn) {
        return tool(desc, AgentToolPolicy.of(name).inputSchema(), fn);
    }

    private ToolDef tool(String desc, Map<String, Object> params, Function<Map<String, Object>, String> fn) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "function");
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("name", null); // 由调用方填
        f.put("description", desc);
        f.put("parameters", params);
        schema.put("function", f);
        return new ToolDef(schema, fn);
    }

    private Map<String, Object> props(Map<String, Object> props) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("type", "object");
        p.put("properties", props);
        p.put("required", new ArrayList<>(props.keySet()));
        return p;
    }

    private List<Map<String, Object>> toolSchemas() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, ToolDef> e : tools().entrySet()) {
            Map<String, Object> schema = new LinkedHashMap<>(e.getValue().schema());
            @SuppressWarnings("unchecked")
            Map<String, Object> fn = new LinkedHashMap<>((Map<String, Object>) schema.get("function"));
            fn.put("name", e.getKey());
            schema.put("function", fn);
            list.add(schema);
        }
        return list;
    }

    private ToolExecution execute(String name, Map<String, Object> args, AgentSession session) {
        try {
            AgentToolSpec spec = executionGuard.authorize(name);
            ToolDef def = tools().get(name);
            if (def == null) throw new IllegalArgumentException("未知智能体工具：" + name);
            if (spec.write() && !"SERVER_PROPOSAL".equals(spec.confirmationPolicy())) {
                if (name.startsWith("work_order.")) {
                    args.remove("agentActionId");
                    args.put("commandId", UUID.randomUUID().toString());
                }
                AgentPendingAction pending = pendingActionService.createPending(session.getSessionId(), spec, args);
                return new ToolExecution("写操作已暂存，等待确认：" + pending.getId(), pending);
            }
            String result;
            if ("propose_template_patch".equals(name)) {
                List<Map<String, Object>> changes = asList(args.get("changes"));
                if (changes == null) throw new IllegalArgumentException("changes 必须是修改操作数组");
                result = toJson(proposeTemplatePatch(session.getSessionId(),
                        str(args.get("templateCode")), changes));
            } else {
                result = def.fn().apply(args);
            }
            // 若工具涉及批次，更新会话上下文
            if (args.get("batchId") != null) {
                try {
                    Long batchId = Long.parseLong(String.valueOf(args.get("batchId")));
                    templateProposalService.updateBatchContext(session.getSessionId(), batchId);
                } catch (Exception ignored) {
                }
            }
            return new ToolExecution(result, null);
        } catch (Exception e) {
            auditService.auditFailure("agent", name + ".reject", "agent_tool", null,
                    null, args, e.getMessage());
            return new ToolExecution("工具执行失败：" + e.getMessage(), null);
        }
    }

    public Map<String, Object> confirmPendingAction(String sessionId, String actionId) {
        AgentPendingAction action;
        try {
            PlatformUser user = executionGuard.requireAuthenticated();
            action = pendingActionService.claim(sessionId, actionId, user.userId());
        } catch (Exception e) {
            auditService.auditFailure("agent", "pending_action.confirm", "pending_action", actionId,
                    null, null, e.getMessage());
            throw e;
        }

        String result;
        try {
            Map<String, Object> args = pendingActionService.readArgs(action);
            if (action.getToolName().startsWith("work_order.")) {
                args.put("agentActionId", action.getId());
            }
            auditService.audit("agent", action.getToolName() + ".confirm", "pending_action", actionId,
                    Map.of("status", "PENDING"), Map.of("status", "EXECUTING"), "CONFIRMED", null);
            ToolDef def = tools().get(action.getToolName());
            if (def == null) throw new IllegalStateException("待确认工具已不可用：" + action.getToolName());
            result = def.fn().apply(args);
        } catch (Exception e) {
            pendingActionService.completeFailure(actionId);
            String failure = "工具执行失败：" + e.getMessage();
            auditService.auditFailure("agent", action.getToolName() + ".execute", "pending_action",
                    actionId, null, null, failure);
            return Map.of("actionId", actionId, "tool", action.getToolName(),
                    "status", "FAILURE", "result", failure);
        }

        if (isToolFailure(result)) {
            String failure = result == null ? "工具执行失败：空结果" : result;
            pendingActionService.completeFailure(actionId);
            auditService.auditFailure("agent", action.getToolName() + ".execute", "pending_action",
                    actionId, null, Map.of("result", failure), failure);
            return Map.of("actionId", actionId, "tool", action.getToolName(),
                    "status", "FAILURE", "result", failure);
        }
        pendingActionService.completeSuccess(actionId);
        auditService.audit("agent", action.getToolName() + ".execute", "pending_action", actionId,
                null, Map.of("result", result), "SUCCESS", null);
        return Map.of("actionId", actionId, "tool", action.getToolName(),
                "status", "SUCCESS", "result", result);
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public Map<String, Object> cancelPendingAction(String sessionId, String actionId) {
        try {
            PlatformUser user = executionGuard.requireAuthenticated();
            AgentPendingAction action = pendingActionService.cancel(sessionId, actionId, user.userId());
            return Map.of("actionId", actionId, "status", action.getStatus());
        } catch (Exception e) {
            auditService.auditFailure("agent", "pending_action.cancel", "pending_action", actionId,
                    null, null, e.getMessage());
            throw e;
        }
    }

    private boolean isToolFailure(String result) {
        if (result == null) return true;
        return result.startsWith("执行失败：") || result.startsWith("校验失败：")
                || result.startsWith("生成报告失败：") || result.startsWith("修正失败：")
                || result.startsWith("入库失败：") || result.startsWith("工具执行失败：");
    }

    private Long batchId(Map<String, Object> args) {
        Object v = args.get("batchId");
        if (v != null) return Long.parseLong(String.valueOf(v));
        return null;
    }

    // ==================== 会话与提示词 ====================

    private AgentSession getOrCreateSession(String sessionId) {
        return sessionRepo.findBySessionId(sessionId).orElseGet(() -> {
            AgentSession s = new AgentSession();
            s.setSessionId(sessionId);
            s.setCreatedAt(LocalDateTime.now());
            s.setUpdatedAt(LocalDateTime.now());
            return sessionRepo.save(s);
        });
    }

    /** 切换或清空当前模板时使旧模板的待确认方案立即失效。 */
    public void bindTemplate(String sessionId, String templateCode) {
        templateProposalService.bindTemplate(sessionId, templateCode);
    }

    public void updateBatchContext(String sessionId, Long batchId) {
        templateProposalService.updateBatchContext(sessionId, batchId);
    }

    /** 只暂存服务端校验过的方案和原始操作，不执行模板写入。 */
    public Map<String, Object> proposeTemplatePatch(
            String sessionId, String templateCode, List<Map<String, Object>> changes) {
        executionGuard.requirePermission(AgentToolPolicy.of("propose_template_patch").permission());
        Map<String, Object> proposal = templateProposalService.proposeTemplatePatch(sessionId, templateCode, changes);
        auditService.audit("agent", "propose_template_patch.submit", "template_proposal",
                String.valueOf(proposal.get("proposalId")), null, proposal, "PENDING_CONFIRMATION", null);
        return proposal;
    }

    /** 确认时从服务端会话取操作正文，忽略前端可能伪造的差异内容。 */
    public Map<String, Object> confirmTemplateProposal(String sessionId, String proposalId) {
        executionGuard.requirePermission(com.example.equipment.platform.access.PlatformAccessService.TEMPLATE_APPLY);
        try {
            Map<String, Object> applied = templateProposalService.confirmTemplateProposal(sessionId, proposalId);
            auditService.audit("agent", "propose_template_patch.confirm", "template_proposal", proposalId,
                    null, null, "CONFIRMED", null);
            auditService.audit("agent", "propose_template_patch.execute", "template_proposal", proposalId,
                    null, applied, "SUCCESS", null);
            return applied;
        } catch (Exception e) {
            auditService.auditFailure("agent", "propose_template_patch.execute", "template_proposal",
                    proposalId, null, null, e.getMessage());
            throw e;
        }
    }

    public Map<String, Object> cancelTemplateProposal(String sessionId, String proposalId) {
        return templateProposalService.cancelTemplateProposal(sessionId, proposalId);
    }

    /** 新会话创建前作废旧会话的模板方案和通用待执行操作。 */
    @Transactional
    public String newSession(String previousSessionId) {
        PlatformUser user = executionGuard.requireAuthenticated();
        pendingActionService.cancelAllForSession(previousSessionId, user.userId());
        return templateProposalService.newSession(previousSessionId);
    }

    private Map<String, Object> pendingProposalWrapper(AgentSession session) {
        if (session.getPendingProposalJson() == null || session.getPendingProposalJson().isBlank()) {
            throw new IllegalStateException("当前没有待确认的模板修改方案");
        }
        Map<String, Object> stored = parseArgs(session.getPendingProposalJson());
        if (stored.isEmpty()) throw new IllegalStateException("待确认方案无法读取，请重新生成");
        return stored;
    }

    private Map<String, Object> pendingProposal(AgentSession session) {
        if (session.getPendingProposalJson() == null || session.getPendingProposalJson().isBlank()) return null;
        return asMap(pendingProposalWrapper(session).get("proposal"));
    }

    private boolean isTemplateConfirmation(String message) {
        if (message == null) return false;
        String text = message.trim().replaceAll("[。！!\\s]+$", "");
        return Set.of("确认修改", "确认模板修改").contains(text);
    }

    private void fillContext(Map<String, Object> response, AgentSession session) {
        response.put("currentBatchId", session.getCurrentBatchId());
        response.put("currentTemplateCode", session.getCurrentTemplateCode());
        response.put("pendingProposal", pendingProposal(session));
    }

    private List<AgentMessage> history(String sessionId) {
        List<AgentMessage> all = messageRepo.findBySessionIdOrderByIdAsc(sessionId);
        int from = Math.max(0, all.size() - 20);
        return all.subList(from, all.size());
    }

    private void saveMessage(String sessionId, String role, String content, String toolCalls) {
        AgentMessage m = new AgentMessage();
        m.setSessionId(sessionId);
        m.setRole(role);
        m.setContent(content);
        m.setToolCalls(toolCalls);
        m.setCreatedAt(LocalDateTime.now());
        messageRepo.save(m);
    }

    private String systemPrompt(AgentSession session) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是「设备完整性 · 智能台账生成智能体」，服务于大庆炼化设备主数据管理。\n")
                .append("你的能力：查询设备主数据、检索已发布知识与引用、读取异常分析、校验台账批次（49 套模板的真实规则包）、生成校验报告、修正数据池字段、确认入库、查看规则包。\n\n")
                .append("工作准则：\n")
                .append("1. 数据必须来自工具返回结果，严禁编造数字；工具没给的数据就说不知道。\n")
                .append("2. 涉及批次操作时，如果用户没说批次，先调 list_batches 看最近的批次；有明确上下文就直接用。\n")
                .append("3. 业务写工具只会创建待确认操作，不会直接写入；实际执行必须由用户通过服务端确认入口按 actionId 完成，不能用自然语言确认代替。\n")
                .append("4. 所有 49 类模板都能入库：设备主数据（SBZSJ-02）写入 equipment 主表，其余台账写入各自的专表（tpl_模板编码，如 tpl_ggjc_02）。\n")
                .append("5. 校验发现问题时，先给统计（错误/警告/提示各多少），再列出最关键的几条（带行号和具体值）。\n")
                .append("6. 规则包口径很严：字典值严格匹配（如设备状态是「投用」不是「在用」，重量单位是「KG/千克」不是「KG」），字段名带「（元）」「（年）」后缀也要精确匹配。遇到字典报错可以提示用户正确的字典值。\n")
                .append("7. 回答用中文，简洁，必要时用列表或表格；不要输出 JSON 原文。\n")
                .append("8. 修改当前模板时只能调用 propose_template_patch 生成方案。先用 list_rules 获取真实 fieldId，"
                        + "再复述你对用户要求的理解和前后差异，请用户回复「确认修改」。未确认前不得声称已经保存。\n")
                .append("9. 模板编码、字段名不可改，不删除模板或字段；模板保存后不会自动重新校验、入库或修改历史行。\n")
                .append("10. search_knowledge 与 get_analysis 只读。历史案例不是当前诊断；证据不足或降级时必须如实说明，审核和草稿只能在专用页面由用户操作。\n");
        if (session.getCurrentBatchId() != null) {
            sb.append("\n当前会话上下文：正在处理的批次 ID = ").append(session.getCurrentBatchId()).append("。\n");
        }
        if (session.getCurrentTemplateCode() != null) {
            sb.append("当前模板编码 = ").append(session.getCurrentTemplateCode())
                    .append("。只能为此模板准备修改方案，不能改成其他模板。\n");
        } else {
            sb.append("当前尚未绑定模板；用户要求改模板时，请先请其在数据池选择模板。\n");
        }
        return sb.toString();
    }

    // ==================== JSON 小工具 ====================

    @SuppressWarnings("unchecked")
    private Map<String, Object> firstChoice(Map<String, Object> resp) {
        List<Map<String, Object>> choices = (List<Map<String, Object>>) resp.get("choices");
        if (choices == null || choices.isEmpty()) throw new IllegalStateException("大模型未返回 choices");
        return choices.get(0);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> asList(Object o) {
        return o instanceof List ? (List<Map<String, Object>>) o : null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseArgs(String json) {
        try {
            return mapper.readValue(json, Map.class);
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private String toJson(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (Exception e) {
            return String.valueOf(o);
        }
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
