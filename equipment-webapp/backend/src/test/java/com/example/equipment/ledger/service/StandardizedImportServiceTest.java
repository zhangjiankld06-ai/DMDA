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
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

class StandardizedImportServiceTest {

    private static final long BATCH_ID = 55L;
    private static final String BATCH_NO = "IMP-LEGACY-055";

    private final ImportBatchRepository batchRepo = mock(ImportBatchRepository.class);
    private final StagingRowRepository rowRepo = mock(StagingRowRepository.class);
    private final StagingIssueRepository issueRepo = mock(StagingIssueRepository.class);
    private final ImportLogRepository logRepo = mock(ImportLogRepository.class);
    private final RulePackService rulePackService = mock(RulePackService.class);
    private final LedgerService ledgerService = mock(LedgerService.class);
    private final StandardizedImportService service = new StandardizedImportService(
            batchRepo, rowRepo, issueRepo, logRepo, rulePackService, ledgerService);
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void legacyExportMatchesUniqueSequenceInsteadOfExcelPosition() throws Exception {
        List<StagingRow> existing = arrangeEditableBatch("validated");

        Map<String, Object> result = service.importExcel(BATCH_ID, workbook(BATCH_NO,
                List.of("序号", "设备名称", "检修类别"),
                List.of(
                        values("6", "第二行已修改", "预防性维修"),
                        values("5", "第一行已修改", "预知性维修")),
                null));

        assertEquals(2, result.get("totalRows"));
        assertEquals(2, result.get("updatedRows"));
        assertEquals(3, result.get("changedCells"));
        assertEquals(true, result.get("autoValidated"));
        assertEquals("第一行已修改", data(existing.get(0)).get("设备名称"));
        assertEquals("预知性维修", data(existing.get(0)).get("检修类别"));
        assertEquals("第二行已修改", data(existing.get(1)).get("设备名称"));
        assertEquals("6", data(existing.get(0)).get("__row_no__"), "技术行号不能被 Excel 覆盖");
        verify(ledgerService).validate(BATCH_ID);
        ArgumentCaptor<ImportBatch> savedBatch = ArgumentCaptor.forClass(ImportBatch.class);
        verify(batchRepo).save(savedBatch.capture());
        assertEquals(List.of("序号", "设备名称", "检修类别"),
                mapper.readValue(savedBatch.getValue().getHeadersJson(), List.class),
                "自动校验必须使用回填文件的实际表头，不能沿用原文件的缺列/多列");

        ArgumentCaptor<List<ImportLog>> logs = ArgumentCaptor.forClass(List.class);
        verify(logRepo).saveAll(logs.capture());
        assertEquals(2, logs.getValue().size());
        assertTrue(logs.getValue().stream().allMatch(x -> "offline_import".equals(x.getAction())));
        List<Map<String, Object>> firstDiff = mapper.readValue(logs.getValue().get(0).getDiffJson(), List.class);
        assertEquals("设备名称", firstDiff.get(0).get("field"));
        assertEquals("第一行", firstDiff.get(0).get("before"));
        assertEquals("第一行已修改", firstDiff.get(0).get("after"));
    }

    @Test
    void hiddenRowIdTakesPrecedenceOverChangedBusinessSequence() throws Exception {
        List<StagingRow> existing = arrangeEditableBatch("validated");

        Map<String, Object> result = service.importExcel(BATCH_ID, workbook(BATCH_NO,
                List.of("序号", "设备名称", "检修类别"),
                List.of(
                        values("相同序号", "按ID更新第二行", "预防性维修"),
                        values("相同序号", "按ID更新第一行", "预防性维修")),
                List.of("102", "101")));

        assertEquals(2, result.get("updatedRows"));
        assertEquals("按ID更新第一行", data(existing.get(0)).get("设备名称"));
        assertEquals("按ID更新第二行", data(existing.get(1)).get("设备名称"));
    }

    @Test
    void rejectsWorkbookExportedFromAnotherBatchWithoutWrites() throws Exception {
        arrangeEditableBatch("validated");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.importExcel(BATCH_ID, workbook("IMP-OTHER-999",
                        List.of("序号", "设备名称", "检修类别"),
                        List.of(values("5", "修改", "预防性维修")), null)));

