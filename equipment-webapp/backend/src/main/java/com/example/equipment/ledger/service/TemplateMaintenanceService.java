package com.example.equipment.ledger.service;

import com.example.equipment.ledger.entity.TemplateChangeLog;
import com.example.equipment.ledger.repository.TemplateChangeLogRepository;
import com.example.equipment.rulepack.entity.*;
import com.example.equipment.rulepack.repository.*;
import com.example.equipment.rulepack.service.RulePackService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 当前模板维护的唯一写入口。
 * 数据池直接保存和智能体确认保存都经过这里，预览本身绝不修改实体。
 */
@Service
@RequiredArgsConstructor
public class TemplateMaintenanceService {

    private static final Set<String> DATA_TYPES = Set.of(
            "text", "code", "number", "integer", "date", "dictionary");
    private static final Set<String> SOURCES = Set.of("pool", "agent");

    private final RulePackTemplateRepository templateRepo;
    private final RulePackFieldRepository fieldRepo;
    private final RulePackDictRepository dictRepo;
    private final RulePackRelationRepository relationRepo;
    private final RulePackConditionRepository conditionRepo;
    private final RulePackSpecialRepository specialRepo;
    private final TemplateChangeLogRepository changeRepo;
    private final RulePackService rulePackService;
    private final ObjectMapper mapper = new ObjectMapper();

