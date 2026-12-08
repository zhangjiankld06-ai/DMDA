package com.example.equipment.ledger.service;

import com.example.equipment.ledger.entity.ImportBatch;
import com.example.equipment.ledger.entity.ImportLog;
import com.example.equipment.ledger.entity.StagingRow;
import com.example.equipment.ledger.repository.*;
import com.example.equipment.repository.EquipmentRepository;
import com.example.equipment.rulepack.entity.RulePackDict;
import com.example.equipment.rulepack.entity.RulePackField;
import com.example.equipment.rulepack.entity.RulePackTemplate;
import com.example.equipment.rulepack.repository.RulePackDictRepository;
import com.example.equipment.rulepack.repository.RulePackFieldRepository;
import com.example.equipment.rulepack.repository.RulePackTemplateRepository;
import com.example.equipment.rulepack.service.LedgerTableService;
import com.example.equipment.rulepack.service.RefValueService;
import com.example.equipment.rulepack.service.RuleEngineV2;
import com.example.equipment.rulepack.service.RulePackService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 不连接正式数据库的上传链路测试：真实 Excel 解析、标准化和规则校验，仓储仅保存在内存。 */
class LedgerStandardizationFlowTest {

    private final RulePackService rulePackService = mock(RulePackService.class);
    private final ImportBatchRepository batchRepo = mock(ImportBatchRepository.class);
    private final StagingRowRepository rowRepo = mock(StagingRowRepository.class);
    private final StagingIssueRepository issueRepo = mock(StagingIssueRepository.class);
    private final ImportLogRepository logRepo = mock(ImportLogRepository.class);
    private final RulePackDictRepository dictRepo = mock(RulePackDictRepository.class);
    private final RefValueService refValueService = mock(RefValueService.class);
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void uploadCleansFormatsLogsChangesAndAutoValidatesBusinessErrors() throws Exception {
        RulePackTemplate template = template();
        RulePackService.Pack pack = pack();
        AtomicReference<ImportBatch> batchRef = new AtomicReference<>();
        AtomicReference<List<StagingRow>> rowsRef = new AtomicReference<>(new ArrayList<>());
        List<String> initialStatuses = new ArrayList<>();

        when(rulePackService.allFieldNames()).thenReturn(new LinkedHashSet<>(pack.fields.stream().map(RulePackField::getNameNorm).toList()));
        when(rulePackService.templates()).thenReturn(List.of(template));
        when(rulePackService.template("T-TEST")).thenReturn(Optional.of(template));
        when(rulePackService.pack("T-TEST")).thenReturn(pack);
        when(batchRepo.save(any(ImportBatch.class))).thenAnswer(inv -> {
            ImportBatch b = inv.getArgument(0);
            if (b.getId() == null) b.setId(777L);
            batchRef.set(b);
            return b;
        });
        when(batchRepo.findById(777L)).thenAnswer(inv -> Optional.of(batchRef.get()));
        when(batchRepo.findByIdForUpdate(777L)).thenAnswer(inv -> Optional.of(batchRef.get()));
        when(rowRepo.saveAll(anyList())).thenAnswer(inv -> {
            List<StagingRow> saved = new ArrayList<>(inv.getArgument(0));
            if (rowsRef.get().isEmpty()) saved.forEach(r -> initialStatuses.add(r.getCheckStatus()));
            rowsRef.set(saved);
            return inv.getArgument(0);
        });
        when(rowRepo.findByBatchIdOrderByRowNo(777L)).thenAnswer(inv -> rowsRef.get());

        LedgerService service = service();

        File input = Files.createTempFile("standardize-flow-", ".xlsx").toFile();
        try {
            writeDirtyWorkbook(input);
            Map<String, Object> result = service.uploadFile(input, "dirty.xlsx", "T-TEST", null);

            assertEquals(777L, result.get("batchId"));
            assertEquals(1, result.get("totalRows"));
            assertEquals(5, result.get("standardizedCount"), "五处明确的格式问题应自动修正");
            assertEquals(1L, result.get("standardizedRows"));
            assertEquals(true, result.get("autoValidated"));
            assertEquals(1, result.get("problemCount"), "格式修正后仍应保留必填业务错误");
            assertEquals(1L, result.get("error"));
            assertEquals(List.of("unchecked"), initialStatuses, "自动校验前不得提前标为通过");

            Map<String, String> saved = mapper.readValue(rowsRef.get().get(0).getDataJson(), Map.class);
            assertEquals("12345", saved.get("设备编码"));
            assertEquals("预防性维修", saved.get("检修类别"));
            assertEquals("2026-01-02", saved.get("实际检修开始日期"));
            assertEquals("12345.00", saved.get("购置金额"));
            assertEquals("3", saved.get("数量"));
            assertEquals("", saved.get("设备名称"), "业务缺失不能被标准化器擅自补齐");

            ArgumentCaptor<List<ImportLog>> logs = ArgumentCaptor.forClass(List.class);
            verify(logRepo).saveAll(logs.capture());
            assertEquals(1, logs.getValue().size(), "同一行的自动修正合并成一条留痕");
            ImportLog log = logs.getValue().get(0);
            assertEquals("standardize", log.getAction());
            assertEquals(2, log.getRowNo());
            List<Map<String, Object>> diff = mapper.readValue(log.getDiffJson(), List.class);
            assertEquals(5, diff.size());
            assertTrue(diff.stream().allMatch(d -> d.get("before") != null && d.get("after") != null && d.get("rule") != null));
        } finally {
            Files.deleteIfExists(input.toPath());
        }
    }

