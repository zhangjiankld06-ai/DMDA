package com.example.equipment.ledger.service;

import com.example.equipment.agent.DeepSeekClient;
import com.example.equipment.ledger.entity.TemplateDraft;
import com.example.equipment.ledger.repository.TemplateDraftRepository;
import com.example.equipment.rulepack.entity.RulePackField;
import com.example.equipment.rulepack.entity.RulePackTemplate;
import com.example.equipment.rulepack.service.RulePackService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

/**
 * 模板草案服务：Excel 表头匹配失败时，让大模型推断模板 + 规则，生成可编辑草案
 *
 * 设计原则：
 *   1. 只在"匹配不上"时触发，不打扰正常链路
 *   2. 大模型只出草案，绝不直接建模板——用户确认后才落库
 *   3. 草案字段与真实字段结构完全同构，采纳时可原样写入 rule_pack_*
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TemplateDraftService {

    private final TemplateDraftRepository draftRepo;
    private final DeepSeekClient llm;
    private final RulePackService rulePackService;
    private final ObjectMapper mapper = new ObjectMapper();

    /** 允许的数据类型 */
    private static final Set<String> TYPES = Set.of(
            "text", "code", "integer", "number", "date", "dictionary");

    private static final Set<String> RULE_TYPES = Set.of(
            "required", "regex", "enum", "range", "unique");

    // ==================== 生成草案 ====================

    /**
     * 根据表头 + 样本行，让大模型推断模板和规则
     *
     * @param headers    原始表头（按列顺序）
     * @param sampleRows 前几行样本（key=表头，value=值）
     * @param fileName   来源文件名
     */
    public Map<String, Object> propose(List<String> headers,
                                       List<Map<String, String>> sampleRows,
                                       String fileName) throws Exception {
        if (!llm.configured()) {
            throw new IllegalStateException(
                    "大模型未配置，无法自动推断模板（请填写 agent-llm.properties，或手动指定模板编码）");
        }
        if (headers == null || headers.isEmpty()) {
            throw new IllegalArgumentException("表头为空，无法推断");
        }

        // 现有模板摘要，帮模型避开重复造轮子
        StringBuilder existing = new StringBuilder();
        for (RulePackTemplate t : rulePackService.templates()) {
            existing.append("- ").append(t.getTemplateCode()).append(" ")
                    .append(t.getTemplateName()).append("（").append(t.getCategory()).append("）\n");
        }

        String prompt = buildPrompt(headers, sampleRows, existing.toString());
        Map<String, Object> userMsg = new LinkedHashMap<>();
        userMsg.put("role", "user");
        userMsg.put("content", prompt);

        Map<String, Object> resp = llm.chat(List.of(userMsg), null, llm.visionModel(), true);
        String answer = firstContent(resp);
        Map<String, Object> parsed = parseJson(answer);

        // 规整成草案
        TemplateDraft d = new TemplateDraft();
        d.setFileName(fileName);
        d.setCode(normalizeDraftCode(str(parsed.get("code"), null)));
        d.setName(str(parsed.get("name"), "未命名台账"));
        d.setCategory(str(parsed.get("category"), "自定义台账"));
        d.setHeadersJson(mapper.writeValueAsString(headers));
        d.setFieldsJson(mapper.writeValueAsString(normalizeFields(parsed.get("fields"), headers)));
        d.setRulesJson(mapper.writeValueAsString(normalizeRules(parsed.get("rules"))));
        d.setRelationsJson(mapper.writeValueAsString(
                parsed.get("relations") == null ? List.of() : parsed.get("relations")));
        d.setReason(truncate(str(parsed.get("reason"), ""), 2000));
        d.setSampleRowsJson(mapper.writeValueAsString(sampleRows));
        d.setTotalRows(sampleRows == null ? 0 : sampleRows.size());
        d.setStatus("pending");
        d.setCreatedAt(LocalDateTime.now());
        d.setUpdatedAt(LocalDateTime.now());
        draftRepo.save(d);

        log.info("模板草案已生成: id={} code={} name={} fields={}",
                d.getId(), d.getCode(), d.getName(), countJson(d.getFieldsJson()));
        return view(d);
    }

    /**
     * 草案编码统一强制 TMP- 前缀。
     *
     * 大模型倾向于自己编一个"像样"的编码（如 SBZSJ-11），会混进标准模板编号序列
     * （GGJC-xx / SBZSJ-xx / SBYX-xx / YWJC-xx），一旦采纳就成了正式模板，
     * 之后很难分辨哪些是系统自带的、哪些是推断出来的。
     * 所以草案阶段一律 TMP- 开头，用户要转正就在规则库里自己改编码。
     */
    private String normalizeDraftCode(String raw) {
        String fallback = "TMP-" + System.currentTimeMillis() % 100000;
        if (raw == null || raw.isBlank()) return fallback;
        String c = raw.trim().toUpperCase().replaceAll("[^A-Z0-9\\-]", "");
        if (c.isBlank()) return fallback;
        // 已经是 TMP- 开头就保留，避免叠成 TMP-TMP-xxx
        if (c.startsWith("TMP-")) return c;
        // 去掉模型可能自带的前缀，只留主体部分
        c = c.replaceFirst("^(GGJC|SBZSJ|SBYX|YWJC)-", "");
        if (c.isBlank()) return fallback;
        return "TMP-" + c;
    }

    private String buildPrompt(List<String> headers,
                               List<Map<String, String>> sampleRows,
                               String existing) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是石化企业设备完整性台账设计专家。用户上传了一份 Excel，")
                .append("现有 49 套模板都无法匹配它的表头。请你根据表头和样本数据，")
                .append("设计一套新的台账模板（字段 + 校验规则）。\n\n");

        sb.append("【原始表头（按列顺序）】\n");
        for (int i = 0; i < headers.size(); i++) {
            sb.append(i + 1).append(". ").append(headers.get(i)).append("\n");
        }
        sb.append("\n");

        sb.append("【样本数据（前 ").append(sampleRows == null ? 0 : sampleRows.size()).append(" 行）】\n");
        if (sampleRows != null) {
            for (int i = 0; i < sampleRows.size(); i++) {
                sb.append("第").append(i + 1).append("行: ").append(sampleRows.get(i)).append("\n");
            }
        }
        sb.append("\n");

        sb.append("【系统中已有的模板（请勿重复，如果确实是新台账才另建）】\n")
                .append(existing).append("\n");

        sb.append("【设计要求】\n")
                .append("1. 必须覆盖全部 ").append(headers.size()).append(" 个表头，一列一个字段，不漏列、不合并；\n")
                .append("2. 字段名可用中文（更易读），但必须在 sourceHeader 里原样填写对应列的原始表头；\n")
                .append("3. dataType 只能是 text/code/integer/number/date/dictionary 之一；\n")
                .append("4. 判断必填：如果某列在所有样本行都有值，required=true；有空值的设 false；\n")
                .append("5. 如果某列取值是有限的几个（如 是/否、A/B/C、在用/停用），")
                .append("dataType 必须设 dictionary 并给出 dictValues；\n")
                .append("6. 编码类字段（设备编码、装置编码、功能位置）设 code，并给出 maxLength；\n")
                .append("7. 规则要具体可执行，severity 只能是 严重/一般/轻微/警告/改进建议；\n")
                .append("8. reason 字段用中文说明你的判断依据。\n\n");

        sb.append("【只输出 JSON，不要任何解释文字】\n")
                .append("{\n")
                .append("  \"code\": \"TMP-XXX（必须以 TMP- 开头，严禁使用 GGJC/SBZSJ/SBYX/YWJC 等标准前缀）\",\n")
                .append("  \"name\": \"台账中文名称\",\n")
                .append("  \"category\": \"建议归类（如 业务基础数据-静设备专业）\",\n")
                .append("  \"reason\": \"为什么这样设计\",\n")
                .append("  \"fields\": [\n")
                .append("    {\"name\":\"字段中文名\",\"dataType\":\"text\",\"required\":true,")
                .append("\"maxLength\":100,\"regex\":\"\",\"dictValues\":[],")
                .append("\"fieldDescription\":\"业务含义\",\"sourceHeader\":\"原始表头\"}\n")
                .append("  ],\n")
                .append("  \"rules\": [\n")
                .append("    {\"field\":\"字段名\",\"ruleType\":\"required|regex|enum|range|unique\",")
                .append("\"param\":\"\",\"severity\":\"一般\",\"message\":\"问题描述\"}\n")
                .append("  ],\n")
                .append("  \"relations\": [\n")
                .append("    {\"field\":\"字段名\",\"targetTemplate\":\"SBZSJ-02\",")
                .append("\"targetField\":\"设备编码\",\"description\":\"该字段取值必须存在于目标模板\"}\n")
                .append("  ]\n")
                .append("}");
        return sb.toString();
    }

    // ==================== 规整 ====================

    /** 字段规整：保证类型合法、name 非空、去重 */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> normalizeFields(Object raw, List<String> headers) {
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seenName = new HashSet<>();
        // 已覆盖的原始表头（模型通常会改写成中文名，必须按 sourceHeader 判断是否漏列）
        Set<String> coveredHeader = new HashSet<>();

        if (raw instanceof List) {
            for (Object o : (List<Object>) raw) {
                if (!(o instanceof Map)) continue;
                Map<String, Object> m = (Map<String, Object>) o;
                String name = str(m.get("name"), "").trim();
                if (name.isEmpty() || seenName.contains(name)) continue;
                seenName.add(name);

                String type = str(m.get("dataType"), "text").toLowerCase().trim();
                if (!TYPES.contains(type)) type = "text";

                String srcH = str(m.get("sourceHeader"), "");
                if (!srcH.isEmpty()) coveredHeader.add(normHeader(srcH));

                Map<String, Object> f = new LinkedHashMap<>();
                f.put("name", name);
                f.put("dataType", type);
                f.put("required", Boolean.TRUE.equals(m.get("required")));
                f.put("maxLength", intOr(m.get("maxLength"), 0));
                f.put("regex", str(m.get("regex"), ""));
                f.put("dictValues", m.get("dictValues") instanceof List
                        ? m.get("dictValues") : List.of());
                f.put("fieldDescription", str(m.get("fieldDescription"), ""));
                f.put("sourceHeader", srcH);
                out.add(f);
            }
        }

        // 兜底一：模型没给 sourceHeader 时，按"表头数 - 字段数"判断是否有漏列
        if (coveredHeader.isEmpty()) {
            Set<String> hsNorm = new LinkedHashSet<>();
            for (String h : headers) {
                String n = normHeader(h);
                if (!n.isEmpty()) hsNorm.add(n);
            }
            // 模型字段数与表头数一致 → 认为全部覆盖，不再补
            if (out.size() >= hsNorm.size()) return out;
            coveredHeader.addAll(hsNorm);
        }
        // 兜底二：把未被任何字段认领的表头补成 text 字段
        for (String h : headers) {
            String n = normHeader(h);
            if (n.isEmpty() || coveredHeader.contains(n) || seenName.contains(n)) continue;
            seenName.add(n);
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("name", n);
            f.put("dataType", "text");
            f.put("required", false);
            f.put("maxLength", 0);
            f.put("regex", "");
            f.put("dictValues", List.of());
            f.put("fieldDescription", "由表头自动补齐（模型未覆盖该列）");
            f.put("sourceHeader", h);
            out.add(f);
        }
        return out;
    }

    /** 表头归一化：去空白、去尾部星号 */
    private String normHeader(String s) {
        if (s == null) return "";
        String t = s.trim();
        while (t.endsWith("*")) t = t.substring(0, t.length() - 1).trim();
        return t;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> normalizeRules(Object raw) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!(raw instanceof List)) return out;
        for (Object o : (List<Object>) raw) {
            if (!(o instanceof Map)) continue;
            Map<String, Object> m = (Map<String, Object>) o;
            String field = str(m.get("field"), "").trim();
            if (field.isEmpty()) continue;
            String rt = str(m.get("ruleType"), "required").toLowerCase().trim();
            if (!RULE_TYPES.contains(rt)) rt = "required";
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("field", field);
            r.put("ruleType", rt);
            r.put("param", str(m.get("param"), ""));
            r.put("severity", str(m.get("severity"), "一般"));
            r.put("message", str(m.get("message"), field + " 不符合要求"));
            out.add(r);
        }
        return out;
    }

    // ==================== 查询/更新 ====================

    public List<Map<String, Object>> list(String status) {
        List<TemplateDraft> ds = (status == null || status.isBlank())
                ? draftRepo.findTop50ByOrderByIdDesc()
                : draftRepo.findByStatusOrderByIdDesc(status);
        List<Map<String, Object>> out = new ArrayList<>();
        for (TemplateDraft d : ds) out.add(view(d));
        return out;
    }

    public Map<String, Object> detail(Long id) {
        return view(get(id));
    }

    public TemplateDraft get(Long id) {
        return draftRepo.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("草案不存在：" + id));
    }

    /** 用户修改草案（字段/规则/名称都能改） */
    @Transactional
    public Map<String, Object> update(Long id, Map<String, Object> body) throws Exception {
        TemplateDraft d = get(id);
        if (!"pending".equals(d.getStatus())) {
            throw new IllegalStateException("草案已处理（" + d.getStatus() + "），不能再修改");
        }
        if (body.get("code") != null) d.setCode(str(body.get("code"), d.getCode()));
        if (body.get("name") != null) d.setName(str(body.get("name"), d.getName()));
        if (body.get("category") != null) d.setCategory(str(body.get("category"), d.getCategory()));
        if (body.get("reason") != null) d.setReason(truncate(str(body.get("reason"), ""), 2000));
        if (body.get("fields") != null) {
            List<String> hs = mapper.readValue(
                    d.getHeadersJson() == null ? "[]" : d.getHeadersJson(),
                    new TypeReference<List<String>>() {});
            d.setFieldsJson(mapper.writeValueAsString(normalizeFields(body.get("fields"), hs)));
        }
        if (body.get("rules") != null) {
            d.setRulesJson(mapper.writeValueAsString(normalizeRules(body.get("rules"))));
        }
        if (body.get("relations") != null) {
            d.setRelationsJson(mapper.writeValueAsString(body.get("relations")));
        }
        d.setUpdatedAt(LocalDateTime.now());
        draftRepo.save(d);
        return view(d);
    }

    /** 忽略草案 */
    @Transactional
    public Map<String, Object> dismiss(Long id) {
        TemplateDraft d = get(id);
        d.setStatus("dismissed");
        d.setUpdatedAt(LocalDateTime.now());
        draftRepo.save(d);
        return view(d);
    }

    /** 标记已采纳 */
    @Transactional
    public void markAdopted(Long id, String templateCode) {
        TemplateDraft d = get(id);
        d.setStatus("adopted");
        if (templateCode != null) d.setCode(templateCode);
        d.setUpdatedAt(LocalDateTime.now());
        draftRepo.save(d);
    }

    /**
     * 删除草案记录（仅限已处理：adopted / dismissed）
     *
     * 待确认的草案请用「忽略」——那条路会保留痕迹，直接删会让人不知道
     * 曾经推断过什么。已采纳的草案删掉不影响已建好的模板，只是清掉这条历史记录。
     * 顺手把草案暂存的原始文件（uploads/draft_*）一并删掉，避免越积越多。
     */
    @Transactional
    public void delete(Long id) {
        TemplateDraft d = get(id);
        if ("pending".equals(d.getStatus())) {
            throw new IllegalStateException("待确认的草案请点「忽略」，不要直接删除");
        }
        if (d.getStoredPath() != null && !d.getStoredPath().isBlank()) {
            try {
                java.nio.file.Files.deleteIfExists(java.nio.file.Path.of(d.getStoredPath()));
            } catch (Exception e) {
                log.warn("删除草案暂存文件失败（忽略继续）：{} - {}", d.getStoredPath(), e.getMessage());
            }
        }
        draftRepo.delete(d);
        log.info("草案已删除: id={} code={} status={}", id, d.getCode(), d.getStatus());
    }

    // ==================== 工具 ====================

    private Map<String, Object> view(TemplateDraft d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("fileName", d.getFileName());
        m.put("code", d.getCode());
        m.put("name", d.getName());
        m.put("category", d.getCategory());
        m.put("reason", d.getReason());
        m.put("status", d.getStatus());
        m.put("totalRows", d.getTotalRows());
        m.put("createdAt", d.getCreatedAt());
        try {
            m.put("headers", mapper.readValue(nvl(d.getHeadersJson(), "[]"), Object.class));
            m.put("fields", mapper.readValue(nvl(d.getFieldsJson(), "[]"), Object.class));
            m.put("rules", mapper.readValue(nvl(d.getRulesJson(), "[]"), Object.class));
            m.put("relations", mapper.readValue(nvl(d.getRelationsJson(), "[]"), Object.class));
            m.put("sampleRows", mapper.readValue(nvl(d.getSampleRowsJson(), "[]"), Object.class));
        } catch (Exception e) {
            m.put("headers", List.of());
            m.put("fields", List.of());
            m.put("rules", List.of());
            m.put("relations", List.of());
            m.put("sampleRows", List.of());
        }
        return m;
    }

    private int countJson(String json) {
        try {
            return mapper.readValue(json == null ? "[]" : json, List.class).size();
        } catch (Exception e) {
            return 0;
        }
    }

    private String nvl(String s, String def) {
        return (s == null || s.isBlank()) ? def : s;
    }

    private String str(Object o, String def) {
        if (o == null) return def;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? def : s;
    }

    private int intOr(Object o, int def) {
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }

    private String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() > max ? s.substring(0, max) : s;
    }

    /** 取模型回复的正文 */
    private String firstContent(Map<String, Object> resp) {
        try {
            List<Map<String, Object>> choices =
                    (List<Map<String, Object>>) resp.get("choices");
            Map<String, Object> msg = (Map<String, Object>) choices.get(0).get("message");
            return String.valueOf(msg.get("content"));
        } catch (Exception e) {
            throw new IllegalStateException("大模型返回格式异常：" + resp);
        }
    }

    /** 容错解析 JSON（去掉 ```json 围栏） */
    private Map<String, Object> parseJson(String answer) {
        String s = answer == null ? "" : answer.trim();
        if (s.startsWith("```")) {
            int i = s.indexOf('\n');
            if (i > 0) s = s.substring(i + 1);
            if (s.endsWith("```")) s = s.substring(0, s.length() - 3);
        }
        int a = s.indexOf('{');
        int b = s.lastIndexOf('}');
        if (a >= 0 && b > a) s = s.substring(a, b + 1);
        try {
            return mapper.readValue(s, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("大模型返回的不是合法 JSON：" + truncate(answer, 300));
        }
    }
}
