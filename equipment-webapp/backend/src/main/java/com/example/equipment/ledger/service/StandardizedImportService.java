package com.example.equipment.ledger.service;

import com.example.equipment.ledger.entity.ImportBatch;
import com.example.equipment.ledger.entity.ImportLog;
import com.example.equipment.ledger.entity.StagingRow;
import com.example.equipment.ledger.repository.ImportBatchRepository;
import com.example.equipment.ledger.repository.ImportLogRepository;
import com.example.equipment.ledger.repository.StagingIssueRepository;
import com.example.equipment.ledger.repository.StagingRowRepository;
import com.example.equipment.rulepack.entity.RulePackField;
import com.example.equipment.rulepack.service.RulePackService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * 将线下修改的标准化 Excel 回填到原批次。
 *
 * <p>新版文件按隐藏的数据库行 ID 匹配；旧版文件仅在模板具有唯一“序号”时兼容。
 * 所有文件和行级检查完成后才统一写入，避免半截更新。</p>
 */
@Service
@RequiredArgsConstructor
public class StandardizedImportService {

    public static final String ROW_ID_HEADER = "__row_id__";
    private static final int AUTO_VALIDATE_LIMIT = 2000;

    private final ImportBatchRepository batchRepo;
    private final StagingRowRepository rowRepo;
    private final StagingIssueRepository issueRepo;
    private final ImportLogRepository logRepo;
    private final RulePackService rulePackService;
    private final LedgerService ledgerService;
    private final ObjectMapper mapper = new ObjectMapper();

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> importExcel(Long batchId, MultipartFile file) throws Exception {
        ImportBatch batch = batchRepo.findByIdForUpdate(batchId)
                .orElseThrow(() -> new IllegalArgumentException("批次不存在：" + batchId));
        if ("imported".equals(batch.getStatus())) {
            throw new IllegalStateException("该批次已入库，数据池内容只读，不能回填");
        }
        String original = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
        if (!original.endsWith(".xlsx")) {
            throw new IllegalArgumentException("请选择系统导出的 .xlsx 标准化数据文件");
        }

        List<ExistingRow> existing = loadExistingRows(batchId);
        if (existing.isEmpty()) throw new IllegalArgumentException("当前批次没有可回填的数据行");
        List<String> fields = includedFields(rulePackService.pack(batch.getTemplateCode()), existing);

        List<UpdatePlan> plans;
        try (Workbook wb = WorkbookFactory.create(file.getInputStream())) {
            verifyBatchNo(wb, batch);
            Sheet sheet = wb.getSheet("标准化数据");
            if (sheet == null) throw new IllegalArgumentException("文件缺少“标准化数据”工作表");
            plans = readPlans(sheet, wb, fields, existing);
        }

        return apply(batch, fields, plans);
    }

    private List<ExistingRow> loadExistingRows(Long batchId) throws Exception {
        List<ExistingRow> result = new ArrayList<>();
        for (StagingRow row : rowRepo.findByBatchIdOrderByRowNo(batchId)) {
            Map<String, String> data = mapper.readValue(row.getDataJson(),
                    new TypeReference<Map<String, String>>() {});
            result.add(new ExistingRow(row, data));
        }
        return result;
    }

    private List<String> includedFields(RulePackService.Pack pack, List<ExistingRow> existing) {
        List<String> fields = new ArrayList<>();
        for (RulePackField field : pack.fields) {
            if (field.getNameNorm() != null && !pack.excludedFields.contains(field.getNameNorm())) {
                fields.add(field.getNameNorm());
            }
        }
        // 与标准化导出保持同一回退策略：规则包为空时使用首行实际业务字段。
        if (fields.isEmpty() && !existing.isEmpty()) {
            for (String key : existing.get(0).data.keySet()) {
                if (!"__row_no__".equals(key) && !ROW_ID_HEADER.equals(key)) fields.add(key);
            }
        }
        if (fields.isEmpty()) throw new IllegalArgumentException("当前模板没有可回填字段");
        return fields;
    }

    private void verifyBatchNo(Workbook wb, ImportBatch batch) {
        Sheet help = wb.getSheet("使用说明");
        if (help == null || help.getRow(0) == null) {
            throw new IllegalArgumentException("文件缺少“使用说明”中的导出批次号，无法确认归属批次");
        }
        String exportedBatch = new DataFormatter().formatCellValue(help.getRow(0).getCell(1)).trim();
        if (!Objects.equals(exportedBatch, batch.getBatchNo())) {
            throw new IllegalArgumentException("文件不属于当前批次：文件导出批次为 "
                    + (exportedBatch.isBlank() ? "（空）" : exportedBatch)
                    + "，当前批次为 " + batch.getBatchNo());
        }
    }