    @Test
    void autoMatchNeverSelectsTopCandidateBelowMinimumHitCount() throws Exception {
        RulePackTemplate bad = template();
        bad.setTemplateCode("T-BAD");
        bad.setDefaultSheet("数据");
        RulePackService.Pack badPack = new RulePackService.Pack();
        badPack.fields.add(field("设备编码", "code", 0));
        badPack.fields.add(field("检修类别", "text", 0));
        RulePackTemplate good = template();
        good.setTemplateCode("T-GOOD");
        good.setDefaultSheet("数据");
        RulePackService.Pack goodPack = pack();
        when(rulePackService.templates()).thenReturn(List.of(bad, good));
        when(rulePackService.allFieldNames()).thenReturn(new LinkedHashSet<>(goodPack.fields.stream().map(RulePackField::getNameNorm).toList()));
        when(rulePackService.pack("T-BAD")).thenReturn(badPack);
        when(rulePackService.pack("T-GOOD")).thenReturn(goodPack);
        when(rulePackService.template("T-BAD")).thenReturn(Optional.of(bad));
        when(rulePackService.template("T-GOOD")).thenReturn(Optional.of(good));
        AtomicReference<ImportBatch> batchRef = new AtomicReference<>();
        AtomicReference<List<StagingRow>> rowsRef = new AtomicReference<>(new ArrayList<>());
        when(batchRepo.save(any(ImportBatch.class))).thenAnswer(inv -> {
            ImportBatch b = inv.getArgument(0);
            b.setId(778L);
            batchRef.set(b);
            return b;
        });
        when(batchRepo.findById(778L)).thenAnswer(inv -> Optional.of(batchRef.get()));
        when(batchRepo.findByIdForUpdate(778L)).thenAnswer(inv -> Optional.of(batchRef.get()));
        when(rowRepo.saveAll(anyList())).thenAnswer(inv -> {
            rowsRef.set(new ArrayList<>(inv.getArgument(0)));
            return inv.getArgument(0);
        });
        when(rowRepo.findByBatchIdOrderByRowNo(778L)).thenAnswer(inv -> rowsRef.get());

        File input = Files.createTempFile("template-match-", ".xlsx").toFile();
        try {
            writeDirtyWorkbook(input);
            Map<String, Object> result = service().uploadFile(input, "match.xlsx", null, null);
            assertEquals("T-GOOD", result.get("templateCode"),
                    "得分最高的 T-BAD 仅命中 2 个字段，不能越过最低 3 字段门槛");
        } finally {
            Files.deleteIfExists(input.toPath());
        }
    }