    /** 生成用户可确认的前后差异；不得调用任何 setter 或 save。 */
    public Map<String, Object> preview(String templateCode,
                                       List<Map<String, Object>> changes) {
        template(templateCode);
        if (changes == null || changes.isEmpty()) {
            throw new IllegalArgumentException("没有需要修改的内容");
        }
        List<Map<String, Object>> diffs = new ArrayList<>();
        for (Map<String, Object> change : changes) {
            if (change == null) throw new IllegalArgumentException("修改项不能为空");
            previewChange(templateCode, change, diffs);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("templateCode", templateCode);
        result.put("changeCount", diffs.size());
        result.put("changes", diffs);
        return result;
    }

    /** 确认后真正写入，并用同一事务保存审计；不触发校验、入库或历史行更新。 */
    @Transactional
    public Map<String, Object> apply(String templateCode,
                                     List<Map<String, Object>> changes,
                                     String source) {
        if (!SOURCES.contains(source)) {
            throw new IllegalArgumentException("未知的模板修改来源：" + source);
        }
        Map<String, Object> preview = preview(templateCode, changes);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diffs = (List<Map<String, Object>>) preview.get("changes");
        Map<String, Object> result = new LinkedHashMap<>(preview);
        result.put("source", source);
        if (diffs.isEmpty()) {
            result.put("audited", false);
            return result;
        }

        boolean dictChanged = false;
        for (Map<String, Object> change : changes) {
            applyChange(templateCode, change);
            String type = str(change.get("type"));
            dictChanged |= "dict_add".equals(type) || "dict_delete".equals(type);
        }
        if (dictChanged) refreshDictCount(templateCode);

        TemplateChangeLog audit = new TemplateChangeLog();
        audit.setTemplateCode(templateCode);
        audit.setSource(source);
        audit.setDiffJson(toJson(diffs));
        audit.setCreatedAt(LocalDateTime.now());
        changeRepo.save(audit);
        rulePackService.evict(templateCode);
        result.put("audited", true);
        return result;
    }

    /** 维护界面需要同时看到启用的和已停用的模板级规则。 */
    public Map<String, Object> ruleConfig(String templateCode) {
        template(templateCode);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("relations", relationRepo.findByTemplateCode(templateCode));
        result.put("conditions", conditionRepo.findByTemplateCode(templateCode));
        result.put("specials", specialRepo.findByTemplateCode(templateCode));
        return result;
    }

    public List<TemplateChangeLog> audits(String templateCode) {
        template(templateCode);
        return changeRepo.findByTemplateCodeOrderByIdDesc(templateCode);
    }

    private void previewChange(String code, Map<String, Object> change,
                               List<Map<String, Object>> diffs) {
        String type = str(change.get("type"));
        switch (type == null ? "" : type) {
            case "template" -> previewTemplate(code, change, diffs);
            case "field" -> previewField(code, change, diffs);
            case "dict_add" -> previewDictAdd(code, change, diffs);
            case "dict_delete" -> previewDictDelete(code, change, diffs);
            case "rule_enabled" -> previewRuleEnabled(code, change, diffs);
            default -> throw new IllegalArgumentException("不支持的模板修改类型：" + type);
        }
    }

    private void previewTemplate(String code, Map<String, Object> change,
                                 List<Map<String, Object>> diffs) {
        allowed(change, "type", "templateName", "category");
        RulePackTemplate template = template(code);
        if (change.containsKey("templateName")) {
            String value = requiredText(change.get("templateName"), "模板名称");
            addDiff(diffs, "template", code, "templateName",
                    template.getTemplateName(), value);
        }
        if (change.containsKey("category")) {
            addDiff(diffs, "template", code, "category",
                    template.getCategory(), nullableText(change.get("category")));
        }
    }

    private void previewField(String code, Map<String, Object> change,
                              List<Map<String, Object>> diffs) {
        allowed(change, "type", "fieldId", "dataType", "required", "maxLength",
                "regex", "ruleDescription", "fieldDescription");
        RulePackField field = field(code, id(change.get("fieldId"), "fieldId"));
        if (change.containsKey("dataType")) {
            String value = requiredText(change.get("dataType"), "数据类型");
            if (!DATA_TYPES.contains(value)) {
                throw new IllegalArgumentException("不支持的数据类型：" + value);
            }
            addDiff(diffs, "field", field.getNameNorm(), "dataType",
                    field.getDataType(), value);
        }
        if (change.containsKey("required")) {
            boolean value = bool(change.get("required"), "required");
            addDiff(diffs, "field", field.getNameNorm(), "required",
                    Integer.valueOf(1).equals(field.getRequired()), value);
        }
        if (change.containsKey("maxLength")) {
            Integer value = maxLength(change.get("maxLength"));
            addDiff(diffs, "field", field.getNameNorm(), "maxLength",
                    field.getMaxLength(), value);
        }
        if (change.containsKey("regex")) {
            String value = nullableText(change.get("regex"));
            if (value != null) validateRegex(value);
            addDiff(diffs, "field", field.getNameNorm(), "regex",
                    field.getRegex(), value);
        }
        if (change.containsKey("ruleDescription")) {
            addDiff(diffs, "field", field.getNameNorm(), "ruleDescription",
                    field.getRuleDescription(), nullableText(change.get("ruleDescription")));
        }
        if (change.containsKey("fieldDescription")) {
            addDiff(diffs, "field", field.getNameNorm(), "fieldDescription",
                    field.getFieldDescription(), nullableText(change.get("fieldDescription")));
        }
    }

    private void previewDictAdd(String code, Map<String, Object> change,
                                List<Map<String, Object>> diffs) {
        allowed(change, "type", "fieldName", "value");
        String fieldName = requiredText(change.get("fieldName"), "字段名");
        String value = requiredText(change.get("value"), "字典值");
        RulePackField field = fieldByName(code, fieldName);
        for (RulePackDict dict : dictRepo.findByTemplateCodeAndFieldName(code, fieldName)) {
            if (Integer.valueOf(1).equals(dict.getEnabled())
                    && Objects.equals(dict.getAllowedValue(), value)) {
                throw new IllegalArgumentException("字典值已存在：" + value);
            }
        }
        addDiff(diffs, "dictionary", field.getNameNorm(), "allowedValue", null, value);
    }

    private void previewDictDelete(String code, Map<String, Object> change,
                                   List<Map<String, Object>> diffs) {
        allowed(change, "type", "dictId");
        RulePackDict dict = dictRepo.findById(id(change.get("dictId"), "dictId"))
                .orElseThrow(() -> new IllegalArgumentException("字典值不存在"));
        if (!code.equals(dict.getTemplateCode())) {
            throw new IllegalArgumentException("字典值不属于当前模板");
        }
        addDiff(diffs, "dictionary", dict.getFieldName(), "allowedValue",
                dict.getAllowedValue(), null);
    }

    private void previewRuleEnabled(String code, Map<String, Object> change,
                                    List<Map<String, Object>> diffs) {
        allowed(change, "type", "ruleType", "ruleId", "enabled");
        String type = requiredText(change.get("ruleType"), "ruleType");
        Long id = id(change.get("ruleId"), "ruleId");
        boolean enabled = bool(change.get("enabled"), "enabled");
        RuleTarget target = rule(code, type, id);
        addDiff(diffs, "rule", target.label(), "enabled", target.enabled(), enabled);
    }

    private void applyChange(String code, Map<String, Object> change) {
        String type = str(change.get("type"));
        switch (type) {
            case "template" -> {
                RulePackTemplate template = template(code);
                if (change.containsKey("templateName")) {
                    template.setTemplateName(requiredText(change.get("templateName"), "模板名称"));
                }
                if (change.containsKey("category")) {
                    template.setCategory(nullableText(change.get("category")));
                }
                templateRepo.save(template);
            }
            case "field" -> {
                RulePackField field = field(code, id(change.get("fieldId"), "fieldId"));
                if (change.containsKey("dataType")) {
                    field.setDataType(requiredText(change.get("dataType"), "数据类型"));
                }
                if (change.containsKey("required")) {
                    boolean required = bool(change.get("required"), "required");
                    field.setRequired(required ? 1 : 0);
                    field.setName(field.getNameNorm() + (required ? "*" : ""));
                }
                if (change.containsKey("maxLength")) field.setMaxLength(maxLength(change.get("maxLength")));
                if (change.containsKey("regex")) field.setRegex(nullableText(change.get("regex")));
                if (change.containsKey("ruleDescription")) {
                    field.setRuleDescription(nullableText(change.get("ruleDescription")));
                }
                if (change.containsKey("fieldDescription")) {
                    field.setFieldDescription(nullableText(change.get("fieldDescription")));
                }
                fieldRepo.save(field);
            }
            case "dict_add" -> {
                String fieldName = requiredText(change.get("fieldName"), "字段名");
                RulePackField field = fieldByName(code, fieldName);
                RulePackDict dict = new RulePackDict();
                dict.setTemplateCode(code);
                dict.setFieldUid(field.getFieldUid());
                dict.setFieldName(fieldName);
                dict.setAllowedValue(requiredText(change.get("value"), "字典值"));
                dict.setNote("模板维护");
                dict.setEnabled(1);
                dictRepo.save(dict);
            }
            case "dict_delete" -> {
                RulePackDict dict = dictRepo.findById(id(change.get("dictId"), "dictId"))
                        .orElseThrow(() -> new IllegalArgumentException("字典值不存在"));
                if (!code.equals(dict.getTemplateCode())) {
                    throw new IllegalArgumentException("字典值不属于当前模板");
                }
                dictRepo.delete(dict);
            }
            case "rule_enabled" -> applyRuleEnabled(code, change);
            default -> throw new IllegalArgumentException("不支持的模板修改类型：" + type);
        }
    }

    private void applyRuleEnabled(String code, Map<String, Object> change) {
        String type = str(change.get("ruleType"));
        Long id = id(change.get("ruleId"), "ruleId");
        int enabled = bool(change.get("enabled"), "enabled") ? 1 : 0;
        switch (type) {
            case "relation" -> {
                RulePackRelation rule = relationRepo.findById(id).orElseThrow();
                checkRuleOwner(code, rule.getTemplateCode());
                rule.setEnabled(enabled);
                relationRepo.save(rule);
            }
            case "condition" -> {
                RulePackCondition rule = conditionRepo.findById(id).orElseThrow();
                checkRuleOwner(code, rule.getTemplateCode());
                rule.setEnabled(enabled);
                conditionRepo.save(rule);
            }
            case "special" -> {
                RulePackSpecial rule = specialRepo.findById(id).orElseThrow();
                checkRuleOwner(code, rule.getTemplateCode());
                rule.setEnabled(enabled);
                specialRepo.save(rule);
            }
            default -> throw new IllegalArgumentException("不支持的规则类型：" + type);
        }
    }

    private RuleTarget rule(String code, String type, Long id) {
        switch (type) {
            case "relation" -> {
                RulePackRelation rule = relationRepo.findById(id)
                        .orElseThrow(() -> new IllegalArgumentException("关联规则不存在"));
                checkRuleOwner(code, rule.getTemplateCode());
                return new RuleTarget("关联规则：" + rule.getCurrentFieldName(),
                        Integer.valueOf(1).equals(rule.getEnabled()));
            }
            case "condition" -> {
                RulePackCondition rule = conditionRepo.findById(id)
                        .orElseThrow(() -> new IllegalArgumentException("条件规则不存在"));
                checkRuleOwner(code, rule.getTemplateCode());
                return new RuleTarget("条件规则：" + rule.getConditionFieldName(),
                        Integer.valueOf(1).equals(rule.getEnabled()));
            }
            case "special" -> {
                RulePackSpecial rule = specialRepo.findById(id)
                        .orElseThrow(() -> new IllegalArgumentException("特殊规则不存在"));
                checkRuleOwner(code, rule.getTemplateCode());
                return new RuleTarget("特殊规则：" + rule.getRuleType(),
                        Integer.valueOf(1).equals(rule.getEnabled()));
            }
            default -> throw new IllegalArgumentException("不支持的规则类型：" + type);
        }
    }

    private RulePackTemplate template(String code) {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("请先选择当前模板");
        return templateRepo.findByTemplateCode(code)
                .orElseThrow(() -> new IllegalArgumentException("模板不存在：" + code));
    }

    private RulePackField field(String code, Long id) {
        RulePackField field = fieldRepo.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("字段不存在：" + id));
        if (!code.equals(field.getTemplateCode())) {
            throw new IllegalArgumentException("字段不属于当前模板");
        }
        return field;
    }

