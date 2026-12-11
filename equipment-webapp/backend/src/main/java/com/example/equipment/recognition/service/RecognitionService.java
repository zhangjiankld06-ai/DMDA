package com.example.equipment.recognition.service;

import com.example.equipment.agent.DeepSeekClient;
import com.example.equipment.attachment.entity.Attachment;
import com.example.equipment.attachment.repository.AttachmentRepository;
import com.example.equipment.ledger.entity.ImportBatch;
import com.example.equipment.ledger.entity.StagingRow;
import com.example.equipment.ledger.repository.ImportBatchRepository;
import com.example.equipment.ledger.repository.StagingRowRepository;
import com.example.equipment.recognition.entity.RecognitionResult;
import com.example.equipment.recognition.repository.RecognitionResultRepository;
import com.example.equipment.platform.identity.PlatformIdentityProvider;
import com.example.equipment.platform.identity.PlatformUser;
import com.example.equipment.rulepack.entity.RulePackDict;
import com.example.equipment.rulepack.entity.RulePackField;
import com.example.equipment.rulepack.entity.RulePackTemplate;
import com.example.equipment.rulepack.repository.RulePackDictRepository;
import com.example.equipment.rulepack.repository.RulePackFieldRepository;
import com.example.equipment.rulepack.repository.RulePackTemplateRepository;
import com.example.equipment.rulepack.service.RulePackService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 智能识别：图片/PDF 使用视觉识别；Word 抽取正文和表格后使用默认文本模型。
 * 识别字段后匹配模板，匹配不到时由大模型给出"建议模板 + 规则"，用户确认后一键建模板。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecognitionService {

    private final DeepSeekClient llm;
    private final AttachmentRepository attRepo;
    private final RecognitionResultRepository recRepo;
    private final RulePackService rulePackService;
    private final RulePackTemplateRepository templateRepo;
    private final RulePackFieldRepository fieldRepo;
    private final RulePackDictRepository dictRepo;
    private final ImportBatchRepository batchRepo;
    private final StagingRowRepository rowRepo;
    private final PlatformIdentityProvider identityProvider;
    private final RecognitionFailureRecorder failureRecorder;
    private final ObjectMapper mapper = new ObjectMapper();

    private static final String PY = "C:\\Users\\zj\\.kunlunxiaozhi\\binaries\\python\\envs\\default\\Scripts\\python.exe";
    private static final String EXTRACT = "scripts/extract_text.py";

    /** 匹配阈值：低于该置信度视为"没匹配上"，要求给出模板建议 */
    private static final double MATCH_THRESHOLD = 0.75;
    private static final Set<String> CONFIRM_RESERVED_KEYS = Set.of("fields", "rows", "lowConfidenceAcknowledged");

    /** 字段置信度阈值与模板匹配置信度相互独立。 */
    @Value("${recognition.low-confidence-threshold:0.80}")
    private double lowConfidenceThreshold = 0.80;

    @Value("${recognition.word-max-chars:50000}")
    private int wordMaxChars = 50000;

    /** 模板目录缓存（编码|名称|字段清单） */
    private volatile String catalog;

    // ==================== 识别 ====================

    @Transactional
    public Map<String, Object> recognize(Long attachmentId) throws Exception {
        Attachment att = attRepo.findById(attachmentId)
                .orElseThrow(() -> new IllegalArgumentException("附件不存在：" + attachmentId));
        if (!llm.configured()) {
            throw new IllegalStateException("大模型未配置，无法识别（请填写 agent-llm.properties）");
        }

        String rawText = "";
        String engine = null;
        try {
            String ext = att.getExt() == null ? "" : att.getExt().toLowerCase();
            List<Map<String, Object>> content = new ArrayList<>();
            content.add(Map.of("type", "text", "text", buildPrompt()));
            String model;

            if (ext.equals("doc") || ext.equals("docx")) {
                engine = "text";
                rawText = WordTextExtractor.extract(Paths.get(att.getStoredPath()), att.getFileName());
                if (rawText.length() > wordMaxChars) {
                    throw new IllegalArgumentException("Word 文档文字超过 " + wordMaxChars
                            + " 字符上限，请拆分后重试");
                }
                model = llm.model();
                content.add(Map.of("type", "text", "text", "资料文字内容（Word 正文及表格）：\n" + rawText));
            } else if (ext.equals("pdf")) {
                engine = "vision";
                model = llm.visionModel();
                Map<String, Object> ex = runExtract(att.getStoredPath());
                rawText = String.valueOf(ex.getOrDefault("text", ""));
                @SuppressWarnings("unchecked")
                List<String> pngs = (List<String>) ex.get("pages_png");
                if (rawText != null && rawText.length() >= 20) {
                    engine = "text";
                    content.add(Map.of("type", "text", "text", "资料文字内容：\n" + rawText));
                } else if (pngs != null && !pngs.isEmpty()) {
                    engine = "vision";
                    content.add(Map.of("type", "text", "text", "以下是该 PDF 的前几页图像，请识别："));
                    for (String p : pngs) {
                        Map<String, Object> part = imagePart(p);
                        if (part != null) content.add(part);
                    }
                } else {
                    throw new IllegalStateException("PDF 既无文字层也无法渲染（文件可能损坏）");
                }
            } else {
                engine = "vision";
                model = llm.visionModel();
                Map<String, Object> part = imagePart(att.getStoredPath());
                if (part == null) throw new IllegalStateException("图片读取失败：" + att.getFileName());
                content.add(Map.of("type", "text", "text", "请识别这张图片中的设备信息："));
                content.add(part);
            }

            Map<String, Object> userMsg = new LinkedHashMap<>();
            userMsg.put("role", "user");
            userMsg.put("content", content);

            Map<String, Object> resp = llm.chat(List.of(userMsg), null, model, true);
            String answer = firstContent(resp);
            Map<String, Object> parsed = parseJson(answer);

            RecognitionResult r = new RecognitionResult();
            r.setAttachmentId(attachmentId);
            r.setFileName(att.getFileName());
            r.setEngine(engine);
            r.setRawText(truncate(rawText, 60000));
            r.setStatus("pending");
            r.setCreatedAt(LocalDateTime.now());

            boolean matched = Boolean.TRUE.equals(parsed.get("matched"));
            Double templateConfidence = validConfidence(parsed.get("confidence"));
            double conf = templateConfidence == null ? 0 : templateConfidence;
            // 置信度低于阈值 → 视为没匹配上，要求给出模板建议
            if (matched && conf < MATCH_THRESHOLD) {
                matched = false;
                if (parsed.get("proposedTemplate") == null) {
                    Map<String, Object> proposal = proposeTemplate(String.valueOf(parsed.get("fields")),
                            rawText, String.valueOf(parsed.get("reason")), model);
                    if (proposal != null) parsed.put("proposedTemplate", proposal);
                }
                String note = "最高匹配模板 " + parsed.get("templateCode") + " 置信度仅 "
                        + Math.round(conf * 100) + "%，低于 " + Math.round(MATCH_THRESHOLD * 100)
                        + "% 阈值，判为不匹配。";
                parsed.put("reason", note + (parsed.get("reason") == null ? "" : parsed.get("reason")));
            }

            r.setMatched(matched ? 1 : 0);
            r.setTemplateCode(matched && parsed.get("templateCode") != null
                    ? String.valueOf(parsed.get("templateCode")) : null);
            if (templateConfidence != null) r.setConfidence(BigDecimal.valueOf(templateConfidence));
            r.setReason(truncate(parsed.get("reason") == null ? null : String.valueOf(parsed.get("reason")), 1000));
            Object fields = parsed.get("fields");
            // 表格类资料：模型会把全部行放进 rows（数组）；铭牌类单条记录只有 fields 对象
            Object rows = parsed.get("rows");
            boolean multiRow = rows instanceof List<?> list && !list.isEmpty();
            Object toStore = multiRow ? rows : fields;
            r.setFieldsJson(toStore == null ? "{}" : mapper.writeValueAsString(toStore));
            FieldConfidenceView fieldConfidence = assessFieldConfidence(toStore,
                    multiRow ? parsed.get("rowConfidences") : parsed.get("fieldConfidence"), multiRow);
            r.setFieldConfidenceJson(mapper.writeValueAsString(fieldConfidence.confidences));
            Object proposal = parsed.get("proposedTemplate");
            if (proposal != null) r.setProposalJson(mapper.writeValueAsString(proposal));
            recRepo.save(r);

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("id", r.getId());
            res.put("fileName", r.getFileName());
            res.put("engine", engine);
            res.put("matched", matched);
            res.put("templateCode", r.getTemplateCode());
            res.put("confidence", r.getConfidence());
            res.put("reason", r.getReason());
            res.put("fields", fields == null ? Collections.emptyMap() : fields);
            res.put("rows", multiRow ? rows : Collections.emptyList());
            res.put("fieldConfidence", multiRow ? Collections.emptyMap() : fieldConfidence.confidences);
            res.put("rowConfidences", multiRow ? fieldConfidence.confidences : Collections.emptyList());
            res.put("lowConfidenceThreshold", lowConfidenceThreshold);
            res.put("lowConfidenceFields", fieldConfidence.lowConfidenceFields);
            res.put("unevaluatedFields", fieldConfidence.unevaluatedFields);
            res.put("missingRequired", parsed.get("missingRequired"));
            res.put("extraFields", parsed.get("extraFields"));
            res.put("proposal", proposal);
            res.put("rawText", truncate(rawText, 3000));
            return res;
        } catch (Exception error) {
            recordFailure(attachmentId, att.getFileName(), engine, rawText, error);
            throw error;
        }
    }

    private void recordFailure(Long attachmentId, String fileName, String engine, String rawText,
                               Exception original) {
        try {
            failureRecorder.record(attachmentId, fileName, engine, rawText, original);
        } catch (Exception recordingError) {
            original.addSuppressed(recordingError);
            log.error("保存识别失败留痕时发生异常", recordingError);
        }
    }

    /**
     * 用户确认 → 生成批次进数据池，之后走正常校验。
     * fieldsJson 是对象 → 单行（铭牌类）；是数组 → 多行（台账截图/表格类），每行一条 StagingRow。
     */
    @Transactional
    public Map<String, Object> confirmAsBatch(Long id, Map<String, Object> body) throws Exception {
        RecognitionResult r = recRepo.findByIdForUpdate(id)
                .orElseThrow(() -> new IllegalArgumentException("识别结果不存在：" + id));
        if ("confirmed".equals(r.getStatus())) {
            if (r.getBatchId() == null) {
                throw new IllegalStateException("识别结果状态冲突：已确认但缺少 batchId");
            }
            return existingConfirmation(r);
        }
        if (r.getBatchId() != null) {
            throw new IllegalStateException("识别结果状态冲突：未确认记录却已有 batchId");
        }
        if (r.getTemplateCode() == null) {
            throw new IllegalArgumentException("该识别结果没有匹配到模板，请先采用建议模板创建模板");
        }

        Object originalData = r.getFieldsJson() == null ? Collections.emptyMap()
                : mapper.readValue(r.getFieldsJson(), Object.class);
        boolean multiRow = originalData instanceof List<?>;
        Map<?, ?> originalFields = !multiRow && originalData instanceof Map<?, ?> map
                ? map : Collections.emptyMap();
        List<?> originalRows = multiRow ? (List<?>) originalData : Collections.emptyList();
        boolean envelope = isConfirmEnvelope(body);
        if (envelope) validateConfirmEnvelope(body, multiRow);
        Object storedConfidence = readStoredConfidence(r);
        FieldConfidenceView confidence = assessFieldConfidence(originalData, storedConfidence, multiRow);
        boolean acknowledged = envelope && Boolean.TRUE.equals(body.get("lowConfidenceAcknowledged"));
        if ((!confidence.lowConfidenceFields.isEmpty() || !confidence.unevaluatedFields.isEmpty())
                && !acknowledged) {
            throw new IllegalArgumentException("存在低置信度或未知字段（低置信度 "
                    + confidence.lowConfidenceFields.size() + " 个，未知 " + confidence.unevaluatedFields.size()
                    + " 个），请逐项核对并显式设置 lowConfidenceAcknowledged=true");
        }

        List<Map<String, String>> rowsList = new ArrayList<>();
        if (multiRow) {
            Object submittedRows = envelope && body.containsKey("rows") ? body.get("rows") : originalRows;
            List<Map<String, String>> normalizedRows = normalizeRows(submittedRows);
            if (normalizedRows.size() != originalRows.size()) {
                throw new IllegalArgumentException("提交行数必须等于原识别行数 " + originalRows.size()
                        + "，禁止增删行破坏 rowIndex 对齐");
            }
            rowsList.addAll(normalizedRows);
        } else {
            Map<String, String> single = new LinkedHashMap<>();
            if (envelope && body.containsKey("fields")) {
                single.putAll(normalizeMap(body.get("fields"), "fields"));
            } else {
                single.putAll(normalizeMap(originalFields, "fields"));
                if (body != null && !envelope) {
                    body.forEach((key, value) -> {
                        if (value != null && !String.valueOf(value).isBlank()) {
                            single.put(key, String.valueOf(value));
                        }
                    });
                }
            }
            rowsList.add(single);
        }
        if (rowsList.isEmpty() || rowsList.stream().allMatch(Map::isEmpty)) {
            throw new IllegalArgumentException("识别结果里没有可用数据");
        }

        Map<String, Object> review = buildReview(originalFields, originalRows, rowsList, multiRow,
                confidence, acknowledged);
        r.setReviewJson(mapper.writeValueAsString(review));

        String batchNo = "REC-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS"))
                + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        ImportBatch b = new ImportBatch();
        b.setBatchNo(batchNo);
        b.setFileName("识别_" + r.getFileName());
        b.setTemplateCode(r.getTemplateCode());
        b.setTotalRows(rowsList.size());
        b.setProblemCount(0);
        b.setStatus("parsed");
        b.setHeadersJson(mapper.writeValueAsString(new ArrayList<>(rowsList.get(0).keySet())));
        b.setCreatedAt(LocalDateTime.now());
        b.setUpdatedAt(LocalDateTime.now());
        batchRepo.save(b);

        List<StagingRow> staging = new ArrayList<>();
        for (int i = 0; i < rowsList.size(); i++) {
            Map<String, String> data = new LinkedHashMap<>(rowsList.get(i));
            data.put("__row_no__", String.valueOf(i + 2));
            StagingRow row = new StagingRow();
            row.setBatchId(b.getId());
            row.setRowNo(i + 2);
            row.setDataJson(mapper.writeValueAsString(data));
            row.setCheckStatus("ok");
            row.setIssueCount(0);
            staging.add(row);
        }
        rowRepo.saveAll(staging);

        r.setStatus("confirmed");
        r.setBatchId(b.getId());
        recRepo.save(r);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("batchId", b.getId());
        res.put("batchNo", batchNo);
        res.put("templateCode", r.getTemplateCode());
        res.put("totalRows", rowsList.size());
        res.put("fieldCount", rowsList.get(0).size());
        res.put("idempotent", false);
        return res;
    }

    /** 无匹配时：按大模型建议创建模板（字段 + 字典 + 基础规则） */
    @Transactional
    public Map<String, Object> createTemplateFromProposal(Long id) throws Exception {
        RecognitionResult r = recRepo.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("识别结果不存在：" + id));
        if (r.getProposalJson() == null || r.getProposalJson().isBlank()) {
            throw new IllegalArgumentException("该识别结果没有模板建议");
        }
        Map<String, Object> proposal = mapper.readValue(r.getProposalJson(), new TypeReference<Map<String, Object>>() {});

        String code = proposal.get("code") == null ? null : String.valueOf(proposal.get("code"));
        if (code == null || code.isBlank()) {
            code = "TMP-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        }
        if (templateRepo.findByTemplateCode(code).isPresent()) {
            code = code + "-" + System.currentTimeMillis() % 1000;
        }
        String name = proposal.get("name") == null ? "智能生成模板" : String.valueOf(proposal.get("name"));
        String category = proposal.get("category") == null ? "智能识别" : String.valueOf(proposal.get("category"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fields = (List<Map<String, Object>>) proposal.getOrDefault("fields", new ArrayList<>());
        if (fields.isEmpty()) throw new IllegalArgumentException("建议模板没有字段，无法创建");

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
        tpl.setSourceId("AI-" + id);
        templateRepo.save(tpl);

        int i = 0;
        int dictCount = 0;
        for (Map<String, Object> f : fields) {
            i++;
            String fname = f.get("name") == null ? ("字段" + i) : String.valueOf(f.get("name")).trim();
            boolean required = Boolean.TRUE.equals(f.get("required"));
            RulePackField rf = new RulePackField();
            rf.setFieldUid(UUID.randomUUID().toString());
            rf.setTemplateCode(code);
            rf.setName(fname + (required ? "*" : ""));
            rf.setNameNorm(fname);
            rf.setDataType(f.get("dataType") == null ? "text" : String.valueOf(f.get("dataType")));
            rf.setRequired(required ? 1 : 0);
            rf.setUniqueFlag(0);
            rf.setMaxLength(f.get("maxLength") == null ? null : Integer.parseInt(String.valueOf(f.get("maxLength"))));
            rf.setRegex(f.get("regex") == null ? null : String.valueOf(f.get("regex")));
            rf.setAllowMultiple(0);
            rf.setFormatRule(null);
            rf.setRuleDescription(f.get("ruleDescription") == null ? null : String.valueOf(f.get("ruleDescription")));
            rf.setFieldDescription(f.get("fieldDescription") == null ? null : String.valueOf(f.get("fieldDescription")));
            rf.setEnabled(1);
            rf.setSortNo(i);
            rf.setColumnName("f" + i);
            fieldRepo.save(rf);

            Object dv = f.get("dictValues");
            if (dv instanceof List<?> list) {
                for (Object v : list) {
                    RulePackDict d = new RulePackDict();
                    d.setTemplateCode(code);
                    d.setFieldUid(rf.getFieldUid());
                    d.setFieldName(fname);
                    d.setAllowedValue(String.valueOf(v));
                    d.setNote("AI 建议");
                    d.setEnabled(1);
                    dictRepo.save(d);
                    dictCount++;
                }
            }
        }
        tpl.setDictCount(dictCount);
        templateRepo.save(tpl);
        rulePackService.evict(code);

        r.setStatus("created");
        r.setTemplateCode(code);
        recRepo.save(r);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("templateCode", code);
        res.put("templateName", name);
        res.put("fieldCount", fields.size());
        res.put("dictCount", dictCount);
        res.put("message", "模板已创建，可在「规则库」里继续完善规则，然后上传该类台账使用");
        return res;
    }

    public List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (RecognitionResult r : recRepo.findTop50ByOrderByIdDesc()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("fileName", r.getFileName());
            m.put("engine", r.getEngine());
            m.put("matched", r.getMatched() != null && r.getMatched() == 1);
            m.put("templateCode", r.getTemplateCode());
            m.put("confidence", r.getConfidence());
            m.put("status", r.getStatus());
            m.put("batchId", r.getBatchId());
            m.put("createdAt", r.getCreatedAt());
            out.add(m);
        }
        return out;
    }

    public Map<String, Object> detail(Long id) throws Exception {
        RecognitionResult r = recRepo.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("识别结果不存在：" + id));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("fileName", r.getFileName());
        m.put("engine", r.getEngine());
        m.put("matched", r.getMatched() != null && r.getMatched() == 1);
        m.put("templateCode", r.getTemplateCode());
        m.put("confidence", r.getConfidence());
        m.put("reason", r.getReason());
        m.put("status", r.getStatus());
        m.put("batchId", r.getBatchId());
        // fieldsJson 可能是对象（单行）或数组（多行），分别放进 fields / rows，前端按有无 rows 区分展示
        Object storedFields = Collections.emptyMap();
        boolean multiRow = false;
        if (r.getFieldsJson() != null) {
            com.fasterxml.jackson.databind.JsonNode fn = mapper.readTree(r.getFieldsJson());
            if (fn != null && fn.isArray()) {
                multiRow = true;
                storedFields = mapper.readValue(r.getFieldsJson(), List.class);
                m.put("fields", Collections.emptyMap());
                m.put("rows", storedFields);
            } else {
                storedFields = mapper.readValue(r.getFieldsJson(), Map.class);
                m.put("fields", storedFields);
                m.put("rows", Collections.emptyList());
            }
        } else {
            m.put("fields", Collections.emptyMap());
            m.put("rows", Collections.emptyList());
        }
        Object storedConfidence = readStoredConfidence(r);
        FieldConfidenceView fieldConfidence = assessFieldConfidence(storedFields, storedConfidence, multiRow);
        m.put("fieldConfidence", multiRow ? Collections.emptyMap() : fieldConfidence.confidences);
        m.put("rowConfidences", multiRow ? fieldConfidence.confidences : Collections.emptyList());
        m.put("lowConfidenceThreshold", lowConfidenceThreshold);
        m.put("lowConfidenceFields", fieldConfidence.lowConfidenceFields);
        m.put("unevaluatedFields", fieldConfidence.unevaluatedFields);
        m.put("review", r.getReviewJson() == null ? null
                : mapper.readValue(r.getReviewJson(), Map.class));
        m.put("proposal", r.getProposalJson() == null ? null
                : mapper.readValue(r.getProposalJson(), Map.class));
        m.put("rawText", r.getRawText());
        return m;
    }

    // ==================== 内部 ====================

    private Map<String, Object> existingConfirmation(RecognitionResult result) throws Exception {
        ImportBatch batch = batchRepo.findById(result.getBatchId())
                .orElseThrow(() -> new IllegalStateException("识别结果状态冲突：已确认批次不存在"));
        if (batch.getTotalRows() == null) {
            throw new IllegalStateException("识别结果状态冲突：既有批次缺少行数");
        }
        int fieldCount = 0;
        if (batch.getHeadersJson() != null && !batch.getHeadersJson().isBlank()) {
            try {
                fieldCount = mapper.readValue(batch.getHeadersJson(), List.class).size();
            } catch (Exception invalidHeaders) {
                throw new IllegalStateException("识别结果状态冲突：既有批次表头无效", invalidHeaders);
            }
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("batchId", batch.getId());
        response.put("batchNo", batch.getBatchNo());
        response.put("templateCode", result.getTemplateCode());
        response.put("totalRows", batch.getTotalRows());
        response.put("fieldCount", fieldCount);
        response.put("idempotent", true);
        return response;
    }

    private boolean isConfirmEnvelope(Map<String, Object> body) {
        return body != null && CONFIRM_RESERVED_KEYS.stream().anyMatch(body::containsKey);
    }

    private void validateConfirmEnvelope(Map<String, Object> body, boolean multiRow) {
        for (String key : body.keySet()) {
            if (!CONFIRM_RESERVED_KEYS.contains(key)) {
                throw new IllegalArgumentException("确认请求包含未知键或混合平铺字段：" + key);
            }
        }
        if (body.containsKey("fields") && body.containsKey("rows")) {
            throw new IllegalArgumentException("fields 和 rows 互斥，不能同时提交");
        }
        if (body.containsKey("fields") && !(body.get("fields") instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("fields 必须是对象");
        }
        if (body.containsKey("rows") && !(body.get("rows") instanceof List<?>)) {
            throw new IllegalArgumentException("rows 必须是数组");
        }
        if (body.containsKey("lowConfidenceAcknowledged")
                && !(body.get("lowConfidenceAcknowledged") instanceof Boolean)) {
            throw new IllegalArgumentException("lowConfidenceAcknowledged 必须是 Boolean");
        }
        if (multiRow && body.containsKey("fields")) {
            throw new IllegalArgumentException("多行识别结果必须使用 rows 提交");
        }
        if (!multiRow && body.containsKey("rows")) {
            throw new IllegalArgumentException("单行识别结果必须使用 fields 提交");
        }
    }

    private Object readStoredConfidence(RecognitionResult result) {
        if (result.getFieldConfidenceJson() == null || result.getFieldConfidenceJson().isBlank()) return null;
        try {
            return mapper.readValue(result.getFieldConfidenceJson(), Object.class);
        } catch (Exception invalidJson) {
            log.warn("识别结果 {} 的字段置信度 JSON 无效，按未知处理", result.getId());
            return null;
        }
    }

    private List<Map<String, String>> normalizeRows(Object value) {
        if (!(value instanceof List<?> list)) throw new IllegalArgumentException("rows 必须是数组");
        List<Map<String, String>> rows = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            Map<String, String> row = normalizeMap(list.get(i), "rows 中的每一行");
            if (row.isEmpty() || row.values().stream().allMatch(String::isBlank)) {
                throw new IllegalArgumentException("rows 第 " + (i + 1) + " 行不能为空");
            }
            rows.add(row);
        }
        return rows;
    }

    private Map<String, String> normalizeMap(Object value, String name) {
        if (!(value instanceof Map<?, ?> map)) throw new IllegalArgumentException(name + " 必须是对象");
        Map<String, String> normalized = new LinkedHashMap<>();
        map.forEach((key, item) -> {
            if (item != null) normalized.put(String.valueOf(key), String.valueOf(item));
        });
        return normalized;
    }

    private Map<String, Object> buildReview(Map<?, ?> originalFields, List<?> originalRows,
                                            List<Map<String, String>> finalRows, boolean multiRow,
                                            FieldConfidenceView confidence, boolean acknowledged) {
        Map<String, Object> review = new LinkedHashMap<>();
        review.put("originalFields", multiRow ? Collections.emptyMap() : originalFields);
        review.put("finalFields", multiRow ? Collections.emptyMap() : finalRows.get(0));
        review.put("originalRows", multiRow ? originalRows : Collections.emptyList());
        review.put("finalRows", multiRow ? finalRows : Collections.emptyList());
        List<Map<String, Object>> changes = new ArrayList<>();
        if (multiRow) {
            int rowCount = Math.max(originalRows.size(), finalRows.size());
            for (int i = 0; i < rowCount; i++) {
                Map<?, ?> before = i < originalRows.size() && originalRows.get(i) instanceof Map<?, ?> map
                        ? map : Collections.emptyMap();
                Map<?, ?> after = i < finalRows.size() ? finalRows.get(i) : Collections.emptyMap();
                appendChanges(changes, before, after, "rows[" + i + "].");
            }
        } else {
            appendChanges(changes, originalFields, finalRows.get(0), "fields.");
        }
        review.put("changes", changes);
        review.put("lowConfidenceFields", confidence.lowConfidenceFields);
        review.put("unevaluatedFields", confidence.unevaluatedFields);
        review.put("ack", acknowledged);
        review.put("lowConfidenceAcknowledged", acknowledged);
        PlatformUser actor = identityProvider.currentUser();
        review.put("reviewedBy", actor == null || actor.userId() == null || actor.userId().isBlank()
                ? "anonymous" : actor.userId());
        review.put("reviewedAt", LocalDateTime.now().toString());
        return review;
    }

    private void appendChanges(List<Map<String, Object>> changes, Map<?, ?> before, Map<?, ?> after,
                               String pathPrefix) {
        Set<String> fields = new LinkedHashSet<>();
        before.keySet().forEach(key -> fields.add(String.valueOf(key)));
        after.keySet().forEach(key -> fields.add(String.valueOf(key)));
        for (String field : fields) {
            Object beforeValue = before.get(field);
            Object afterValue = after.get(field);
            if (Objects.equals(beforeValue == null ? null : String.valueOf(beforeValue),
                    afterValue == null ? null : String.valueOf(afterValue))) continue;
            Map<String, Object> change = new LinkedHashMap<>();
            change.put("path", pathPrefix + field);
            change.put("before", beforeValue);
            change.put("after", afterValue);
            changes.add(change);
        }
    }

    private FieldConfidenceView assessFieldConfidence(Object data, Object rawConfidence, boolean multiRow) {
        List<Map<String, Object>> low = new ArrayList<>();
        List<Map<String, Object>> unevaluated = new ArrayList<>();
        if (multiRow) {
            List<?> rows = data instanceof List<?> list ? list : Collections.emptyList();
            List<?> confidenceRows = rawConfidence instanceof List<?> list ? list : Collections.emptyList();
            List<Map<String, Object>> aligned = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                Map<?, ?> row = rows.get(i) instanceof Map<?, ?> map ? map : Collections.emptyMap();
                Map<?, ?> scores = i < confidenceRows.size() && confidenceRows.get(i) instanceof Map<?, ?> map
                        ? map : Collections.emptyMap();
                Map<String, Object> validScores = new LinkedHashMap<>();
                for (Object key : row.keySet()) {
                    String field = String.valueOf(key);
                    Double score = validConfidence(scores.get(field));
                    if (score == null) {
                        unevaluated.add(Map.of("rowIndex", i, "field", field));
                    } else {
                        validScores.put(field, score);
                        if (score < lowConfidenceThreshold) {
                            low.add(Map.of("rowIndex", i, "field", field));
                        }
                    }
                }
                aligned.add(validScores);
            }
            return new FieldConfidenceView(aligned, low, unevaluated);
        }

        Map<?, ?> fields = data instanceof Map<?, ?> map ? map : Collections.emptyMap();
        Map<?, ?> scores = rawConfidence instanceof Map<?, ?> map ? map : Collections.emptyMap();
        Map<String, Object> validScores = new LinkedHashMap<>();
        for (Object key : fields.keySet()) {
            String field = String.valueOf(key);
            Double score = validConfidence(scores.get(field));
            if (score == null) {
                unevaluated.add(Map.of("field", field));
            } else {
                validScores.put(field, score);
                if (score < lowConfidenceThreshold) low.add(Map.of("field", field));
            }
        }
        return new FieldConfidenceView(validScores, low, unevaluated);
    }

    /** 只有有限的 0-1 数值有效；缺失、越界和非数值一律保持未知。 */
    private Double validConfidence(Object value) {
        if (!(value instanceof Number) && !(value instanceof String)) return null;
        try {
            double score = Double.parseDouble(String.valueOf(value));
            return Double.isFinite(score) && score >= 0 && score <= 1 ? score : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static class FieldConfidenceView {
        private final Object confidences;
        private final List<Map<String, Object>> lowConfidenceFields;
        private final List<Map<String, Object>> unevaluatedFields;

        private FieldConfidenceView(Object confidences, List<Map<String, Object>> lowConfidenceFields,
                                    List<Map<String, Object>> unevaluatedFields) {
            this.confidences = confidences;
            this.lowConfidenceFields = lowConfidenceFields;
            this.unevaluatedFields = unevaluatedFields;
        }
    }

    /** 模板目录：编码|名称|字段（带 * 为必填） */
    private String templateCatalog() {
        if (catalog != null) return catalog;
        StringBuilder sb = new StringBuilder();
        for (RulePackTemplate t : rulePackService.templates()) {
            sb.append(t.getTemplateCode()).append("|").append(t.getTemplateName()).append("|");
            List<String> names = new ArrayList<>();
            for (RulePackField f : rulePackService.pack(t.getTemplateCode()).fields) {
                names.add(f.getNameNorm() + (f.getRequired() != null && f.getRequired() == 1 ? "*" : ""));
            }
            sb.append(String.join(",", names)).append("\n");
        }
        catalog = sb.toString();
        return catalog;
    }

    private String buildPrompt() {
        return "你是设备完整性台账识别专家。请从资料（铭牌照片/说明书/合同/扫描件/台账截图）中提取设备字段，"
                + "并从下面的模板清单中选出最匹配的一个模板。\n\n"
                + "【模板清单】格式：编码|名称|字段列表（带 * 为必填）\n"
                + templateCatalog()
                + "\n【输出要求】只输出 JSON，不要 markdown 代码块、不要解释。\n"
                + "匹配成功时：\n"
                + "{\"matched\":true,\"templateCode\":\"SBZSJ-02\",\"confidence\":0.92,"
                + "\"reason\":\"为什么匹配\",\"fields\":{\"设备名称\":\"原油泵\",\"规格型号\":\"250AYS-150×2\"},"
                + "\"fieldConfidence\":{\"设备名称\":0.98,\"规格型号\":0.87},"
                + "\"missingRequired\":[\"设备编码\"],\"extraFields\":{\"合同编号\":\"HT-2024-0812\"}}\n"
                + "都匹配不上时：\n"
                + "{\"matched\":false,\"reason\":\"为什么都不匹配\",\"fields\":{...},"
                + "\"proposedTemplate\":{\"code\":\"TMP-XXX\",\"name\":\"模板名称\",\"category\":\"台账类别\","
                + "\"fields\":[{\"name\":\"字段名\",\"dataType\":\"text|code|integer|number|date|dictionary\","
                + "\"required\":true,\"maxLength\":100,\"regex\":\"\",\"dictValues\":[],\"fieldDescription\":\"说明\"}],"
                + "\"rules\":[{\"field\":\"字段名\",\"ruleType\":\"required|regex|enum|range\",\"param\":\"\","
                + "\"severity\":\"警告\",\"message\":\"问题描述\"}]}}\n\n"
                + "要求：1) 字段名必须用模板里的原始名称（去掉 *）；2) 只填资料中真实存在的信息，不要编造；"
                + "3) confidence 是 0-1 小数且只表示模板匹配程度；字段置信度必须逐字段独立评估，不确定、模糊或推测的字段给低分；"
                + "4) fields 里尽量多提取，包括 extraFields 里的资料信息；"
                + "5) 如果最高匹配模板的置信度低于 0.75（例如资料是阀门台账、润滑记录等专用台账，而模板清单里没有对应类别），"
                + "请把 matched 设为 false，并在 proposedTemplate 中给出一套完整建议模板（含字段、类型、必填、字典值、规则），不要勉强匹配。\n"
                + "6) 【重要】如果资料是表格/清单（如工单列表、台账列表），里面有多行记录，"
                + "必须把每一行都提取出来，放进 \"rows\" 数组（每个元素是一行的 {字段:值} 对象，字段名同样用模板字段名），"
                + "并输出与 rows 等长、逐行对齐的 \"rowConfidences\" 数组，每个元素是 {字段:0-1置信度}；"
                + "此时 fields 放第一行即可，rows 必须包含全部行、一行不漏。"
                + "单条记录（如铭牌）则不需要 rows/rowConfidences，只输出 fields 和 fieldConfidence（{字段:0-1置信度}）。";
    }

    /** 让模型为"匹配不上"的资料设计一套模板与规则 */
    private Map<String, Object> proposeTemplate(String fieldsJson, String rawText, String reason, String model) {
        try {
            String prompt = "你是设备完整性台账设计专家。下面是一份资料中识别出的字段和原文，"
                    + "现有 49 套模板都无法匹配，请为它设计一套新的台账模板（字段 + 校验规则）。\n\n"
                    + "已识别字段：" + fieldsJson + "\n"
                    + "不匹配原因：" + (reason == null ? "" : reason) + "\n"
                    + "资料原文（可能为空）：" + truncate(rawText, 3000) + "\n\n"
                    + "只输出 JSON：{\"code\":\"TMP-XXX\",\"name\":\"台账名称\",\"category\":\"类别\","
                    + "\"fields\":[{\"name\":\"字段名\",\"dataType\":\"text|code|integer|number|date|dictionary\","
                    + "\"required\":true,\"maxLength\":100,\"regex\":\"\",\"dictValues\":[],\"fieldDescription\":\"说明\"}],"
                    + "\"rules\":[{\"field\":\"字段名\",\"ruleType\":\"required|regex|enum|range\",\"param\":\"\","
                    + "\"severity\":\"警告\",\"message\":\"问题描述\"}]}\n"
                    + "要求：字段要覆盖资料中的全部信息点；dictionary 类型必须给 dictValues；规则要具体可执行。";
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("role", "user");
            msg.put("content", prompt);
            Map<String, Object> resp = llm.chat(List.of(msg), null, model, true);
            return parseJson(firstContent(resp));
        } catch (Exception e) {
            log.warn("生成模板建议失败", e);
            return null;
        }
    }

    private Map<String, Object> imagePart(String path) {
        try {
            Path p = Paths.get(path);
            byte[] bytes = Files.readAllBytes(p);
            String b64 = Base64.getEncoder().encodeToString(bytes);
            String ext = path.toLowerCase();
            String mime = ext.endsWith(".png") ? "image/png"
                    : ext.endsWith(".gif") ? "image/gif"
                    : ext.endsWith(".bmp") ? "image/bmp"
                    : ext.endsWith(".webp") ? "image/webp" : "image/jpeg";
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", "image_url");
            m.put("image_url", Map.of("url", "data:" + mime + ";base64," + b64));
            return m;
        } catch (Exception e) {
            log.warn("读取图片失败: {}", path, e);
            return null;
        }
    }

    /** 调 Python 提取 PDF 文本 / 渲染页面 */
    @SuppressWarnings("unchecked")
    Map<String, Object> runExtract(String filePath) {
        try {
            ProcessBuilder pb = new ProcessBuilder(PY, EXTRACT, filePath, "--render", "--max-pages", "2");
            pb.redirectErrorStream(false);
            Process proc = pb.start();
            String out = new String(proc.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            proc.waitFor();
            return mapper.readValue(out.trim(), new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            log.warn("PDF 提取失败", e);
            return Map.of("text", "");
        }
    }

    private String firstContent(Map<String, Object> resp) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> choices = (List<Map<String, Object>>) resp.get("choices");
        if (choices == null || choices.isEmpty()) throw new IllegalStateException("模型未返回内容");
        @SuppressWarnings("unchecked")
        Map<String, Object> msg = (Map<String, Object>) choices.get(0).get("message");
        Object c = msg == null ? null : msg.get("content");
        return c == null ? "" : String.valueOf(c);
    }

    private Map<String, Object> parseJson(String text) {
        String s = text == null ? "" : text.trim();
        // 去掉 markdown 代码块
        if (s.startsWith("```")) {
            int firstNl = s.indexOf('\n');
            int last = s.lastIndexOf("```");
            if (firstNl > 0 && last > firstNl) s = s.substring(firstNl + 1, last).trim();
        }
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start >= 0 && end > start) s = s.substring(start, end + 1);
        try {
            return mapper.readValue(s, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("模型返回的不是合法 JSON：" + truncate(s, 300));
        }
    }

    private String truncate(String s, int n) {
        if (s == null) return null;
        return s.length() <= n ? s : s.substring(0, n);
    }
}
