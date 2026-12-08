package com.example.equipment.ledger.service;

import com.example.equipment.entity.Equipment;
import com.example.equipment.ledger.entity.*;
import com.example.equipment.ledger.repository.*;
import com.example.equipment.repository.EquipmentRepository;
import com.example.equipment.rulepack.entity.RulePackTemplate;
import com.example.equipment.rulepack.entity.RulePackField;
import com.example.equipment.rulepack.entity.RulePackDict;
import com.example.equipment.rulepack.service.RefValueService;
import com.example.equipment.rulepack.service.RuleEngineV2;
import com.example.equipment.rulepack.service.RulePackService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.*;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 台账业务编排：上传 → 解析 → 数据池 → 校验 → 报告 → 修正 → 确认入库 → 留痕
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LedgerService {

    private final TemplateService templateService;
    private final ExcelService excelService;
    private final StandardizeService standardizeService;
    private final RuleEngine ruleEngine;
    private final RuleEngineV2 ruleEngineV2;
    private final RulePackService rulePackService;
    private final RefValueService refValueService;
    private final com.example.equipment.rulepack.service.LedgerTableService ledgerTableService;
    private final com.example.equipment.rulepack.repository.RulePackTemplateRepository templateRepo2;
    private final com.example.equipment.rulepack.repository.RulePackFieldRepository fieldRepo;
    private final com.example.equipment.rulepack.repository.RulePackDictRepository dictRepo;
    private final LedgerTemplateRepository templateRepo;
    private final LedgerRuleRepository ruleRepo;
    private final ImportBatchRepository batchRepo;
    private final StagingRowRepository rowRepo;
    private final StagingIssueRepository issueRepo;
    private final ImportLogRepository logRepo;
    private final EquipmentRepository equipmentRepo;
    private final TemplateDraftService templateDraftService;
    private final com.example.equipment.ledger.repository.TemplateDraftRepository templateDraftRepo;
    private final ObjectMapper mapper = new ObjectMapper();

    @PersistenceContext
    private EntityManager entityManager;

    private static final String UPLOAD_DIR = "uploads";
    private static final String REPORT_DIR = "reports";

    /** 毫秒 + 短随机后缀，避免并发/压缩包同秒上传撞上 batch_no 唯一约束。 */
    private String newBatchNo() {
        return "IMP-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"))
                + "-" + UUID.randomUUID().toString().substring(0, 6);
    }

    /** 自动匹配模板时，最低必须命中的字段数（0 命中不认，避免把陌生表硬塞给某个模板） */
    private static final int MIN_MATCH_HIT = 3;

    /** 设备主数据字段映射：规范字段名（规则包口径） → 实体字段名 */
    private static final Map<String, String> EQUIPMENT_FIELD_MAP = Map.ofEntries(
            Map.entry("设备编码", "equipmentCode"),
            Map.entry("设备名称", "equipmentName"),
            Map.entry("ERP设备编码", "erpCode"),
            Map.entry("设备专业", "specialty"),
            Map.entry("设备位号", "tagNumber"),
            Map.entry("设备等级", "grade"),
            Map.entry("设备分类编码", "categoryCode"),
            Map.entry("功能位置编码", "funcLocationCode"),
            Map.entry("计划员组编码", "plannerGroupCode"),
            Map.entry("设备状态", "status"),
            Map.entry("设备技术状态", "techStatus"),
            Map.entry("特种设备", "isSpecial"),
            Map.entry("高危泵", "isHighRiskPump"),
            Map.entry("公司代码", "companyCode"),
            Map.entry("成本中心编码", "costCenterCode"),
            Map.entry("上一级设备编码", "parentCode"),
            Map.entry("重量", "weight"),
            Map.entry("重量单位", "weightUnit"),
            Map.entry("尺寸大小", "dimension"),
            Map.entry("投入运行日期", "commissionDate"),
            Map.entry("购置金额", "purchaseAmount"),
            Map.entry("购置金额（元）", "purchaseAmount"),
            Map.entry("购置日期", "purchaseDate"),
            Map.entry("制造商", "manufacturer"),
            Map.entry("制造商国家", "manufacturerCountry"),
            Map.entry("规格型号", "specModel"),
            Map.entry("制造年", "manufactureYear"),
            Map.entry("制造月", "manufactureMonth"),
            Map.entry("出厂编号", "factoryNumber"),
            Map.entry("销售商", "seller"),
            Map.entry("资产编码", "assetCode"),
            Map.entry("折旧年限", "depreciationYears"),
            Map.entry("折旧年限（年）", "depreciationYears"),
            Map.entry("维修单位编码", "repairUnitCode"),
            Map.entry("WBS编码", "wbsCode"),
            Map.entry("安装日期", "installDate"),
            Map.entry("安装地点", "installLocation"),
            Map.entry("安装单位", "installUnit"),
            Map.entry("工厂区域编码", "plantAreaCode"),
            Map.entry("设计单位", "designUnit")
    );

    // ==================== 上传与解析 ====================

    @Transactional
    public Map<String, Object> upload(MultipartFile file, String templateCode, List<String> candidates) throws Exception {
        Files.createDirectories(Paths.get(UPLOAD_DIR));
        String original = file.getOriginalFilename() == null ? "upload.xlsx" : file.getOriginalFilename();
        Path saved = Paths.get(UPLOAD_DIR, System.currentTimeMillis() + "_" + original);
        file.transferTo(saved.toAbsolutePath());
        return uploadFile(saved.toFile(), original, templateCode, candidates);
    }

    /** 从磁盘文件建批次并写入数据池（单文件上传与压缩包导入共用） */
    public Map<String, Object> uploadFile(java.io.File saved, String original, String templateCode) throws Exception {
        return uploadFile(saved, original, templateCode, null);
    }

    @Transactional
    public Map<String, Object> uploadFile(java.io.File saved, String original, String templateCode,
                                          List<String> candidateCodes) throws Exception {
        // 用规则包全部字段名定位表头行
        ExcelService.Parsed parsed;
        try (InputStream in = new FileInputStream(saved)) {
            parsed = excelService.parse(in, rulePackService.allFieldNames());
        }

        // 先限定用户候选范围，再按最低命中数过滤，最后选排序后的第一项；不能先看全局前 5 再过滤。
        List<Map<String, Object>> matches = matchTemplates(parsed.headers, candidateCodes);
        String code = templateCode;
        if (code == null || code.isBlank()) {
            matches = matches.stream()
                    .filter(m -> ((Number) m.getOrDefault("hit", 0)).intValue() >= MIN_MATCH_HIT)
                    .collect(java.util.stream.Collectors.toList());
            if (matches.isEmpty()) {
                // 匹配不上 → 让大模型推断模板与规则，生成可编辑草案，而不是直接报错
                return proposeDraft(parsed, saved, original, matches);
            }
            code = String.valueOf(matches.get(0).get("templateCode"));
        }
        String finalCode = code;
        RulePackTemplate tpl = rulePackService.template(code)
                .orElseThrow(() -> new IllegalArgumentException("模板不存在：" + finalCode));

        // 首次解析只用于模板匹配；确定模板后再按 Sheet、数据起始行和辅助列规则正式解析。
        RulePackService.Pack selectedPack = rulePackService.pack(code);
        try (InputStream in = new FileInputStream(saved)) {
            parsed = excelService.parse(in, rulePackService.allFieldNames(), tpl.getDefaultSheet(),
                    tpl.getDataStartRow(), selectedPack.excludedFields);
        }

        String batchNo = newBatchNo();
        ImportBatch batch = new ImportBatch();
        batch.setBatchNo(batchNo);
        batch.setFileName(original);
        batch.setTemplateCode(tpl.getTemplateCode());
        batch.setTotalRows(parsed.rows.size());
        batch.setProblemCount(0);
        batch.setStatus("parsed");
        batch.setHeadersJson(mapper.writeValueAsString(parsed.headers));
        batch.setCreatedAt(LocalDateTime.now());
        batch.setUpdatedAt(LocalDateTime.now());
        // 自动标准化：只修明确的格式问题（空白/全半角/日期/数字/字典对齐），逐处留痕
        StandardizeService.Result standardized = standardizeService.apply(parsed.rows, selectedPack);
        batchRepo.save(batch);
        saveStandardizeLogs(batch.getId(), standardized);

        List<StagingRow> rows = new ArrayList<>();
        for (Map<String, String> r : parsed.rows) {
            StagingRow sr = new StagingRow();
            sr.setBatchId(batch.getId());
            sr.setRowNo(Integer.parseInt(r.getOrDefault("__row_no__", "0")));
            sr.setDataJson(mapper.writeValueAsString(r));
            sr.setCheckStatus("unchecked");
            sr.setIssueCount(0);
            rows.add(sr);
        }
        rowRepo.saveAll(rows);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("batchId", batch.getId());
        res.put("batchNo", batchNo);
        res.put("fileName", original);
        res.put("templateCode", tpl.getTemplateCode());
        res.put("templateName", tpl.getTemplateName());
        res.put("category", tpl.getCategory());
        res.put("totalRows", parsed.rows.size());
        res.put("headers", parsed.headers);
        res.put("headerRowIndex", parsed.headerRowIndex + 1);
        res.put("matchedFields", countMatched(parsed.headers, tpl.getTemplateCode()));
        res.put("fieldCount", tpl.getFieldCount());
        res.put("dictCount", tpl.getDictCount());
        res.put("templateCandidates", matches.size() > 5 ? new ArrayList<>(matches.subList(0, 5)) : matches);
        res.put("standardizedCount", standardized.changes.size());
        res.put("standardizedRows", standardized.changes.stream().map(c -> c.rowNo).distinct().count());
        res.put("standardizeByRule", standardized.byRule());
        autoValidateIfSmall(batch, res);
        return res;
    }

    /**
     * 小批量上传后直接校验，用户进入数据池就能看到红字问题；大批量仍由用户手动触发，避免上传请求长时间占用。
     */
    private void autoValidateIfSmall(ImportBatch batch, Map<String, Object> res) throws Exception {
        if (batch.getTotalRows() != null && batch.getTotalRows() > 0 && batch.getTotalRows() <= 2000) {
            Map<String, Object> v = validate(batch.getId());
            res.put("autoValidated", true);
            res.put("problemCount", v.get("problemCount"));
            res.put("error", v.get("error"));
            res.put("warning", v.get("warning"));
        } else {
            res.put("autoValidated", false);
        }
    }

    /** 自动修正留痕：一行一条日志，diff_json 记录该行所有 before/after */
    private void saveStandardizeLogs(Long batchId, StandardizeService.Result standardized) {
        if (standardized == null || standardized.changes.isEmpty()) return;
        Map<Integer, List<StandardizeService.Change>> byRow = new LinkedHashMap<>();
        for (StandardizeService.Change c : standardized.changes) byRow.computeIfAbsent(c.rowNo, k -> new ArrayList<>()).add(c);
        List<ImportLog> logs = new ArrayList<>();
        for (Map.Entry<Integer, List<StandardizeService.Change>> e : byRow.entrySet()) {
            ImportLog log = new ImportLog();
            log.setBatchId(batchId);
            log.setRowNo(e.getKey());
            log.setAction("standardize");
            try {
                log.setDiffJson(mapper.writeValueAsString(e.getValue().stream().map(c -> {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("field", c.field);
                    d.put("before", c.before);
                    d.put("after", c.after);
                    d.put("rule", c.rule);
                    return d;
                }).toList()));
            } catch (Exception ex) {
                // 自动修改但留痕失败时宁可回滚上传，也不能静默写成空记录。
                throw new IllegalStateException("标准化留痕序列化失败，上传未保存", ex);
            }
            log.setCreatedAt(LocalDateTime.now());
            logs.add(log);
        }
        logRepo.saveAll(logs);
    }

    /**
     * 匹配不上时的兜底：把表头 + 样本行交给大模型，推断出一套模板与规则草案
     *
     * 注意：这里只产出草案，不建模板、不建批次。用户在前端修改并确认后，
     * 才由 adoptDraft() 真正落库并解析入库。
     */
    private Map<String, Object> proposeDraft(ExcelService.Parsed parsed,
                                             java.io.File saved,
                                             String original,
                                             List<Map<String, Object>> matches) throws Exception {
        // 取前 5 行作为样本（值截断，避免 prompt 过长）
        List<Map<String, String>> samples = new ArrayList<>();
        int n = Math.min(5, parsed.rows.size());
        for (int i = 0; i < n; i++) {
            Map<String, String> src = parsed.rows.get(i);
            Map<String, String> one = new LinkedHashMap<>();
            for (String h : parsed.headers) {
                String v = src.get(h);
                if (v != null && v.length() > 60) v = v.substring(0, 60) + "…";
                one.put(h, v);
            }
            samples.add(one);
        }

        Map<String, Object> draft = templateDraftService.propose(
                parsed.headers, samples, original);

        // 把原始文件挪到 uploads/ 留着，采纳草案时要用它建批次
        String keptPath = null;
        try {
            Files.createDirectories(Paths.get(UPLOAD_DIR));
            Path dst = Paths.get(UPLOAD_DIR, "draft_" + System.currentTimeMillis() + "_" + original);
            Files.copy(saved.toPath(), dst, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            keptPath = dst.toAbsolutePath().toString();
        } catch (Exception e) {
            log.warn("保留草案原始文件失败：{}", e.getMessage());
        }
        // 回填路径和总行数
        Long draftId = Long.valueOf(String.valueOf(draft.get("id")));
        TemplateDraft d = templateDraftService.get(draftId);
        d.setStoredPath(keptPath);
        d.setTotalRows(parsed.rows.size());
        templateDraftRepo.save(d);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("status", "NEED_TEMPLATE");
        res.put("fileName", original);
        res.put("totalRows", parsed.rows.size());
        res.put("headers", parsed.headers);
        res.put("headerRowIndex", parsed.headerRowIndex + 1);
        res.put("matchedFields", 0);
        res.put("templateCandidates", matches);
        res.put("draftId", draftId);
        res.put("draft", draft);
        res.put("message", "没有匹配到现有模板。已由大模型推断出一套模板与规则草案，"
                + "请在「规则库」中检查并修改后确认采纳（草案编号 " + draftId + "）");
        log.info("上传未匹配，已生成模板草案 id={} file={}", draftId, original);
        return res;
    }

    /** 按表头命中率给所有规则包模板打分，对外最多展示前 5。 */
    public List<Map<String, Object>> matchTemplates(List<String> headers) {
        List<Map<String, Object>> all = matchTemplates(headers, null);
        return all.size() > 5 ? new ArrayList<>(all.subList(0, 5)) : all;
    }

    /** 自动导入使用完整候选集，不能像展示列表一样截断；调用方再应用各自的准入门槛。 */
    public List<Map<String, Object>> matchTemplatesForImport(List<String> headers) {
        return matchTemplates(headers, null);
    }

    /** 候选过滤必须先于排序后的展示截断，否则用户指定的模板可能恰好排在全局第 6 之后。 */
    private List<Map<String, Object>> matchTemplates(List<String> headers, List<String> candidateCodes) {
        Set<String> hs = new HashSet<>();
        for (String h : headers) {
            String n = ExcelService.normField(h);
            if (!n.isEmpty()) hs.add(n);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (RulePackTemplate t : rulePackService.templates()) {
            if (candidateCodes != null && !candidateCodes.isEmpty()
                    && !candidateCodes.contains(t.getTemplateCode())) continue;
            int hit = 0;
            int total = 0;
            for (com.example.equipment.rulepack.entity.RulePackField f
                    : rulePackService.pack(t.getTemplateCode()).fields) {
                total++;
                if (f.getNameNorm() != null && hs.contains(f.getNameNorm())) hit++;
            }
            if (total == 0) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("templateCode", t.getTemplateCode());
            m.put("templateName", t.getTemplateName());
            m.put("category", t.getCategory());
            m.put("hit", hit);
            m.put("total", total);
            m.put("score", Math.round(hit * 100.0 / total) / 100.0);
            out.add(m);
        }
        out.sort((a, b) -> Double.compare((double) b.get("score"), (double) a.get("score")));
        return out;
    }

    private int countMatched(List<String> headers, String templateCode) {
        Set<String> hs = new HashSet<>();
        for (String h : headers) {
            String n = ExcelService.normField(h);
            if (!n.isEmpty()) hs.add(n);
        }
        int n = 0;
        for (com.example.equipment.rulepack.entity.RulePackField f
                : rulePackService.pack(templateCode).fields) {
            if (f.getNameNorm() != null && hs.contains(f.getNameNorm())) n++;
        }
        return n;
    }

    // ==================== 批次与数据池 ====================

    public List<ImportBatch> batches() {
        return batchRepo.findTop50ByOrderByIdDesc();
    }

    public ImportBatch batch(Long id) {
        return batchRepo.findById(id).orElseThrow(() -> new IllegalArgumentException("批次不存在：" + id));
    }

    public Map<String, Object> rows(Long batchId, int page, int size, boolean onlyIssues) {
        var pr = PageRequest.of(Math.max(page - 1, 0), size);
        var p = onlyIssues
                ? rowRepo.findByBatchIdAndCheckStatusOrderByRowNo(batchId, "error", pr)
                : rowRepo.findByBatchIdOrderByRowNo(batchId, pr);
        List<Map<String, Object>> content = new ArrayList<>();
        for (StagingRow r : p.getContent()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("rowNo", r.getRowNo());
            m.put("checkStatus", r.getCheckStatus());
            m.put("issueCount", r.getIssueCount());
            try {
                m.put("data", mapper.readValue(r.getDataJson(), new TypeReference<Map<String, String>>() {}));
            } catch (Exception e) {
                m.put("data", Collections.emptyMap());
            }
            content.add(m);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("content", content);
        res.put("totalElements", p.getTotalElements());
        res.put("totalPages", p.getTotalPages());
        res.put("number", p.getNumber());
        return res;
    }

    // ==================== 校验 ====================

    @Transactional
    public Map<String, Object> validate(Long batchId) throws Exception {
        ImportBatch batch = batchRepo.findByIdForUpdate(batchId)
                .orElseThrow(() -> new IllegalArgumentException("批次不存在：" + batchId));
        List<StagingRow> srows = rowRepo.findByBatchIdOrderByRowNo(batchId);
        List<Map<String, String>> rows = new ArrayList<>();
        for (StagingRow sr : srows) {
            rows.add(mapper.readValue(sr.getDataJson(), new TypeReference<Map<String, String>>() {}));
        }
        List<String> headers = new ArrayList<>();
        if (batch.getHeadersJson() != null) {
            headers = mapper.readValue(batch.getHeadersJson(), new TypeReference<List<String>>() {});
        }

        issueRepo.deleteByBatchId(batchId);
        RuleEngineV2.Result result = ruleEngineV2.validate(batchId, rows, batch.getTemplateCode(), headers);
        List<StagingIssue> issues = result.issues;
        issueRepo.saveAll(issues);

        // 更新每行校验状态
        Map<Integer, Integer> perRow = new HashMap<>();
        for (StagingIssue i : issues) {
            if (i.getRowNo() != null && i.getRowNo() > 0) {
                perRow.merge(i.getRowNo(), 1, Integer::sum);
            }
        }
        for (StagingRow sr : srows) {
            int cnt = perRow.getOrDefault(sr.getRowNo(), 0);
            sr.setIssueCount(cnt);
            sr.setCheckStatus(cnt > 0 ? "error" : "ok");
        }
        rowRepo.saveAll(srows);

        batch.setProblemCount(issues.size());
        batch.setStatus("validated");
        batch.setUpdatedAt(LocalDateTime.now());
        batchRepo.save(batch);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("batchId", batchId);
        res.put("batchNo", batch.getBatchNo());
        res.put("templateCode", batch.getTemplateCode());
        res.put("totalRows", srows.size());
        res.put("problemCount", issues.size());
        res.put("error", issues.stream().filter(i -> "错误".equals(i.getSeverity())).count());
        res.put("warning", issues.stream().filter(i -> "警告".equals(i.getSeverity())).count());
        res.put("info", issues.stream().filter(i -> "提示".equals(i.getSeverity())).count());
        res.put("errorRows", perRow.size());
        res.put("checkedRelations", result.checkedRelations);
        res.put("uncheckedRelations", result.uncheckedRelations);
        res.put("notes", result.notes);
        return res;
    }

    public Map<String, Object> issues(Long batchId, String severity, Collection<Integer> rowNos, int page, int size) {
        var pr = PageRequest.of(Math.max(page - 1, 0), size);
        org.springframework.data.domain.Page<StagingIssue> p;
        if (rowNos != null) {
            List<Integer> visibleRows = rowNos.stream().filter(Objects::nonNull).distinct().toList();
            if (visibleRows.isEmpty()) {
                p = org.springframework.data.domain.Page.empty(pr);
            } else if (severity == null || severity.isBlank()) {
                p = issueRepo.findByBatchIdAndRowNoInOrderByRowNoAscIdAsc(batchId, visibleRows, pr);
            } else {
                p = issueRepo.findByBatchIdAndRowNoInAndSeverityOrderByRowNoAscIdAsc(batchId, visibleRows, severity, pr);
            }
        } else {
            p = (severity == null || severity.isBlank())
                    ? issueRepo.findByBatchIdOrderByRowNoAscIdAsc(batchId, pr)
                    : issueRepo.findByBatchIdAndSeverityOrderByRowNoAscIdAsc(batchId, severity, pr);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("content", p.getContent());
        res.put("totalElements", p.getTotalElements());
        res.put("totalPages", p.getTotalPages());
        res.put("number", p.getNumber());
        return res;
    }

    public List<StagingIssue> allIssues(Long batchId) {
        return issueRepo.findByBatchIdOrderByRowNoAsc(batchId);
    }

    // ==================== 报告 ====================

    @Transactional
    public String generateReport(Long batchId) throws Exception {
        ImportBatch batch = batch(batchId);
        List<StagingIssue> issues = issueRepo.findByBatchIdOrderByRowNoAsc(batchId);
        Files.createDirectories(Paths.get(REPORT_DIR));
        String name = "校验报告_" + batch.getBatchNo() + ".xlsx";
        Path out = Paths.get(REPORT_DIR, name);
        try (OutputStream os = new FileOutputStream(out.toFile())) {
            excelService.writeReport(os, batch.getBatchNo(), batch.getFileName(),
                    batch.getTemplateCode(), batch.getTotalRows(), issues);
        }
        batch.setReportPath(out.toAbsolutePath().toString());
        batchRepo.save(batch);
        return out.toAbsolutePath().toString();
    }

    public Path reportPath(Long batchId) {
        ImportBatch b = batch(batchId);
        if (b.getReportPath() == null) return null;
        Path p = Paths.get(b.getReportPath());
        return Files.exists(p) ? p : null;
    }

    // ==================== 修正 ====================

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> fix(Long batchId, int rowNo, String field, String value) throws Exception {
        ImportBatch owner = batchRepo.findByIdForUpdate(batchId)
                .orElseThrow(() -> new IllegalArgumentException("批次不存在：" + batchId));
        if ("imported".equals(owner.getStatus())) {
            throw new IllegalStateException("该批次已入库，数据池内容只读；如需修改请重新上传修正版形成新批次");
        }
        StagingRow sr = rowRepo.findByBatchIdAndRowNo(batchId, rowNo);
        if (sr == null) throw new IllegalArgumentException("第 " + rowNo + " 行不存在（批次 " + batchId + "）");
        Map<String, String> data = mapper.readValue(sr.getDataJson(), new TypeReference<Map<String, String>>() {});
        String old = data.get(field);
        data.put(field, value);
        sr.setDataJson(mapper.writeValueAsString(data));
        rowRepo.save(sr);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("rowNo", rowNo);
        res.put("field", field);
        res.put("oldValue", old);
        res.put("newValue", value);
        res.put("fixed", true);
        return res;
    }

    // ==================== 确认入库 ====================

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> promote(Long batchId) throws Exception {
        ImportBatch batch = batchRepo.findByIdForUpdate(batchId)
                .orElseThrow(() -> new IllegalArgumentException("批次不存在：" + batchId));
        if ("imported".equals(batch.getStatus())) {
            throw new IllegalStateException("该批次已入库，不能重复入库");
        }
        RulePackService.Pack pack = rulePackService.pack(batch.getTemplateCode());
        List<StagingRow> srows = rowRepo.findByBatchIdOrderByRowNo(batchId);

        List<Map<String, String>> rows = new ArrayList<>();
        for (StagingRow sr : srows) {
            rows.add(mapper.readValue(sr.getDataJson(), new TypeReference<Map<String, String>>() {}));
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("batchId", batchId);
        res.put("batchNo", batch.getBatchNo());
        res.put("templateCode", batch.getTemplateCode());
        res.put("templateName", pack.template.getTemplateName());

        if (ledgerTableService.isEquipmentTemplate(batch.getTemplateCode())) {
            // ===== 设备主数据：写入 equipment 专表（与设备查询页共用）=====
            int inserted = 0, updated = 0, skipped = 0;
            List<String> errors = new ArrayList<>();
            for (StagingRow sr : srows) {
                Map<String, String> data = mapper.readValue(sr.getDataJson(), new TypeReference<Map<String, String>>() {});
                String code = data.getOrDefault("设备编码", "").trim();
                if (code.isEmpty()) {
                    skipped++;
                    continue;
                }
                try {
                    Optional<Equipment> exist = equipmentRepo.findByEquipmentCode(code);
                    Equipment e = exist.orElseGet(Equipment::new);
                    Map<String, String> diff = new LinkedHashMap<>();
                    applyFields(e, data, diff);
                    equipmentRepo.save(e);

                    ImportLog log = new ImportLog();
                    log.setBatchId(batchId);
                    log.setRowNo(sr.getRowNo());
                    log.setAction(exist.isPresent() ? "update" : "insert");
                    log.setEquipmentCode(code);
                    log.setDiffJson(mapper.writeValueAsString(diff));
                    log.setCreatedAt(LocalDateTime.now());
                    logRepo.save(log);

                    if (exist.isPresent()) updated++;
                    else inserted++;
                } catch (Exception ex) {
                    skipped++;
                    errors.add("第 " + sr.getRowNo() + " 行：" + ex.getMessage());
                }
            }
            res.put("target", "equipment（设备主数据专表）");
            res.put("inserted", inserted);
            res.put("updated", updated);
            res.put("skipped", skipped);
            res.put("errors", errors.size() > 20 ? errors.subList(0, 20) : errors);
            if (inserted + updated == 0 && skipped > 0) {
                res.put("message", "所有 " + skipped + " 行都缺少「设备编码」，未写入设备主数据表。");
            }
        } else {
            // ===== 其他台账：写入各自的专表 tpl_xxx =====
            String table = ledgerTableService.tableName(batch.getTemplateCode());
            int written = ledgerTableService.importRows(batchId, batch.getTemplateCode(), rows);
            String bizKeyField = ledgerTableService.bizKeyField(pack);
            for (StagingRow sr : srows) {
                Map<String, String> data = mapper.readValue(sr.getDataJson(), new TypeReference<Map<String, String>>() {});
                ImportLog log = new ImportLog();
                log.setBatchId(batchId);
                log.setRowNo(sr.getRowNo());
                log.setAction("insert");
                log.setEquipmentCode(bizKeyField == null ? null : data.get(bizKeyField));
                log.setCreatedAt(LocalDateTime.now());
                logRepo.save(log);
            }
            res.put("target", table + "（" + pack.template.getTemplateName() + " 专表）");
            res.put("inserted", written);
            res.put("updated", 0);
            res.put("skipped", Math.max(0, srows.size() - written));
            res.put("errors", Collections.emptyList());
            res.put("message", "已写入专表 " + table + "，共 " + written + " 行");
        }

        batch.setStatus("imported");
        batch.setUpdatedAt(LocalDateTime.now());
        batchRepo.save(batch);
        return res;
    }

    /** 把规范字段名映射到设备实体字段（自动类型转换） */
    private void applyFields(Equipment e, Map<String, String> data, Map<String, String> diff) {
        for (Map.Entry<String, String> en : EQUIPMENT_FIELD_MAP.entrySet()) {
            String cn = en.getKey();
            String field = en.getValue();
            String v = data.get(cn);
            if (v == null || v.isBlank()) continue;
            try {
                switch (field) {
                    case "equipmentCode" -> e.setEquipmentCode(v);
                    case "equipmentName" -> e.setEquipmentName(v);
                    case "erpCode" -> e.setErpCode(v);
                    case "specialty" -> e.setSpecialty(v);
                    case "tagNumber" -> e.setTagNumber(v);
                    case "grade" -> e.setGrade(v);
                    case "categoryCode" -> e.setCategoryCode(v);
                    case "funcLocationCode" -> e.setFuncLocationCode(v);
                    case "plannerGroupCode" -> e.setPlannerGroupCode(v);
                    case "status" -> e.setStatus(v);
                    case "techStatus" -> e.setTechStatus(v);
                    case "isSpecial" -> e.setIsSpecial(v);
                    case "isHighRiskPump" -> e.setIsHighRiskPump(v);
                    case "companyCode" -> e.setCompanyCode(v);
                    case "costCenterCode" -> e.setCostCenterCode(v);
                    case "parentCode" -> e.setParentCode(v);
                    case "weight" -> e.setWeight(new BigDecimal(v.replace(",", "")));
                    case "weightUnit" -> e.setWeightUnit(v);
                    case "dimension" -> e.setDimension(v);
                    case "commissionDate" -> e.setCommissionDate(parseDate(v));
                    case "purchaseAmount" -> e.setPurchaseAmount(new BigDecimal(v.replace(",", "")));
                    case "purchaseDate" -> e.setPurchaseDate(parseDate(v));
                    case "manufacturer" -> e.setManufacturer(v);
                    case "manufacturerCountry" -> e.setManufacturerCountry(v);
                    case "specModel" -> e.setSpecModel(v);
                    case "manufactureYear" -> e.setManufactureYear(Integer.parseInt(v.replace(".0", "")));
                    case "manufactureMonth" -> e.setManufactureMonth(Integer.parseInt(v.replace(".0", "")));
                    case "factoryNumber" -> e.setFactoryNumber(v);
                    case "seller" -> e.setSeller(v);
                    case "assetCode" -> e.setAssetCode(v);
                    case "depreciationYears" -> e.setDepreciationYears(Integer.parseInt(v.replace(".0", "")));
                    case "repairUnitCode" -> e.setRepairUnitCode(v);
                    case "wbsCode" -> e.setWbsCode(v);
                    case "installDate" -> e.setInstallDate(parseDate(v));
                    case "installLocation" -> e.setInstallLocation(v);
                    case "installUnit" -> e.setInstallUnit(v);
                    case "plantAreaCode" -> e.setPlantAreaCode(v);
                    case "designUnit" -> e.setDesignUnit(v);
                    default -> { }
                }
                diff.put(cn, v);
            } catch (Exception ignored) {
            }
        }
    }

    private LocalDate parseDate(String v) {
        String s = v.trim().replace("/", "-").replace(".", "-");
        String[] parts = s.split("-");
        try {
            if (parts.length >= 3) {
                return LocalDate.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
            }
            if (parts.length == 2) {
                return LocalDate.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), 1);
            }
            if (s.matches("^\\d{8}$")) {
                return LocalDate.of(Integer.parseInt(s.substring(0, 4)), Integer.parseInt(s.substring(4, 6)), Integer.parseInt(s.substring(6, 8)));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    // ==================== 留痕与统计 ====================

    public List<ImportLog> logs(Long batchId) {
        return batchId == null ? logRepo.findTop200ByOrderByIdDesc() : logRepo.findByBatchIdOrderByIdAsc(batchId);
    }

    public Map<String, Object> dashboard() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<ImportBatch> bs = batchRepo.findTop50ByOrderByIdDesc();
        m.put("batchCount", bs.size());
        m.put("totalRows", bs.stream().mapToInt(b -> b.getTotalRows() == null ? 0 : b.getTotalRows()).sum());
        m.put("problemCount", bs.stream().mapToInt(b -> b.getProblemCount() == null ? 0 : b.getProblemCount()).sum());
        m.put("importedCount", bs.stream().filter(b -> "imported".equals(b.getStatus())).count());
        m.put("equipmentCount", equipmentRepo.count());
        m.put("recentBatches", bs.size() > 5 ? bs.subList(0, 5) : bs);
        return m;
    }

    // ==================== 模板与规则（供前端/智能体使用） ====================

    public List<Map<String, Object>> templates() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RulePackTemplate t : rulePackService.templates()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("templateCode", t.getTemplateCode());
            m.put("templateName", t.getTemplateName());
            m.put("category", t.getCategory());
            m.put("fieldCount", t.getFieldCount());
            m.put("dictCount", t.getDictCount());
            m.put("relationCount", t.getRelationCount());
            m.put("conditionCount", t.getConditionCount());
            m.put("specialCount", t.getSpecialCount());
            m.put("defaultSheet", t.getDefaultSheet());
            out.add(m);
        }
        return out;
    }

    /** 某模板的完整规则包（字段/字典/关联/条件/特殊） */
    public Map<String, Object> rulePack(String templateCode) {
        RulePackService.Pack p = rulePackService.pack(templateCode);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("templateCode", p.template.getTemplateCode());
        m.put("templateName", p.template.getTemplateName());
        m.put("category", p.template.getCategory());
        m.put("headerRow", p.template.getHeaderRow());
        m.put("dataStartRow", p.template.getDataStartRow());

        List<Map<String, Object>> fields = new ArrayList<>();
        for (com.example.equipment.rulepack.entity.RulePackField f : p.fields) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("id", f.getId());
            x.put("fieldId", f.getId());
            x.put("fieldUid", f.getFieldUid());
            x.put("name", f.getName());
            x.put("nameNorm", f.getNameNorm());
            x.put("dataType", f.getDataType());
            x.put("required", f.getRequired() != null && f.getRequired() == 1);
            x.put("unique", f.getUniqueFlag() != null && f.getUniqueFlag() == 1);
            x.put("maxLength", f.getMaxLength());
            x.put("regex", f.getRegex());
            x.put("allowMultiple", f.getAllowMultiple() != null && f.getAllowMultiple() == 1);
            x.put("formatRule", f.getFormatRule());
            x.put("ruleDescription", f.getRuleDescription());
            x.put("fieldDescription", f.getFieldDescription());
            x.put("dictValues", p.dictByField.get(f.getNameNorm()) == null ? 0 : p.dictByField.get(f.getNameNorm()).size());
            fields.add(x);
        }
        m.put("fields", fields);
        m.put("dictTotal", p.dictByField.values().stream().mapToInt(Set::size).sum());
        m.put("relations", p.relations);
        m.put("conditions", p.conditions);
        m.put("specials", p.specials);
        m.put("globals", p.globalsRaw);
        return m;
    }

    /** 参考主数据域大小（关联校验可用性） */
    public Map<String, Integer> refDomains() {
        return refValueService.domainSizes();
    }

    /** 为所有模板创建专表（49 类台账各自的正式表） */
    public Map<String, Object> initTables() {
        return ledgerTableService.ensureAll();
    }

    /** 查看某模板专表里已入库的数据 */
    public Map<String, Object> records(String templateCode, int page, int size) {
        return ledgerTableService.records(templateCode, page, size);
    }

    /** 专表信息 */
    public Map<String, Object> tableInfo(String templateCode) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("templateCode", templateCode);
        m.put("tableName", ledgerTableService.tableName(templateCode));
        m.put("isEquipmentTemplate", ledgerTableService.isEquipmentTemplate(templateCode));
        m.put("exists", ledgerTableService.isEquipmentTemplate(templateCode)
                || ledgerTableService.tableExists(ledgerTableService.tableName(templateCode)));
        return m;
    }

    /** 某模板的字典值明细（按字段） */
    public Map<String, Object> dicts(String templateCode, String fieldName) {
        RulePackService.Pack p = rulePackService.pack(templateCode);
        Map<String, Object> m = new LinkedHashMap<>();
        if (fieldName != null && !fieldName.isBlank()) {
            m.put("field", fieldName);
            m.put("values", p.dictByField.getOrDefault(fieldName, Collections.emptySet()));
            List<Map<String, Object>> items = new ArrayList<>();
            for (RulePackDict d : dictRepo.findByTemplateCodeAndFieldName(templateCode, fieldName)) {
                if (d.getEnabled() != null && d.getEnabled() != 1) continue;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", d.getId());
                item.put("value", d.getAllowedValue());
                item.put("fieldName", d.getFieldName());
                items.add(item);
            }
            m.put("items", items);
        } else {
            m.put("dictByField", p.dictByField);
        }
        return m;
    }

    // ==================== 模板与规则的增删改 ====================

    /**
     * 采纳模板草案：用草案内容建模板，然后用原始文件重新解析入库
     *
     * 这是"大模型推断 → 用户修改 → 确认"链路的最后一环。
     */
    @Transactional
    public Map<String, Object> adoptDraft(Long draftId) throws Exception {
        TemplateDraft d = templateDraftService.get(draftId);
        if (!"pending".equals(d.getStatus())) {
            throw new IllegalStateException("草案已处理（" + d.getStatus() + "），不能重复采纳");
        }
        if (d.getStoredPath() == null || !new java.io.File(d.getStoredPath()).exists()) {
            throw new IllegalStateException("草案关联的原始文件已丢失，请重新上传");
        }

        String code = d.getCode();
        if (code == null || code.isBlank()) {
            code = "TMP-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        }
        // 编码冲突时自动加后缀，避免覆盖已有模板
        if (rulePackService.template(code).isPresent()) {
            code = code + "-" + System.currentTimeMillis() % 10000;
        }

        List<Map<String, Object>> fields = mapper.readValue(
                d.getFieldsJson() == null ? "[]" : d.getFieldsJson(),
                new TypeReference<List<Map<String, Object>>>() {});

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("templateCode", code);
        body.put("templateName", d.getName());
        body.put("category", d.getCategory());
        body.put("fields", fields);
        createTemplate(body);

        // 草案里建议的规则 → 转成 rule_pack_condition（regex/required 类）
        List<Map<String, Object>> rules = mapper.readValue(
                d.getRulesJson() == null ? "[]" : d.getRulesJson(),
                new TypeReference<List<Map<String, Object>>>() {});
        applyDraftRules(code, rules);

        // 建映射：原始表头 → 模板字段名。草案里每个字段都带 sourceHeader，
        // 这样英文表头(EQP_NO)才能对上中文字段(设备编码)，否则入库后校验全对不上。
        Map<String, String> headerToField = new LinkedHashMap<>();
        for (Map<String, Object> f : fields) {
            String fieldName = str(f.get("name"));
            String srcHeader = str(f.get("sourceHeader"));
            if (fieldName == null || fieldName.isBlank()) continue;
            if (srcHeader != null && !srcHeader.isBlank()) {
                headerToField.put(ExcelService.normField(srcHeader), fieldName);
            }
            // 字段名自身也放进去，兼容表头本来就是中文的情况
            headerToField.putIfAbsent(ExcelService.normField(fieldName), fieldName);
        }

        // 用原始文件重新解析并入库（解析后按映射把 key 转成模板字段名）
        Map<String, Object> uploaded = remapUpload(
                new java.io.File(d.getStoredPath()), d.getFileName(), code, headerToField);

        templateDraftService.markAdopted(draftId, code);

        Map<String, Object> res = new LinkedHashMap<>(uploaded);
        res.put("draftId", draftId);
        res.put("templateCode", code);
        res.put("message", "已采纳草案并创建模板 " + code + "，文件已重新解析入库");
        return res;
    }

    /**
     * 解析文件并按"表头→字段名"映射重写行的 key，然后再走正常入库流程
     *
     * 场景：草案来自 ERP 英文表头文件，模板字段是中文名。
     * 不映射的话数据池里的 key 全是 EQP_NO，校验时找不到"设备编码"。
     */
    private Map<String, Object> remapUpload(java.io.File saved, String original, String templateCode,
                                            Map<String, String> headerToField) throws Exception {
        ExcelService.Parsed parsed;
        try (InputStream in = new FileInputStream(saved)) {
            parsed = excelService.parse(in, rulePackService.allFieldNames());
        }
        // 表头也要一并换掉：校验前的「表头完整性预检」拿 batch.headers 去比字段名，
        // 表头还留着英文的话，会把所有必填列都判成"缺列"。
        List<String> mappedHeaders = new ArrayList<>();
        for (String h : parsed.headers) {
            String target = headerToField.get(ExcelService.normField(h));
            mappedHeaders.add(target != null ? target : ExcelService.normField(h));
        }
        parsed.headers = mappedHeaders;
        log.info("采纳草案重新入库：表头 {} 列已按映射转成模板字段名，映射表 {} 条", mappedHeaders.size(), headerToField.size());

        // 重写每一行的 key
        for (Map<String, String> row : parsed.rows) {
            Map<String, String> mapped = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : row.entrySet()) {
                String k = e.getKey();
                if ("__row_no__".equals(k)) {
                    mapped.put(k, e.getValue());
                    continue;
                }
                String target = headerToField.get(ExcelService.normField(k));
                mapped.put(target != null ? target : k, e.getValue());
            }
            row.clear();
            row.putAll(mapped);
        }
        return persistParsed(parsed, original, templateCode);
    }

    /** 把已解析的结果落成批次 + 数据池（供 remapUpload 复用） */
    private Map<String, Object> persistParsed(ExcelService.Parsed parsed, String original,
                                              String templateCode) throws Exception {
        RulePackTemplate tpl = rulePackService.template(templateCode)
                .orElseThrow(() -> new IllegalArgumentException("模板不存在：" + templateCode));

        String batchNo = newBatchNo();
        ImportBatch batch = new ImportBatch();
        batch.setBatchNo(batchNo);
        batch.setFileName(original);
        batch.setTemplateCode(tpl.getTemplateCode());
        batch.setTotalRows(parsed.rows.size());
        batch.setProblemCount(0);
        batch.setStatus("parsed");
        batch.setHeadersJson(mapper.writeValueAsString(parsed.headers));
        batch.setCreatedAt(LocalDateTime.now());
        batch.setUpdatedAt(LocalDateTime.now());
        batchRepo.save(batch);
        StandardizeService.Result standardized = standardizeService.apply(parsed.rows, rulePackService.pack(templateCode));
        saveStandardizeLogs(batch.getId(), standardized);

        List<StagingRow> rows = new ArrayList<>();
        for (Map<String, String> r : parsed.rows) {
            StagingRow sr = new StagingRow();
            sr.setBatchId(batch.getId());
            sr.setRowNo(Integer.parseInt(r.getOrDefault("__row_no__", "0")));
            sr.setDataJson(mapper.writeValueAsString(r));
            sr.setCheckStatus("unchecked");
            sr.setIssueCount(0);
            rows.add(sr);
        }
        rowRepo.saveAll(rows);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("batchId", batch.getId());
        res.put("batchNo", batchNo);
        res.put("fileName", original);
        res.put("templateCode", tpl.getTemplateCode());
        res.put("templateName", tpl.getTemplateName());
        res.put("category", tpl.getCategory());
        res.put("totalRows", parsed.rows.size());
        res.put("headers", parsed.headers);
        res.put("headerRowIndex", parsed.headerRowIndex + 1);
        // 重映射后行的 key 已是字段名，用首行数据算命中更准确
        int hit = 0;
        if (!parsed.rows.isEmpty()) {
            Set<String> keys = parsed.rows.get(0).keySet();
            for (RulePackField f : rulePackService.pack(tpl.getTemplateCode()).fields) {
                if (f.getNameNorm() != null && keys.contains(f.getNameNorm())) hit++;
            }
        }
        res.put("matchedFields", hit);
        res.put("fieldCount", tpl.getFieldCount());
        res.put("dictCount", tpl.getDictCount());
        res.put("standardizedCount", standardized.changes.size());
        res.put("standardizedRows", standardized.changes.stream().map(c -> c.rowNo).distinct().count());
        res.put("standardizeByRule", standardized.byRule());
        autoValidateIfSmall(batch, res);
        return res;
    }

    /** 把草案规则写入规则包（目前支持 required / regex 两类，其余类型仅记录说明） */
    private void applyDraftRules(String templateCode, List<Map<String, Object>> rules) {
        if (rules == null || rules.isEmpty()) return;
        List<RulePackField> fields = fieldRepo.findByTemplateCodeOrderBySortNoAsc(templateCode);
        Map<String, RulePackField> byName = new LinkedHashMap<>();
        for (RulePackField f : fields) byName.put(f.getNameNorm(), f);

        for (Map<String, Object> r : rules) {
            String fieldName = str(r.get("field"));
            RulePackField f = byName.get(fieldName);
            if (f == null) continue;
            String ruleType = str(r.getOrDefault("ruleType", "required"));
            String param = str(r.get("param"));

            if ("regex".equalsIgnoreCase(ruleType) && param != null && !param.isBlank()) {
                f.setRegex(param);
                f.setFormatRule(str(r.get("message")));
                fieldRepo.save(f);
            } else if ("required".equalsIgnoreCase(ruleType) && f.getRequired() != 1) {
                f.setRequired(1);
                if (!f.getName().endsWith("*")) f.setName(f.getName() + "*");
                fieldRepo.save(f);
            }
        }
        rulePackService.evict(templateCode);
    }

    /** 新建模板（字段可一并创建） */
    @Transactional
    public Map<String, Object> createTemplate(Map<String, Object> body) {
        String code = str(body.get("templateCode"));
        if (code == null || code.isBlank()) {
            code = "TMP-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        }
        if (rulePackService.template(code).isPresent()) {
            throw new IllegalArgumentException("模板编码已存在：" + code);
        }
        String name = str(body.getOrDefault("templateName", "新建模板"));
        String category = str(body.getOrDefault("category", "自定义"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fields = (List<Map<String, Object>>) body.getOrDefault("fields", new ArrayList<>());

        RulePackTemplate tpl = new RulePackTemplate();
        tpl.setTemplateCode(code);
        tpl.setTemplateName(name);
        tpl.setCategory(category);
        tpl.setDefaultSheet(name);
        tpl.setHeaderRow(1);
        tpl.setDataStartRow(2);
        tpl.setFieldCount(fields.size());
        tpl.setDictCount(0);
        tpl.setRelationCount(0);
        tpl.setConditionCount(0);
        tpl.setSpecialCount(0);
        tpl.setSourceId("MANUAL");
        templateRepo2.save(tpl);

        int i = 0, dicts = 0;
        for (Map<String, Object> f : fields) {
            dicts += insertField(code, ++i, f);
        }
        tpl.setFieldCount(i);
        tpl.setDictCount(dicts);
        templateRepo2.save(tpl);
        rulePackService.evict(code);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("templateCode", code);
        res.put("templateName", name);
        res.put("fieldCount", i);
        res.put("dictCount", dicts);
        return res;
    }

    private int insertField(String templateCode, int sortNo, Map<String, Object> f) {
        String name = str(f.get("name"));
        if (name == null || name.isBlank()) throw new IllegalArgumentException("字段名不能为空");
        boolean required = Boolean.TRUE.equals(f.get("required"));
        RulePackField rf = new RulePackField();
        rf.setFieldUid(UUID.randomUUID().toString());
        rf.setTemplateCode(templateCode);
        rf.setName(name + (required ? "*" : ""));
        rf.setNameNorm(name);
        rf.setDataType(str(f.getOrDefault("dataType", "text")));
        rf.setRequired(required ? 1 : 0);
        rf.setUniqueFlag(Boolean.TRUE.equals(f.get("unique")) ? 1 : 0);
        Object ml = f.get("maxLength");
        rf.setMaxLength(ml == null ? null : Integer.parseInt(String.valueOf(ml)));
        rf.setRegex(str(f.get("regex")));
        rf.setAllowMultiple(Boolean.TRUE.equals(f.get("allowMultiple")) ? 1 : 0);
        rf.setFormatRule(str(f.get("formatRule")));
        rf.setRuleDescription(str(f.get("ruleDescription")));
        rf.setFieldDescription(str(f.get("fieldDescription")));
        rf.setEnabled(1);
        rf.setSortNo(sortNo);
        rf.setColumnName("f" + sortNo);
        fieldRepo.save(rf);

        int n = 0;
        Object dv = f.get("dictValues");
        if (dv instanceof List<?> list) {
            for (Object v : list) {
                RulePackDict d = new RulePackDict();
                d.setTemplateCode(templateCode);
                d.setFieldUid(rf.getFieldUid());
                d.setFieldName(name);
                d.setAllowedValue(String.valueOf(v));
                d.setNote("手工维护");
                d.setEnabled(1);
                dictRepo.save(d);
                n++;
            }
        }
        return n;
    }

    /** 更新模板基本信息 */
    @Transactional
    public Map<String, Object> updateTemplate(String code, Map<String, Object> body) {
        RulePackTemplate tpl = templateRepo2.findByTemplateCode(code)
                .orElseThrow(() -> new IllegalArgumentException("模板不存在：" + code));
        if (body.get("templateName") != null) tpl.setTemplateName(str(body.get("templateName")));
        if (body.get("category") != null) tpl.setCategory(str(body.get("category")));
        if (body.get("defaultSheet") != null) tpl.setDefaultSheet(str(body.get("defaultSheet")));
        templateRepo2.save(tpl);
        rulePackService.evict(code);
        return Map.of("templateCode", code, "templateName", tpl.getTemplateName());
    }

    /** 删除模板（连同字段/字典） */
    @Transactional
    public Map<String, Object> deleteTemplate(String code) {
        RulePackTemplate tpl = templateRepo2.findByTemplateCode(code)
                .orElseThrow(() -> new IllegalArgumentException("模板不存在：" + code));
        for (RulePackField f : fieldRepo.findByTemplateCodeOrderBySortNoAsc(code)) {
            dictRepo.deleteAll(dictRepo.findByTemplateCodeAndFieldName(code, f.getNameNorm()));
            fieldRepo.delete(f);
        }
        templateRepo2.delete(tpl);
        rulePackService.evict(code);
        return Map.of("deleted", code);
    }

    /** 新增字段 */
    @Transactional
    public Map<String, Object> addField(String code, Map<String, Object> body) {
        rulePackService.template(code).orElseThrow(() -> new IllegalArgumentException("模板不存在：" + code));
        int next = fieldRepo.findByTemplateCodeOrderBySortNoAsc(code).size() + 1;
        int dicts = insertField(code, next, body);
        RulePackTemplate tpl = templateRepo2.findByTemplateCode(code).orElseThrow();
        tpl.setFieldCount(next);
        tpl.setDictCount((tpl.getDictCount() == null ? 0 : tpl.getDictCount()) + dicts);
        templateRepo2.save(tpl);
        rulePackService.evict(code);
        return Map.of("templateCode", code, "fieldCount", next, "dictCount", dicts);
    }

    /** 更新字段 */
    @Transactional
    public Map<String, Object> updateField(Long fieldId, Map<String, Object> body) {
        RulePackField f = fieldRepo.findById(fieldId)
                .orElseThrow(() -> new IllegalArgumentException("字段不存在：" + fieldId));
        if (body.get("name") != null) {
            String name = str(body.get("name"));
            f.setNameNorm(name);
            f.setName(name + (f.getRequired() != null && f.getRequired() == 1 ? "*" : ""));
        }
        if (body.get("dataType") != null) f.setDataType(str(body.get("dataType")));
        if (body.get("required") != null) {
            boolean req = Boolean.TRUE.equals(body.get("required"));
            f.setRequired(req ? 1 : 0);
            String base = f.getNameNorm() == null ? f.getName() : f.getNameNorm();
            f.setName(base + (req ? "*" : ""));
        }
        if (body.get("unique") != null) f.setUniqueFlag(Boolean.TRUE.equals(body.get("unique")) ? 1 : 0);
        if (body.get("maxLength") != null) {
            Object ml = body.get("maxLength");
            f.setMaxLength(ml == null || String.valueOf(ml).isBlank() ? null : Integer.parseInt(String.valueOf(ml)));
        }
        if (body.get("regex") != null) f.setRegex(str(body.get("regex")));
        if (body.get("ruleDescription") != null) f.setRuleDescription(str(body.get("ruleDescription")));
        if (body.get("fieldDescription") != null) f.setFieldDescription(str(body.get("fieldDescription")));
        fieldRepo.save(f);
        rulePackService.evict(f.getTemplateCode());
        return Map.of("fieldId", fieldId, "name", f.getNameNorm());
    }

    /** 删除字段 */
    @Transactional
    public Map<String, Object> deleteField(Long fieldId) {
        RulePackField f = fieldRepo.findById(fieldId)
                .orElseThrow(() -> new IllegalArgumentException("字段不存在：" + fieldId));
        String code = f.getTemplateCode();
        dictRepo.deleteAll(dictRepo.findByTemplateCodeAndFieldName(code, f.getNameNorm()));
        fieldRepo.delete(f);
        RulePackTemplate tpl = templateRepo2.findByTemplateCode(code).orElse(null);
        if (tpl != null) {
            int left = fieldRepo.findByTemplateCodeOrderBySortNoAsc(code).size();
            tpl.setFieldCount(left);
            templateRepo2.save(tpl);
        }
        rulePackService.evict(code);
        return Map.of("deleted", fieldId, "remaining", tpl == null ? 0 : tpl.getFieldCount());
    }

    /** 给字段加字典值 */
    @Transactional
    public Map<String, Object> addDict(String code, String fieldName, String value) {
        RulePackField f = rulePackService.pack(code).fieldByName(fieldName);
        RulePackDict d = new RulePackDict();
        d.setTemplateCode(code);
        d.setFieldUid(f == null ? null : f.getFieldUid());
        d.setFieldName(fieldName);
        d.setAllowedValue(value);
        d.setNote("手工维护");
        d.setEnabled(1);
        dictRepo.save(d);
        rulePackService.evict(code);
        return Map.of("field", fieldName, "value", value);
    }

    /** 删除字典值 */
    @Transactional
    public Map<String, Object> deleteDict(Long dictId) {
        RulePackDict d = dictRepo.findById(dictId)
                .orElseThrow(() -> new IllegalArgumentException("字典值不存在：" + dictId));
        dictRepo.delete(d);
        rulePackService.evict(d.getTemplateCode());
        return Map.of("deleted", dictId);
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    // ==================== 按模板管理数据（跨批次） ====================

    /** 各模板的数据概况：批次数、行数、问题数 */
    public List<Map<String, Object>> templateOverview() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RulePackTemplate t : rulePackService.templates()) {
            String code = t.getTemplateCode();
            List<ImportBatch> bs = batchRepo.findByTemplateCodeOrderByIdDesc(code);
            if (bs.isEmpty()) continue;
            List<Long> ids = new ArrayList<>();
            for (ImportBatch b : bs) ids.add(b.getId());
            long rows = rowRepo.countByBatchIdIn(ids);
            long issues = issueRepo.countByBatchIdIn(ids);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("templateCode", code);
            m.put("templateName", t.getTemplateName());
            m.put("category", t.getCategory());
            m.put("batchCount", bs.size());
            m.put("rowCount", rows);
            m.put("issueCount", issues);
            out.add(m);
        }
        return out;
    }

    /** 某模板下的数据（跨批次分页） */
    public Map<String, Object> templateData(String templateCode, int page, int size, boolean onlyProblem) {
        List<ImportBatch> bs = batchRepo.findByTemplateCodeOrderByIdDesc(templateCode);
        if (bs.isEmpty()) {
            return Map.of("total", 0, "content", Collections.emptyList(), "batchCount", 0);
        }
        Map<Long, String> batchNo = new LinkedHashMap<>();
        List<Long> ids = new ArrayList<>();
        for (ImportBatch b : bs) {
            ids.add(b.getId());
            batchNo.put(b.getId(), b.getBatchNo());
        }

        Pageable pageable = PageRequest.of(Math.max(0, page - 1), size);
        org.springframework.data.domain.Page<StagingRow> p = onlyProblem
                ? rowRepo.findByBatchIdInAndCheckStatusOrderByBatchIdAscRowNoAsc(ids, "error", pageable)
                : rowRepo.findByBatchIdInOrderByBatchIdAscRowNoAsc(ids, pageable);

        List<Map<String, Object>> content = new ArrayList<>();
        for (StagingRow r : p.getContent()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("batchId", r.getBatchId());
            m.put("batchNo", batchNo.get(r.getBatchId()));
            m.put("rowNo", r.getRowNo());
            m.put("checkStatus", r.getCheckStatus());
            m.put("issueCount", r.getIssueCount() == null ? 0 : r.getIssueCount());
            try {
                m.put("data", mapper.readValue(r.getDataJson(), new TypeReference<Map<String, String>>() {}));
            } catch (Exception e) {
                m.put("data", Collections.emptyMap());
            }
            content.add(m);
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("templateCode", templateCode);
        res.put("total", p.getTotalElements());
        res.put("batchCount", bs.size());
        res.put("content", content);
        // 辅助列（exclude_fields 特殊规则，如"备注"）只用于定位表头、不采集不入池，字段清单里同样不出现
        RulePackService.Pack pk = rulePackService.pack(templateCode);
        res.put("fields", pk.fields.stream()
                .filter(f -> !pk.excludedFields.contains(f.getNameNorm()))
                .map(com.example.equipment.rulepack.entity.RulePackField::getNameNorm).toList());
        return res;
    }

    /** 校验某模板下的全部数据（跨批次） */
    @Transactional
    public Map<String, Object> validateTemplate(String templateCode) {
        List<ImportBatch> listed = batchRepo.findByTemplateCodeOrderByIdDesc(templateCode);
        if (listed.isEmpty()) throw new IllegalArgumentException("模板「" + templateCode + "」下没有数据");

        // 与批次删除共用行锁：先按固定顺序锁定全部目标，再读取任何暂存行，避免删除后继续使用陈旧实体。
        List<ImportBatch> bs = new ArrayList<>();
        listed.stream().map(ImportBatch::getId).sorted().forEach(id -> {
            ImportBatch locked = batchRepo.findByIdForUpdate(id)
                    .orElseThrow(() -> new IllegalArgumentException("批次已删除，请刷新后重试：" + id));
            if (!templateCode.equals(locked.getTemplateCode())) {
                throw new IllegalArgumentException("批次已切换模板，请刷新后重试：" + id);
            }
            bs.add(locked);
        });
        bs.sort(Comparator.comparing(ImportBatch::getId).reversed());

        int totalRows = 0, totalIssues = 0, errorRows = 0;
        List<Map<String, Object>> perBatch = new ArrayList<>();

        for (ImportBatch b : bs) {
            List<StagingRow> srows = rowRepo.findByBatchIdOrderByRowNo(b.getId());
            List<Map<String, String>> rows = new ArrayList<>();
            for (StagingRow sr : srows) {
                try {
                    rows.add(mapper.readValue(sr.getDataJson(), new TypeReference<Map<String, String>>() {}));
                } catch (Exception e) {
                    rows.add(new LinkedHashMap<>());
                }
            }
            List<String> headers = new ArrayList<>();
            if (b.getHeadersJson() != null) {
                try {
                    headers = mapper.readValue(b.getHeadersJson(), new TypeReference<List<String>>() {});
                } catch (Exception ignored) {
                }
            }
            issueRepo.deleteByBatchId(b.getId());
            RuleEngineV2.Result r = ruleEngineV2.validate(b.getId(), rows, templateCode, headers);
            issueRepo.saveAll(r.issues);

            Map<Integer, Integer> perRow = new HashMap<>();
            for (StagingIssue i : r.issues) {
                if (i.getRowNo() != null && i.getRowNo() > 0) perRow.merge(i.getRowNo(), 1, Integer::sum);
            }
            for (StagingRow sr : srows) {
                int c = perRow.getOrDefault(sr.getRowNo(), 0);
                sr.setIssueCount(c);
                sr.setCheckStatus(c > 0 ? "error" : "ok");
            }
            rowRepo.saveAll(srows);

            b.setProblemCount(r.issues.size());
            b.setStatus("validated");
            b.setUpdatedAt(LocalDateTime.now());
            batchRepo.save(b);

            totalRows += srows.size();
            totalIssues += r.issues.size();
            errorRows += perRow.size();

            Map<String, Object> mb = new LinkedHashMap<>();
            mb.put("batchId", b.getId());
            mb.put("batchNo", b.getBatchNo());
            mb.put("rows", srows.size());
            mb.put("issues", r.issues.size());
            perBatch.add(mb);
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("templateCode", templateCode);
        res.put("batchCount", bs.size());
        res.put("totalRows", totalRows);
        res.put("problemCount", totalIssues);
        res.put("errorRows", errorRows);
        res.put("error", issueRepo.findByBatchIdIn(idsOf(bs)).stream().filter(i -> "错误".equals(i.getSeverity())).count());
        res.put("warning", issueRepo.findByBatchIdIn(idsOf(bs)).stream().filter(i -> "警告".equals(i.getSeverity())).count());
        res.put("perBatch", perBatch);
        return res;
    }

    private List<Long> idsOf(List<ImportBatch> bs) {
        List<Long> ids = new ArrayList<>();
        for (ImportBatch b : bs) ids.add(b.getId());
        return ids;
    }

    /** 某模板下的问题清单（跨批次分页） */
    public Map<String, Object> templateIssues(String templateCode, int page, int size, String severity) {
        List<ImportBatch> bs = batchRepo.findByTemplateCodeOrderByIdDesc(templateCode);
        if (bs.isEmpty()) return Map.of("total", 0, "content", Collections.emptyList());
        List<Long> ids = idsOf(bs);
        Map<Long, String> batchNo = new LinkedHashMap<>();
        for (ImportBatch b : bs) batchNo.put(b.getId(), b.getBatchNo());

        Pageable pageable = PageRequest.of(Math.max(0, page - 1), size);
        org.springframework.data.domain.Page<StagingIssue> p = (severity == null || severity.isBlank())
                ? issueRepo.findByBatchIdInOrderByBatchIdAscRowNoAscIdAsc(ids, pageable)
                : issueRepo.findByBatchIdInAndSeverityOrderByBatchIdAscRowNoAscIdAsc(ids, severity, pageable);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("total", p.getTotalElements());
        // 建立 (batchId#rowNo) → rowId 映射，便于前端按行修正
        Map<String, Long> rowIdMap = new HashMap<>();
        for (StagingRow r : rowRepo.findByBatchIdInOrderByBatchIdAscRowNoAsc(ids)) {
            rowIdMap.put(r.getBatchId() + "#" + r.getRowNo(), r.getId());
        }
        List<Map<String, Object>> content = new ArrayList<>();
        for (StagingIssue i : p.getContent()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", i.getId());
            m.put("batchId", i.getBatchId());
            m.put("batchNo", batchNo.get(i.getBatchId()));
            m.put("rowNo", i.getRowNo());
            m.put("rowId", rowIdMap.get(i.getBatchId() + "#" + i.getRowNo()));
            m.put("fieldName", i.getFieldName());
            m.put("ruleType", i.getRuleType());
            m.put("severity", i.getSeverity());
            m.put("message", i.getMessage());
            m.put("currentValue", i.getCurrentValue());
            content.add(m);
        }
        res.put("content", content);
        return res;
    }

    /** 修正某个数据行的字段值（按行ID，不依赖批次） */
    @Transactional
    public Map<String, Object> updateRowField(Long rowId, String fieldName, String value) {
        StagingRow r = rowRepo.findById(rowId)
                .orElseThrow(() -> new IllegalArgumentException("数据行不存在：" + rowId));
        final Long batchId = r.getBatchId();
        ImportBatch owner = batchRepo.findByIdForUpdate(batchId)
                .orElseThrow(() -> new IllegalArgumentException("批次不存在：" + batchId));
        if ("imported".equals(owner.getStatus())) {
            throw new IllegalStateException("该批次已入库，数据池内容只读；如需修改请重新上传修正版形成新批次");
        }
        // 锁定批次后刷新行，避免把锁前缓存的旧 JSON 覆盖到并发回填结果上。
        r = rowRepo.findById(rowId).orElseThrow(() -> new IllegalArgumentException("数据行不存在：" + rowId));
        if (entityManager != null) entityManager.refresh(r);
        Map<String, String> data;
        try {
            data = mapper.readValue(r.getDataJson(), new TypeReference<Map<String, String>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("数据行解析失败：" + e.getMessage());
        }
        data.put(fieldName, value == null ? "" : value);
        try {
            r.setDataJson(mapper.writeValueAsString(data));
        } catch (Exception e) {
            throw new IllegalStateException("保存失败：" + e.getMessage());
        }
        rowRepo.save(r);
        return Map.of("rowId", rowId, "field", fieldName, "value", value == null ? "" : value);
    }

    /** 入库某模板下的全部数据（跨批次） */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> promoteTemplate(String templateCode) throws Exception {
        List<ImportBatch> candidates = batchRepo.findByTemplateCodeOrderByIdDesc(templateCode);
        if (candidates.isEmpty()) throw new IllegalArgumentException("模板「" + templateCode + "」下没有数据");
        // 与单批次入库、线下回填共用锁；固定 ID 顺序避免批量请求之间形成死锁。
        List<ImportBatch> bs = new ArrayList<>();
        List<Long> batchIds = candidates.stream().map(ImportBatch::getId).sorted().toList();
        for (Long batchId : batchIds) {
            ImportBatch locked = batchRepo.findByIdForUpdate(batchId)
                    .orElseThrow(() -> new IllegalArgumentException("批次不存在：" + batchId));
            if (!"imported".equals(locked.getStatus())) bs.add(locked);
        }
        if (bs.isEmpty()) throw new IllegalStateException("该模板下没有待入库批次，已入库批次不会重复写入");
        List<StagingRow> srows = rowRepo.findByBatchIdInOrderByBatchIdAscRowNoAsc(idsOf(bs));

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("templateCode", templateCode);
        res.put("rowCount", srows.size());

        if (ledgerTableService.isEquipmentTemplate(templateCode)) {
            int inserted = 0, updated = 0, skipped = 0;
            for (StagingRow sr : srows) {
                Map<String, String> data = mapper.readValue(sr.getDataJson(), new TypeReference<Map<String, String>>() {});
                String code = data.getOrDefault("设备编码", "").trim();
                if (code.isEmpty()) {
                    skipped++;
                    continue;
                }
                Optional<Equipment> exist = equipmentRepo.findByEquipmentCode(code);
                Equipment e = exist.orElseGet(Equipment::new);
                applyFields(e, data, new LinkedHashMap<>());
                equipmentRepo.save(e);
                if (exist.isPresent()) updated++;
                else inserted++;
            }
            res.put("target", "equipment（设备主数据专表）");
            res.put("inserted", inserted);
            res.put("updated", updated);
            res.put("skipped", skipped);
        } else {
            List<Map<String, String>> rows = new ArrayList<>();
            for (StagingRow sr : srows) {
                Map<String, String> d = mapper.readValue(sr.getDataJson(), new TypeReference<Map<String, String>>() {});
                d.put("__batch_id__", String.valueOf(sr.getBatchId()));
                d.put("__row_no__", String.valueOf(sr.getRowNo()));
                rows.add(d);
            }
            String table = ledgerTableService.tableName(templateCode);
            int written = ledgerTableService.importRowsAuto(templateCode, rows);
            res.put("target", table + "（" + templateCode + " 专表）");
            res.put("inserted", written);
            res.put("updated", 0);
            res.put("skipped", Math.max(0, srows.size() - written));
        }

        for (ImportBatch b : bs) {
            b.setStatus("imported");
            b.setUpdatedAt(LocalDateTime.now());
            batchRepo.save(b);
        }
        return res;
    }

    @Transactional
    public LedgerRule toggleRule(Long ruleId, boolean enabled) {
        LedgerRule r = ruleRepo.findById(ruleId).orElseThrow(() -> new IllegalArgumentException("规则不存在"));
        r.setEnabled(enabled ? 1 : 0);
        return ruleRepo.save(r);
    }
}
