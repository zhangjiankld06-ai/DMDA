package com.example.equipment.ledger.service;

import com.example.equipment.ledger.entity.LedgerTemplate;
import com.example.equipment.ledger.repository.LedgerTemplateRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

/** 模板服务：字段清单解析、模板匹配 */
@Service
@RequiredArgsConstructor
public class TemplateService {

    private final LedgerTemplateRepository templateRepository;
    private final ObjectMapper mapper = new ObjectMapper();

    /** 解析模板字段清单：[{cn,en,required}] */
    public List<Map<String, Object>> fields(LedgerTemplate tpl) {
        try {
            return mapper.readValue(tpl.getFieldsJson(), new TypeReference<>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    /** 中文名 → 英文名映射 */
    public Map<String, String> cnToEn(LedgerTemplate tpl) {
        Map<String, String> m = new LinkedHashMap<>();
        for (Map<String, Object> f : fields(tpl)) {
            m.put(String.valueOf(f.get("cn")), String.valueOf(f.get("en")));
        }
        return m;
    }

    public List<LedgerTemplate> all() {
        return templateRepository.findAll();
    }

    public Optional<LedgerTemplate> byCode(String code) {
        return templateRepository.findByTemplateCode(code);
    }

    /**
     * 模板自动匹配：统计 Excel 表头命中了模板的多少个字段
     * 返回按命中率排序的候选列表
     */
    public List<Map<String, Object>> match(List<String> headers) {
        Set<String> hs = new HashSet<>();
        for (String h : headers) {
            if (h != null) hs.add(h.trim());
        }
        List<Map<String, Object>> cands = new ArrayList<>();
        for (LedgerTemplate tpl : all()) {
            int hit = 0;
            for (Map<String, Object> f : fields(tpl)) {
                if (hs.contains(String.valueOf(f.get("cn")))) hit++;
            }
            int total = fields(tpl).size();
            if (total == 0) continue;
            double score = Math.round(hit * 100.0 / total) / 100.0;
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("templateCode", tpl.getTemplateCode());
            c.put("templateName", tpl.getTemplateName());
            c.put("hit", hit);
            c.put("total", total);
            c.put("score", score);
            cands.add(c);
        }
        cands.sort((a, b) -> Double.compare((double) b.get("score"), (double) a.get("score")));
        return cands;
    }
}