    private RulePackField fieldByName(String code, String fieldName) {
        return fieldRepo.findByTemplateCodeOrderBySortNoAsc(code).stream()
                .filter(f -> fieldName.equals(f.getNameNorm()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("字段不属于当前模板：" + fieldName));
    }

    private void refreshDictCount(String code) {
        RulePackTemplate template = template(code);
        template.setDictCount(Math.toIntExact(dictRepo.countByTemplateCode(code)));
        templateRepo.save(template);
    }

    private void checkRuleOwner(String code, String owner) {
        if (!code.equals(owner)) throw new IllegalArgumentException("规则不属于当前模板");
    }

    private void allowed(Map<String, Object> change, String... keys) {
        Set<String> allowed = Set.of(keys);
        for (String key : change.keySet()) {
            if (!allowed.contains(key)) {
                if ("name".equals(key) || "nameNorm".equals(key)) {
                    throw new IllegalArgumentException("字段名只读");
                }
                if ("templateCode".equals(key)) {
                    throw new IllegalArgumentException("模板编码只读");
                }
                throw new IllegalArgumentException("不允许修改的属性：" + key);
            }
        }
    }

    private Long id(Object value, String name) {
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " 必须是数字");
        }
    }

    private boolean bool(Object value, String name) {
        if (!(value instanceof Boolean)) throw new IllegalArgumentException(name + " 必须是布尔值");
        return (Boolean) value;
    }

    private Integer maxLength(Object value) {
        if (value == null || String.valueOf(value).isBlank()) return null;
        final int parsed;
        try {
            parsed = Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("长度上限必须是整数");
        }
        if (parsed <= 0) throw new IllegalArgumentException("长度上限必须大于 0");
        return parsed;
    }

    private String requiredText(Object value, String label) {
        String text = nullableText(value);
        if (text == null || text.isBlank()) throw new IllegalArgumentException(label + "不能为空");
        return text;
    }

    private String nullableText(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }

    private void validateRegex(String regex) {
        try {
            Pattern.compile(regex);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("正则格式不正确：" + e.getDescription());
        }
    }

    private void addDiff(List<Map<String, Object>> diffs, String type, String target,
                         String property, Object before, Object after) {
        if (Objects.equals(before, after)) return;
        Map<String, Object> diff = new LinkedHashMap<>();
        diff.put("type", type);
        diff.put("target", target);
        diff.put("property", property);
        diff.put("before", before);
        diff.put("after", after);
        diffs.add(diff);
    }

    private String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("模板审计序列化失败", e);
        }
    }

    private record RuleTarget(String label, boolean enabled) {}
}