    private List<UpdatePlan> readPlans(Sheet sheet, Workbook wb, List<String> fields,
                                       List<ExistingRow> existing) throws Exception {
        Row header = sheet.getRow(0);
        if (header == null) throw new IllegalArgumentException("“标准化数据”第 1 行必须是表头");
        DataFormatter formatter = new DataFormatter();
        FormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();

        List<String> headers = new ArrayList<>();
        Set<String> uniqueHeaders = new LinkedHashSet<>();
        int rowIdColumn = -1;
        for (int c = 0; c < header.getLastCellNum(); c++) {
            String name = ExcelService.normField(formatter.formatCellValue(header.getCell(c), evaluator));
            if (name.isEmpty()) continue;
            if (!uniqueHeaders.add(name)) throw new IllegalArgumentException("表头存在重复列：" + name);
            if (ROW_ID_HEADER.equals(name)) rowIdColumn = c;
            headers.add(name);
        }
        Set<String> expected = new LinkedHashSet<>(fields);
        Set<String> actual = new LinkedHashSet<>(headers);
        actual.remove(ROW_ID_HEADER);
        Set<String> missing = new TreeSet<>(expected);
        missing.removeAll(actual);
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("文件缺少列：" + String.join("、", missing) + "；请恢复表头后重试");
        }
        Set<String> unknown = new TreeSet<>(actual);
        unknown.removeAll(expected);
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("文件包含当前模板不存在的列：" + String.join("、", unknown));
        }

        List<ExcelRow> excelRows = new ArrayList<>();
        for (int r = 1; r <= sheet.getLastRowNum(); r++) {
            Row row = sheet.getRow(r);
            if (isBlank(row, formatter, evaluator)) continue;
            Map<String, String> values = new LinkedHashMap<>();
            for (int c = 0; c < header.getLastCellNum(); c++) {
                String name = ExcelService.normField(formatter.formatCellValue(header.getCell(c), evaluator));
                if (name.isEmpty() || ROW_ID_HEADER.equals(name)) continue;
                values.put(name, formatter.formatCellValue(row.getCell(c), evaluator));
            }
            String rowId = rowIdColumn < 0 ? null
                    : formatter.formatCellValue(row.getCell(rowIdColumn), evaluator).trim();
            excelRows.add(new ExcelRow(r + 1, rowId, values));
        }
        if (excelRows.size() < existing.size()) {
            throw new IllegalArgumentException("文件缺少 " + (existing.size() - excelRows.size())
                    + " 行数据，已整批拒绝，未修改当前批次");
        }
        if (excelRows.size() > existing.size()) {
            throw new IllegalArgumentException("文件多出 " + (excelRows.size() - existing.size())
                    + " 行数据，已整批拒绝；原批次回填不支持增删行");
        }

        return rowIdColumn >= 0
                ? matchByRowId(excelRows, existing)
                : matchByLegacySequence(excelRows, existing, expected.contains("序号"));
    }

    private List<UpdatePlan> matchByRowId(List<ExcelRow> excelRows, List<ExistingRow> existing) {
        Map<Long, ExistingRow> byId = new LinkedHashMap<>();
        for (ExistingRow row : existing) {
            if (row.row.getId() == null) throw new IllegalArgumentException("数据池存在缺失的行 ID，无法回填");
            byId.put(row.row.getId(), row);
        }
        Set<Long> used = new LinkedHashSet<>();
        List<UpdatePlan> plans = new ArrayList<>();
        for (ExcelRow excel : excelRows) {
            if (excel.rowId == null || excel.rowId.isBlank()) {
                throw new IllegalArgumentException("Excel 第 " + excel.excelRowNo + " 行缺少回填行 ID");
            }
            final long id;
            try {
                id = Long.parseLong(excel.rowId);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Excel 第 " + excel.excelRowNo + " 行的回填行 ID 非法");
            }
            if (!used.add(id)) throw new IllegalArgumentException("文件存在重复行 ID：" + id);
            ExistingRow target = byId.get(id);
            if (target == null) {
                throw new IllegalArgumentException("Excel 第 " + excel.excelRowNo
                        + " 行的记录不属于当前批次（行 ID：" + id + "）");
            }
            plans.add(new UpdatePlan(target, excel.values));
        }
        verifyAllMatched(used.size(), existing.size());
        return plans;
    }

    private List<UpdatePlan> matchByLegacySequence(List<ExcelRow> excelRows, List<ExistingRow> existing,
                                                    boolean hasSequence) {
        if (!hasSequence) {
            throw new IllegalArgumentException("旧版导出没有行 ID，且当前模板没有“序号”字段；请重新导出后再回填");
        }
        Map<String, ExistingRow> bySequence = new LinkedHashMap<>();
        for (ExistingRow row : existing) {
            String sequence = row.data.getOrDefault("序号", "").trim();
            if (sequence.isEmpty()) throw new IllegalArgumentException("数据池存在空序号，请重新导出后再回填");
            if (bySequence.putIfAbsent(sequence, row) != null) {
                throw new IllegalArgumentException("数据池存在重复序号“" + sequence + "”，请重新导出后再回填");
            }
        }
        Set<String> used = new LinkedHashSet<>();
        List<UpdatePlan> plans = new ArrayList<>();
        for (ExcelRow excel : excelRows) {
            String sequence = excel.values.getOrDefault("序号", "").trim();
            if (sequence.isEmpty()) throw new IllegalArgumentException("Excel 第 " + excel.excelRowNo + " 行序号为空");
            if (!used.add(sequence)) throw new IllegalArgumentException("文件存在重复序号：“" + sequence + "”");
            ExistingRow target = bySequence.get(sequence);
            if (target == null) {
                throw new IllegalArgumentException("Excel 第 " + excel.excelRowNo
                        + " 行序号“" + sequence + "”在当前批次不存在");
            }
            plans.add(new UpdatePlan(target, excel.values));
        }
        verifyAllMatched(used.size(), existing.size());
        return plans;
    }

    private void verifyAllMatched(int matched, int expected) {
        if (matched != expected) {
            throw new IllegalArgumentException("文件缺少 " + (expected - matched)
                    + " 条可匹配记录，已整批拒绝，未修改当前批次");
        }
    }

    private Map<String, Object> apply(ImportBatch batch, List<String> fields,
                                      List<UpdatePlan> plans) throws Exception {
        plans.sort(java.util.Comparator.comparingInt(
                plan -> plan.target.row.getRowNo() == null ? 0 : plan.target.row.getRowNo()));
        List<StagingRow> changedRows = new ArrayList<>();
        List<ImportLog> logs = new ArrayList<>();
        int changedCells = 0;

        // 差异也先在内存中算完；只有全部计划有效后才进入实体写入。
        for (UpdatePlan plan : plans) {
            Map<String, String> data = plan.target.data;
            List<Map<String, Object>> diff = new ArrayList<>();
            for (String field : fields) {
                String before = data.getOrDefault(field, "");
                String after = plan.values.getOrDefault(field, "");
                if (Objects.equals(before, after)) continue;
                data.put(field, after);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("field", field);
                item.put("before", before);
                item.put("after", after);
                item.put("rule", "offline_import");
                diff.add(item);
            }
            if (diff.isEmpty()) continue;
            StagingRow row = plan.target.row;
            row.setDataJson(mapper.writeValueAsString(data));
            row.setCheckStatus("unchecked");
            row.setIssueCount(0);
            changedRows.add(row);
            changedCells += diff.size();

            ImportLog log = new ImportLog();
            log.setBatchId(batch.getId());
            log.setRowNo(row.getRowNo());
            log.setAction("offline_import");
            log.setEquipmentCode(data.get("设备编码"));
            log.setDiffJson(mapper.writeValueAsString(diff));
            log.setCreatedAt(LocalDateTime.now());
            logs.add(log);
        }

        boolean autoValidate = plans.size() <= AUTO_VALIDATE_LIMIT;
        if (autoValidate) {
            if (!changedRows.isEmpty()) rowRepo.saveAll(changedRows);
        } else {
            // 大批次不立即校验时，所有行都必须清除旧问题状态，不能只处理变化行。
            List<StagingRow> allRows = new ArrayList<>();
            for (UpdatePlan plan : plans) {
                StagingRow row = plan.target.row;
                row.setCheckStatus("unchecked");
                row.setIssueCount(0);
                allRows.add(row);
            }
            rowRepo.saveAll(allRows);
            issueRepo.deleteByBatchId(batch.getId());
        }
        if (!logs.isEmpty()) logRepo.saveAll(logs);
        batch.setHeadersJson(mapper.writeValueAsString(fields));
        batch.setStatus("parsed");
        batch.setProblemCount(0);
        batch.setUpdatedAt(LocalDateTime.now());
        batchRepo.save(batch);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("batchId", batch.getId());
        result.put("batchNo", batch.getBatchNo());
        result.put("totalRows", plans.size());
        result.put("updatedRows", changedRows.size());
        result.put("changedCells", changedCells);
        if (autoValidate) {
            Map<String, Object> validation = ledgerService.validate(batch.getId());
            result.put("autoValidated", true);
            result.put("problemCount", validation.get("problemCount"));
            result.put("error", validation.get("error"));
            result.put("warning", validation.get("warning"));
        } else {
            result.put("autoValidated", false);
            result.put("message", "回填完成；数据超过 2000 行，请手动点击“重新校验”");
        }
        return result;
    }

    private boolean isBlank(Row row, DataFormatter formatter, FormulaEvaluator evaluator) {
        if (row == null) return true;
        for (int c = 0; c < row.getLastCellNum(); c++) {
            if (!formatter.formatCellValue(row.getCell(c), evaluator).isBlank()) return false;
        }
        return true;
    }

    private record ExistingRow(StagingRow row, Map<String, String> data) {}
    private record ExcelRow(int excelRowNo, String rowId, Map<String, String> values) {}
    private record UpdatePlan(ExistingRow target, Map<String, String> values) {}
}