    @Test
    void importedBatchCannotBeEditedEvenWhenFrontendIsBypassed() {
        StagingRow row = new StagingRow();
        row.setId(1L);
        row.setBatchId(5L);
        row.setDataJson("{\"设备编码\":\"EQ-1\"}");
        ImportBatch owner = new ImportBatch();
        owner.setId(5L);
        owner.setStatus("imported");
        when(rowRepo.findById(1L)).thenReturn(Optional.of(row));
        when(batchRepo.findByIdForUpdate(5L)).thenReturn(Optional.of(owner));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service().updateRowField(1L, "设备编码", "CHANGED"));
        assertTrue(error.getMessage().contains("只读"));
        verify(rowRepo, never()).save(any());
    }

    @Test
    void importedBatchCannotBeEditedThroughLegacyFixEndpoint() throws Exception {
        StagingRow row = new StagingRow();
        row.setId(2L);
        row.setBatchId(5L);
        row.setRowNo(2);
        row.setDataJson("{\"设备编码\":\"EQ-1\"}");
        ImportBatch owner = new ImportBatch();
        owner.setId(5L);
        owner.setStatus("imported");
        when(rowRepo.findByBatchIdAndRowNo(5L, 2)).thenReturn(row);
        when(batchRepo.findByIdForUpdate(5L)).thenReturn(Optional.of(owner));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service().fix(5L, 2, "设备编码", "CHANGED"));

        assertTrue(error.getMessage().contains("只读"));
        verify(rowRepo, never()).save(any());
    }

    @Test
    void issueQueryCanBeRestrictedToTheRowsVisibleInTheDataPool() {
        com.example.equipment.ledger.entity.StagingIssue issue =
                new com.example.equipment.ledger.entity.StagingIssue();
        issue.setBatchId(5L);
        issue.setRowNo(2);
        issue.setFieldName("设备编码");
        issue.setMessage("测试问题");
        when(issueRepo.findByBatchIdAndRowNoInOrderByRowNoAscIdAsc(
                eq(5L), eq(List.of(2, 3)), any(Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(
                        List.of(issue), PageRequest.of(0, 5000), 1));

        Map<String, Object> result = service().issues(5L, null, List.of(2, 3), 1, 5000);

        assertEquals(1L, result.get("totalElements"));
        verify(issueRepo, never()).findByBatchIdOrderByRowNoAscIdAsc(anyLong(), any(Pageable.class));
    }

    @Test
    void automaticImportMatchingIsNotTruncatedToTheDisplayTopFive() {
        RulePackService.Pack threeFieldPack = new RulePackService.Pack();
        threeFieldPack.fields.add(field("设备编码", "code", 0));
        threeFieldPack.fields.add(field("检修类别", "text", 0));
        threeFieldPack.fields.add(field("实际检修开始日期", "date", 0));
        List<RulePackTemplate> candidates = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            RulePackTemplate t = template();
            t.setTemplateCode("T-" + i);
            candidates.add(t);
        }
        when(rulePackService.templates()).thenReturn(candidates);
        when(rulePackService.pack(anyString())).thenReturn(threeFieldPack);
        List<String> headers = List.of("设备编码", "检修类别", "实际检修开始日期");
        LedgerService service = service();

        List<Map<String, Object>> importMatches = service.matchTemplatesForImport(headers);

        assertEquals(6, importMatches.size(), "自动导入必须看到第 6 个及之后的合格候选");
        assertTrue(importMatches.stream().allMatch(m -> ((Number) m.get("hit")).intValue() == 3));
        assertEquals(5, service.matchTemplates(headers).size(), "对外展示仍可保持前 5 个");
    }

    @Test
    void templateDataUsesStoredRowIssueCountsWithoutLoadingAllTemplateIssues() {
        ImportBatch batch = new ImportBatch();
        batch.setId(5L);
        batch.setBatchNo("IMP-CURRENT-PAGE");
        batch.setTemplateCode("T-TEST");
        when(batchRepo.findByTemplateCodeOrderByIdDesc("T-TEST")).thenReturn(List.of(batch));
        StagingRow row = new StagingRow();
        row.setId(10L);
        row.setBatchId(5L);
        row.setRowNo(2);
        row.setIssueCount(7);
        row.setCheckStatus("error");
        row.setDataJson("{\"设备编码\":\"EQ-1\"}");
        when(rowRepo.findByBatchIdInOrderByBatchIdAscRowNoAsc(eq(List.of(5L)), any(Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(
                        List.of(row), PageRequest.of(0, 20), 1));
        when(rulePackService.pack("T-TEST")).thenReturn(pack());

        Map<String, Object> result = service().templateData("T-TEST", 1, 20, false);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
        assertEquals(7, content.get(0).get("issueCount"), "当前页应直接读取校验后持久化的行问题数");
        verify(issueRepo, never()).findByBatchIdIn(anyList());
    }

    @Test
    void rulePackExposesFieldIdAndDictionaryRowIdsForMaintenance() {
        RulePackService.Pack pack = pack();
        pack.template = template();
        pack.fields.get(0).setId(41L);
        when(rulePackService.pack("T-TEST")).thenReturn(pack);
        RulePackDict dict = new RulePackDict();
        dict.setId(51L);
        dict.setTemplateCode("T-TEST");
        dict.setFieldName("检修类别");
        dict.setAllowedValue("预防性维修");
        dict.setEnabled(1);
        when(dictRepo.findByTemplateCodeAndFieldName("T-TEST", "检修类别"))
                .thenReturn(List.of(dict));

        Map<String, Object> rulePack = service().rulePack("T-TEST");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fields = (List<Map<String, Object>>) rulePack.get("fields");
        assertEquals(41L, fields.get(0).get("id"), "字段编辑必须依赖稳定的数据库 id");
        assertEquals(41L, fields.get(0).get("fieldId"));

        Map<String, Object> dicts = service().dicts("T-TEST", "检修类别");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) dicts.get("items");
        assertEquals(1, items.size());
        assertEquals(51L, items.get(0).get("id"));
        assertEquals("预防性维修", items.get(0).get("value"));
    }

    @Test
    void templateIssuePagesUseBatchRowAndIdForStableOrdering() {
        ImportBatch batch = new ImportBatch();
        batch.setId(5L);
        batch.setBatchNo("IMP-ISSUE-PAGE");
        batch.setTemplateCode("T-TEST");
        when(batchRepo.findByTemplateCodeOrderByIdDesc("T-TEST")).thenReturn(List.of(batch));
        com.example.equipment.ledger.entity.StagingIssue issue =
                new com.example.equipment.ledger.entity.StagingIssue();
        issue.setId(9L);
        issue.setBatchId(5L);
        issue.setRowNo(2);
        issue.setFieldName("设备编码");
        when(issueRepo.findByBatchIdInOrderByBatchIdAscRowNoAscIdAsc(
                eq(List.of(5L)), any(Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(
                        List.of(issue), PageRequest.of(0, 20), 1));

        Map<String, Object> result = service().templateIssues("T-TEST", 1, 20, null);

        assertEquals(1L, result.get("total"));
    }

    @Test
    void onlineCellEditLocksBatchAndPersistsTheLatestRow() throws Exception {
        StagingRow row = new StagingRow();
        row.setId(41L);
        row.setBatchId(5L);
        row.setRowNo(2);
        row.setDataJson("{\"设备编码\":\"EQ-OLD\"}");
        ImportBatch owner = new ImportBatch();
        owner.setId(5L);
        owner.setStatus("validated");
        when(rowRepo.findById(41L)).thenReturn(Optional.of(row));
        when(batchRepo.findByIdForUpdate(5L)).thenReturn(Optional.of(owner));

        service().updateRowField(41L, "设备编码", "EQ-NEW");

        verify(batchRepo).findByIdForUpdate(5L);
        verify(rowRepo).save(row);
        assertEquals("EQ-NEW", mapper.readValue(row.getDataJson(), Map.class).get("设备编码"));
    }

    @Test
    void promoteRejectsAnImportedBatchAfterAcquiringTheLock() throws Exception {
        ImportBatch batch = new ImportBatch();
        batch.setId(88L);
        batch.setBatchNo("IMP-LOCK-88");
        batch.setTemplateCode("T-TEST");
        batch.setStatus("imported");
        when(batchRepo.findByIdForUpdate(88L)).thenReturn(Optional.of(batch));

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> service().promote(88L));

        assertTrue(error.getMessage().contains("已入库"));
        verify(rowRepo, never()).findByBatchIdOrderByRowNo(anyLong());
        verify(logRepo, never()).save(any());
        verify(batchRepo, never()).save(any());
    }

    @Test
    void templatePromotionLocksBatchIdsInOrderAndSkipsImportedBatches() throws Exception {
        ImportBatch imported = new ImportBatch();
        imported.setId(9L);
        imported.setStatus("imported");
        ImportBatch first = new ImportBatch();
        first.setId(5L);
        first.setStatus("validated");
        ImportBatch second = new ImportBatch();
        second.setId(7L);
        second.setStatus("validated");
        when(batchRepo.findByTemplateCodeOrderByIdDesc("T-TEST"))
                .thenReturn(List.of(imported, second, first));
        when(batchRepo.findByIdForUpdate(9L)).thenReturn(Optional.of(imported));
        when(batchRepo.findByIdForUpdate(5L)).thenReturn(Optional.of(first));
        when(batchRepo.findByIdForUpdate(7L)).thenReturn(Optional.of(second));
        when(rowRepo.findByBatchIdInOrderByBatchIdAscRowNoAsc(List.of(5L, 7L))).thenReturn(List.of());

        service().promoteTemplate("T-TEST");

        org.mockito.InOrder lockOrder = inOrder(batchRepo);
        lockOrder.verify(batchRepo).findByIdForUpdate(5L);
        lockOrder.verify(batchRepo).findByIdForUpdate(7L);
        lockOrder.verify(batchRepo).findByIdForUpdate(9L);
        verify(rowRepo).findByBatchIdInOrderByBatchIdAscRowNoAsc(List.of(5L, 7L));
        verify(batchRepo).save(first);
        verify(batchRepo).save(second);
        verify(batchRepo, never()).save(imported);
        assertEquals("imported", first.getStatus());
        assertEquals("imported", second.getStatus());
    }

    @Test
    void validateLocksBatchBeforeReadingRows() throws Exception {
        ImportBatch batch = new ImportBatch();
        batch.setId(88L);
        batch.setBatchNo("IMP-LOCK-88");
        batch.setTemplateCode("T-TEST");
        batch.setHeadersJson("[]");
        batch.setStatus("parsed");
        when(batchRepo.findByIdForUpdate(88L)).thenReturn(Optional.of(batch));
        when(rowRepo.findByBatchIdOrderByRowNo(88L)).thenReturn(List.of());
        when(rulePackService.pack("T-TEST")).thenReturn(new RulePackService.Pack());

        Map<String, Object> result = service().validate(88L);

        org.mockito.InOrder order = inOrder(batchRepo, rowRepo);
        order.verify(batchRepo).findByIdForUpdate(88L);
        order.verify(rowRepo).findByBatchIdOrderByRowNo(88L);
        assertEquals(0, result.get("totalRows"));
        assertEquals("validated", batch.getStatus());
    }

    @Test
    void validateRejectsMissingBatchAfterLockWithoutReadingOrWritingRows() {
        when(batchRepo.findByIdForUpdate(404L)).thenReturn(Optional.empty());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service().validate(404L));

        assertTrue(error.getMessage().contains("批次不存在"));
        verify(rowRepo, never()).findByBatchIdOrderByRowNo(anyLong());
        verify(rowRepo, never()).saveAll(anyList());
        verify(issueRepo, never()).deleteByBatchId(anyLong());
        verify(batchRepo, never()).save(any());
    }

    @Test
    void promoteUsesTheSameBatchLockAsOfflineReimport() throws Exception {
        ImportBatch batch = new ImportBatch();
        batch.setId(88L);
        batch.setBatchNo("IMP-LOCK-88");
        batch.setTemplateCode("T-TEST");
        batch.setStatus("validated");
        when(batchRepo.findByIdForUpdate(88L)).thenReturn(Optional.of(batch));
        RulePackService.Pack pack = pack();
        pack.template = template();
        when(rulePackService.pack("T-TEST")).thenReturn(pack);
        when(rowRepo.findByBatchIdOrderByRowNo(88L)).thenReturn(List.of());

        service().promote(88L);

        verify(batchRepo).findByIdForUpdate(88L);
        assertEquals("imported", batch.getStatus());
    }

    @Test
    void validateTemplateLocksEveryBatchBeforeReadingRows() {
        ImportBatch first = validationBatch(1L);
        ImportBatch second = validationBatch(2L);
        when(batchRepo.findByTemplateCodeOrderByIdDesc("T-TEST")).thenReturn(List.of(second, first));
        when(batchRepo.findByIdForUpdate(1L)).thenReturn(Optional.of(first));
        when(batchRepo.findByIdForUpdate(2L)).thenReturn(Optional.of(second));
        when(rowRepo.findByBatchIdOrderByRowNo(anyLong())).thenReturn(List.of());
        when(rulePackService.pack("T-TEST")).thenReturn(pack());

        service().validateTemplate("T-TEST");

        InOrder order = inOrder(batchRepo, rowRepo);
        order.verify(batchRepo).findByIdForUpdate(1L);
        order.verify(batchRepo).findByIdForUpdate(2L);
        order.verify(rowRepo).findByBatchIdOrderByRowNo(2L);
    }

    @Test
    void validateTemplateStopsWhenCandidateDisappearsBeforeLock() {
        ImportBatch missing = validationBatch(1L);
        when(batchRepo.findByTemplateCodeOrderByIdDesc("T-TEST")).thenReturn(List.of(missing));
        when(batchRepo.findByIdForUpdate(1L)).thenReturn(Optional.empty());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service().validateTemplate("T-TEST"));

        assertTrue(error.getMessage().contains("已删除"));
        verify(rowRepo, never()).findByBatchIdOrderByRowNo(anyLong());
        verify(issueRepo, never()).deleteByBatchId(anyLong());
        verify(issueRepo, never()).saveAll(anyList());
    }

    private ImportBatch validationBatch(Long id) {
        ImportBatch batch = new ImportBatch();
        batch.setId(id);
        batch.setBatchNo("IMP-TEST-" + id);
        batch.setTemplateCode("T-TEST");
        batch.setStatus("parsed");
        batch.setTotalRows(0);
        return batch;
    }

    private LedgerService service() {
        return new LedgerService(
                mock(TemplateService.class), new ExcelService(), new StandardizeService(),
                mock(RuleEngine.class), new RuleEngineV2(rulePackService, refValueService), rulePackService,
                refValueService, mock(LedgerTableService.class), mock(RulePackTemplateRepository.class),
                mock(RulePackFieldRepository.class), dictRepo,
                mock(LedgerTemplateRepository.class), mock(LedgerRuleRepository.class), batchRepo,
                rowRepo, issueRepo, logRepo, mock(EquipmentRepository.class),
                mock(TemplateDraftService.class), mock(TemplateDraftRepository.class));
    }

    private RulePackTemplate template() {
        RulePackTemplate t = new RulePackTemplate();
        t.setTemplateCode("T-TEST");
        t.setTemplateName("标准化链路测试");
        t.setCategory("测试");
        t.setDefaultSheet("数据");
        t.setDataStartRow(1);
        t.setFieldCount(6);
        t.setDictCount(1);
        return t;
    }

    private RulePackService.Pack pack() {
        RulePackService.Pack p = new RulePackService.Pack();
        p.fields.add(field("设备编码", "code", 0));
        p.fields.add(field("检修类别", "dictionary", 0));
        p.fields.add(field("实际检修开始日期", "date", 0));
        p.fields.add(field("购置金额", "number", 0));
        p.fields.add(field("数量", "integer", 0));
        p.fields.add(field("设备名称", "text", 1));
        p.dictByField.put("检修类别", new LinkedHashSet<>(List.of("预防性维修", "故障类维修")));
        p.blankEquivalents.addAll(List.of("-", "/", "无", "N/A", "NULL"));
        return p;
    }

    private RulePackField field(String name, String type, int required) {
        RulePackField f = new RulePackField();
        f.setName(name + (required == 1 ? "*" : ""));
        f.setNameNorm(name);
        f.setDataType(type);
        f.setRequired(required);
        f.setEnabled(1);
        return f;
    }

    private void writeDirtyWorkbook(File file) throws Exception {
        try (Workbook wb = new XSSFWorkbook(); FileOutputStream out = new FileOutputStream(file)) {
            Sheet sheet = wb.createSheet("数据");
            String[] heads = {"设备编码", "检修类别", "实际检修开始日期", "购置金额", "数量", "设备名称"};
            String[] values = {"１２３４５", " 预防性维修 ", "2026/1/2", "12,345.00", "3.0", ""};
            Row head = sheet.createRow(0);
            Row row = sheet.createRow(1);
            for (int i = 0; i < heads.length; i++) {
                head.createCell(i).setCellValue(heads[i]);
                row.createCell(i).setCellValue(values[i]);
            }
            wb.write(out);
        }
    }
}