        assertTrue(error.getMessage().contains("不属于当前批次"));
        verifyNoWrites();
    }

    @Test
    void rejectsDuplicateLegacySequenceWithoutWrites() throws Exception {
        arrangeEditableBatch("validated");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.importExcel(BATCH_ID, workbook(BATCH_NO,
                        List.of("序号", "设备名称", "检修类别"),
                        List.of(
                                values("5", "修改A", "预防性维修"),
                                values("5", "修改B", "预防性维修")), null)));

        assertTrue(error.getMessage().contains("重复序号"));
        verifyNoWrites();
    }

    @Test
    void rejectsMissingLegacyRowsWithoutPartialUpdate() throws Exception {
        arrangeEditableBatch("validated");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.importExcel(BATCH_ID, workbook(BATCH_NO,
                        List.of("序号", "设备名称", "检修类别"),
                        List.of(values("5", "只上传一行", "预防性维修")), null)));

        assertTrue(error.getMessage().contains("缺少"));
        verifyNoWrites();
    }

    @Test
    void rejectsMissingTemplateColumnWithoutWrites() throws Exception {
        arrangeEditableBatch("validated");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.importExcel(BATCH_ID, workbook(BATCH_NO,
                        List.of("序号", "设备名称"),
                        List.of(values("5", "修改")), null)));

        assertTrue(error.getMessage().contains("缺少列"));
        verifyNoWrites();
    }

    @Test
    void importedBatchRemainsReadOnly() throws Exception {
        arrangeEditableBatch("imported");

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service.importExcel(BATCH_ID, workbook(BATCH_NO,
                        List.of("序号", "设备名称", "检修类别"),
                        List.of(values("5", "修改", "预防性维修")), null)));

        assertTrue(error.getMessage().contains("只读"));
        verifyNoWrites();
    }

    @Test
    void emptyRulePackUsesTheSameExistingFieldFallbackAsExport() throws Exception {
        List<StagingRow> existing = arrangeEditableBatch("validated");
        when(rulePackService.pack("T-TEST")).thenReturn(new RulePackService.Pack());

        Map<String, Object> result = service.importExcel(BATCH_ID, workbook(BATCH_NO,
                List.of("序号", "设备名称", "检修类别"),
                List.of(
                        values("5", "回退字段已修改", "预防性维修"),
                        values("6", "第二行", "预防性维修")), null));

        assertEquals(1, result.get("updatedRows"));
        assertEquals("回退字段已修改", data(existing.get(0)).get("设备名称"));
    }

    @Test
    void checkedExceptionsAreConfiguredToRollbackTheWholeImport() throws Exception {
        Transactional transactional = StandardizedImportService.class
                .getMethod("importExcel", Long.class, org.springframework.web.multipart.MultipartFile.class)
                .getAnnotation(Transactional.class);

        assertNotNull(transactional);
        assertTrue(List.of(transactional.rollbackFor()).contains(Exception.class),
                "校验等受检异常也必须回滚行更新、留痕和问题删除");
    }

    @Test
    void largeImportResetsEveryRowsStaleIssueStateWithoutAutoValidation() throws Exception {
        int count = 2001;
        ImportBatch batch = new ImportBatch();
        batch.setId(BATCH_ID);
        batch.setBatchNo(BATCH_NO);
        batch.setTemplateCode("T-TEST");
        batch.setStatus("validated");
        batch.setTotalRows(count);
        when(batchRepo.findByIdForUpdate(BATCH_ID)).thenReturn(Optional.of(batch));
        RulePackService.Pack pack = new RulePackService.Pack();
        pack.fields.add(field("序号"));
        pack.fields.add(field("设备名称"));
        pack.fields.add(field("检修类别"));
        when(rulePackService.pack("T-TEST")).thenReturn(pack);

        List<StagingRow> existing = new ArrayList<>();
        List<Map<String, String>> excel = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            StagingRow row = existing(10000L + i, i + 2, String.valueOf(i), "相同");
            row.setCheckStatus("error");
            row.setIssueCount(3);
            existing.add(row);
            excel.add(values(String.valueOf(i), i == 0 ? "仅第一行修改" : "相同", "预防性维修"));
        }
        when(rowRepo.findByBatchIdOrderByRowNo(BATCH_ID)).thenReturn(existing);

        Map<String, Object> result = service.importExcel(BATCH_ID, workbook(BATCH_NO,
                List.of("序号", "设备名称", "检修类别"), excel, null));

        assertEquals(false, result.get("autoValidated"));
        ArgumentCaptor<List<StagingRow>> savedRows = ArgumentCaptor.forClass(List.class);
        verify(rowRepo, times(1)).saveAll(savedRows.capture());
        assertEquals(count, savedRows.getValue().size(), "大批次必须重置并保存全部行，而不是只保存变化行");
        assertTrue(savedRows.getValue().stream().allMatch(
                row -> "unchecked".equals(row.getCheckStatus()) && row.getIssueCount() == 0));
        verify(issueRepo, times(1)).deleteByBatchId(BATCH_ID);
        verify(ledgerService, never()).validate(anyLong());
    }

    private List<StagingRow> arrangeEditableBatch(String status) throws Exception {
        ImportBatch batch = new ImportBatch();
        batch.setId(BATCH_ID);
        batch.setBatchNo(BATCH_NO);
        batch.setTemplateCode("T-TEST");
        batch.setStatus(status);
        batch.setTotalRows(2);
        when(batchRepo.findByIdForUpdate(BATCH_ID)).thenReturn(Optional.of(batch));

        List<StagingRow> rows = new ArrayList<>();
        rows.add(existing(101L, 6, "5", "第一行"));
        rows.add(existing(102L, 7, "6", "第二行"));
        when(rowRepo.findByBatchIdOrderByRowNo(BATCH_ID)).thenReturn(rows);

        RulePackService.Pack pack = new RulePackService.Pack();
        pack.fields.add(field("序号"));
        pack.fields.add(field("设备名称"));
        pack.fields.add(field("检修类别"));
        when(rulePackService.pack("T-TEST")).thenReturn(pack);
        when(ledgerService.validate(BATCH_ID)).thenReturn(new LinkedHashMap<>(Map.of(
                "totalRows", 2, "problemCount", 0, "error", 0L, "warning", 0L)));
        return rows;
    }

    private StagingRow existing(Long id, int rowNo, String sequence, String name) throws Exception {
        StagingRow row = new StagingRow();
        row.setId(id);
        row.setBatchId(BATCH_ID);
        row.setRowNo(rowNo);
        row.setCheckStatus("ok");
        row.setDataJson(mapper.writeValueAsString(new LinkedHashMap<>(Map.of(
                "__row_no__", String.valueOf(rowNo),
                "序号", sequence,
                "设备名称", name,
                "检修类别", "预防性维修"))));
        return row;
    }

    private RulePackField field(String name) {
        RulePackField field = new RulePackField();
        field.setNameNorm(name);
        return field;
    }

    private Map<String, String> values(String... cells) {
        Map<String, String> values = new LinkedHashMap<>();
        if (cells.length > 0) values.put("序号", cells[0]);
        if (cells.length > 1) values.put("设备名称", cells[1]);
        if (cells.length > 2) values.put("检修类别", cells[2]);
        return values;
    }

    private Map<String, String> data(StagingRow row) throws Exception {
        return mapper.readValue(row.getDataJson(), Map.class);
    }

    private MockMultipartFile workbook(String batchNo, List<String> headers,
                                       List<Map<String, String>> rows, List<String> rowIds) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet data = wb.createSheet("标准化数据");
            Row head = data.createRow(0);
            int columnCount = headers.size() + (rowIds == null ? 0 : 1);
            for (int c = 0; c < headers.size(); c++) head.createCell(c).setCellValue(headers.get(c));
            if (rowIds != null) {
                head.createCell(headers.size()).setCellValue("__row_id__");
                data.setColumnHidden(headers.size(), true);
            }
            for (int r = 0; r < rows.size(); r++) {
                Row row = data.createRow(r + 1);
                for (int c = 0; c < headers.size(); c++) {
                    row.createCell(c).setCellValue(rows.get(r).getOrDefault(headers.get(c), ""));
                }
                if (rowIds != null) row.createCell(headers.size()).setCellValue(rowIds.get(r));
            }
            Sheet help = wb.createSheet("使用说明");
            help.createRow(0).createCell(0).setCellValue("导出批次");
            help.getRow(0).createCell(1).setCellValue(batchNo);
            wb.write(out);
        }
        return new MockMultipartFile("file", "modified.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", out.toByteArray());
    }

    private void verifyNoWrites() throws Exception {
        verify(rowRepo, never()).saveAll(anyList());
        verify(rowRepo, never()).save(any());
        verify(logRepo, never()).saveAll(anyList());
        verify(batchRepo, never()).save(any());
        verify(ledgerService, never()).validate(anyLong());
    }
}
