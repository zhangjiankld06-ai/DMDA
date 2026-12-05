package com.example.equipment.rulepack.service;

import com.example.equipment.rulepack.entity.*;
import com.example.equipment.rulepack.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 规则包加载服务：把模板 + 字段 + 字典 + 关联 + 条件 + 特殊 + 全局规则组装成一个 Pack
 * 带内存缓存（规则包是静态资产，不频繁变）
 */
@Service
@RequiredArgsConstructor
public class RulePackService {

    private final RulePackTemplateRepository templateRepo;
    private final RulePackFieldRepository fieldRepo;
    private final RulePackDictRepository dictRepo;
    private final RulePackRelationRepository relationRepo;
    private final RulePackConditionRepository conditionRepo;
    private final RulePackSpecialRepository specialRepo;
    private final RulePackGlobalRepository globalRepo;
    private final ObjectMapper mapper = new ObjectMapper();

    private final Map<String, Pack> cache = new ConcurrentHashMap<>();

    /** 一套模板的完整规则 */
    public static class Pack {
        public RulePackTemplate template;
        public List<RulePackField> fields = new ArrayList<>();
        public Map<String, Set<String>> dictByField = new LinkedHashMap<>();  // 规范字段名 → 允许值
        public List<RulePackRelation> relations = new ArrayList<>();
        public List<RulePackCondition> conditions = new ArrayList<>();
        public List<RulePackSpecial> specials = new ArrayList<>();
        /** 仅用于源表采集的辅助列：匹配后可识别，但不进入数据池和正式专表 */
        public Set<String> excludedFields = new LinkedHashSet<>();
        /** 全局规则 */
        public Set<String> blankEquivalents = new LinkedHashSet<>();
        public boolean strictDict = true;
        public boolean forbidInnerWhitespace = true;
        public boolean errorOnExtraFields = false;
        public boolean errorOnMissingFields = true;
        public boolean trimText = true;
        public Map<String, Object> globalsRaw = new LinkedHashMap<>();

        public RulePackField fieldByName(String nameNorm) {
            for (RulePackField f : fields) {
                if (f.getNameNorm() != null && f.getNameNorm().equals(nameNorm)) return f;
            }
            return null;
        }

        public RulePackField fieldByUid(String uid) {
            for (RulePackField f : fields) {
                if (Objects.equals(f.getFieldUid(), uid)) return f;
            }
            return null;
        }
    }

    public List<RulePackTemplate> templates() {
        return templateRepo.findAllByOrderByCategoryAscTemplateCodeAsc();
    }

    /** 全部模板的字段名并集（用于 Excel 表头行定位） */
    public Set<String> allFieldNames() {
        if (allNames != null) return allNames;
        Set<String> s = new LinkedHashSet<>();
        for (RulePackField f : fieldRepo.findAll()) {
            if (f.getNameNorm() != null && !f.getNameNorm().isBlank()) s.add(f.getNameNorm());
        }
        allNames = s;
        return s;
    }

    private volatile Set<String> allNames;

    public Optional<RulePackTemplate> template(String code) {
        return templateRepo.findByTemplateCode(code);
    }

    public Pack pack(String templateCode) {
        return cache.computeIfAbsent(templateCode, this::load);
    }

    public void evict(String templateCode) {
        cache.remove(templateCode);
        allNames = null;
    }

    private Pack load(String templateCode) {
        Pack p = new Pack();
        p.template = templateRepo.findByTemplateCode(templateCode)
                .orElseThrow(() -> new IllegalArgumentException("模板不存在：" + templateCode));
        p.fields = fieldRepo.findByTemplateCodeAndEnabled(templateCode, 1);
        p.fields.sort(Comparator.comparing(f -> f.getSortNo() == null ? 999 : f.getSortNo()));

        for (RulePackDict d : dictRepo.findByTemplateCodeAndEnabled(templateCode, 1)) {
            String key = d.getFieldName();
            if (key == null) continue;
            p.dictByField.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(d.getAllowedValue());
        }
        p.relations = relationRepo.findByTemplateCodeAndEnabled(templateCode, 1);
        p.conditions = conditionRepo.findByTemplateCodeAndEnabled(templateCode, 1);
        p.specials = specialRepo.findByTemplateCodeAndEnabled(templateCode, 1);
        for (RulePackSpecial s : p.specials) {
            if (!"exclude_fields".equals(s.getRuleType())) continue;
            Object params = parse(s.getParamsJson());
            if (params instanceof Map<?, ?> m && m.get("fields") instanceof List<?> list) {
                for (Object name : list) p.excludedFields.add(String.valueOf(name));
            }
        }

        // 全局规则
        for (RulePackGlobal g : globalRepo.findAll()) {
            Object v = parse(g.getValueJson());
            p.globalsRaw.put(g.getRuleKey(), v);
            switch (g.getRuleKey()) {
                case "default_blank_equivalents" -> {
                    if (v instanceof List<?> list) {
                        for (Object o : list) p.blankEquivalents.add(String.valueOf(o));
                    }
                }
                case "dictionary_strict_match" -> p.strictDict = Boolean.TRUE.equals(v);
                case "forbid_inner_whitespace" -> p.forbidInnerWhitespace = Boolean.TRUE.equals(v);
                case "error_on_extra_fields" -> p.errorOnExtraFields = Boolean.TRUE.equals(v);
                case "error_on_missing_fields" -> p.errorOnMissingFields = Boolean.TRUE.equals(v);
                case "trim_text" -> p.trimText = Boolean.TRUE.equals(v);
                default -> { }
            }
        }
        if (p.blankEquivalents.isEmpty()) {
            p.blankEquivalents.addAll(List.of("空白", "空格", "-", "/", "无", "暂无", "N/A", "NULL"));
        }
        return p;
    }

    private Object parse(String json) {
        try {
            return mapper.readValue(json, Object.class);
        } catch (Exception e) {
            return json;
        }
    }
}
