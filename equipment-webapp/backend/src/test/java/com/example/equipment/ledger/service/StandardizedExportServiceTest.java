package com.example.equipment.ledger.service;

import com.example.equipment.ledger.entity.ImportBatch;
import com.example.equipment.ledger.entity.ImportLog;
import com.example.equipment.ledger.entity.StagingIssue;
import com.example.equipment.ledger.entity.StagingRow;
import com.example.equipment.ledger.repository.ImportBatchRepository;
import com.example.equipment.ledger.repository.ImportLogRepository;
import com.example.equipment.ledger.repository.StagingIssueRepository;
import com.example.equipment.ledger.repository.StagingRowRepository;
import com.example.equipment.rulepack.entity.RulePackField;
import com.example.equipment.rulepack.service.RulePackService;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StandardizedExportServiceTest {

    private final ImportBatchRepository batchRepo = mock(ImportBatchRepository.class);
    private final StagingRowRepository rowRepo = mock(StagingRowRepository.class);
    private final StagingIssueRepository issueRepo = mock(StagingIssueRepository.class);
    private final ImportLogRepository logRepo = mock(ImportLogRepository.class);
    private final RulePackService rulePackService = mock(RulePackService.class);
    private final StandardizedExportService service = new StandardizedExportService(
            batchRepo, rowRepo, issueRepo, logRepo, rulePackService);

    @Test
    void exportsEditableTemplateWithProblemMarksAndTrace() throws Exception {
        ImportBatch batch = new ImportBatch();
        batch.setId(99L);
        batch.setBatchNo("IMP-TEST-099");
        batch.setTemplateCode("T-TEST");
        when(batchRepo.findById(99L)).thenReturn(Optional.of(batch));

        StagingRow row = new StagingRow();
        row.setId(1234L);
        row.setBatchId(99L);
        row.setRowNo(6);
        row.setDataJson("{\"__row_no__\":\"6\",\"设备编码\":\"EQ-1\",\"检修类别\":\"错误类别\",\"数量\":\"2\",\"备注\":\"内部辅助列\"}");
        when(rowRepo.countByBatchId(99L)).thenReturn(1L);
        when(rowRepo.findByBatchIdOrderByRowNo(eq(99L), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(row), PageRequest.of(0, 200), 1));

        StagingIssue issue = new StagingIssue();
        issue.setBatchId(99L);
        issue.setRowNo(6);
        issue.setFieldName("检修类别");
        issue.setSeverity("错误");
        issue.setMessage("值不在字典中");
        issue.setCurrentValue("错误类别");
        when(issueRepo.countByBatchId(99L)).thenReturn(1L);
        when(issueRepo.findByBatchIdAndRowNoIn(eq(99L), anyCollection())).thenReturn(List.of(issue));
        when(issueRepo.findByBatchIdOrderByRowNoAscIdAsc(eq(99L), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(issue), PageRequest.of(0, 200), 1));

        ImportLog log = new ImportLog();
        log.setBatchId(99L);
        log.setRowNo(6);
        log.setAction("standardize");
        log.setDiffJson("[{\"field\":\"数量\",\"before\":\"2.0\",\"after\":\"2\",\"rule\":\"number\"}]");
        when(logRepo.findByBatchIdAndActionOrderByIdAsc(eq(99L), eq("standardize"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(log), PageRequest.of(0, 200), 1));

        RulePackService.Pack pack = new RulePackService.Pack();
        pack.fields.add(field("设备编码"));
        pack.fields.add(field("检修类别"));
        pack.fields.add(field("数量"));
        pack.fields.add(field("备注"));
        pack.excludedFields.add("备注");
        when(rulePackService.pack("T-TEST")).thenReturn(pack);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.write(99L, out);
        verify(rowRepo, never()).findByBatchIdOrderByRowNo(99L);
        verify(issueRepo, never()).findByBatchIdOrderByRowNoAsc(99L);
        verify(logRepo, never()).findByBatchIdOrderByIdAsc(99L);
        byte[] bytes = out.toByteArray();
        assertEquals("IMP-TEST-099_标准化数据.xlsx", service.fileName(99L));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            assertEquals(4, wb.getNumberOfSheets());
            assertEquals("标准化数据", wb.getSheetName(0));
            assertEquals("问题清单", wb.getSheetName(1));
            assertEquals("自动修正记录", wb.getSheetName(2));
            assertEquals("使用说明", wb.getSheetName(3));

            Sheet data = wb.getSheet("标准化数据");
            assertEquals(4, data.getRow(0).getLastCellNum(), "数据页仅增加隐藏回填行 ID，不增加可见干扰列");
            assertEquals("数量", data.getRow(0).getCell(2).getStringCellValue());
            assertEquals("__row_id__", data.getRow(0).getCell(3).getStringCellValue());
            assertTrue(data.isColumnHidden(3), "回填行 ID 必须隐藏，且排序时能与业务数据一起移动");
            assertEquals("1234", data.getRow(1).getCell(3).getStringCellValue());
            assertEquals("错误类别", data.getRow(1).getCell(1).getStringCellValue());
            assertEquals(IndexedColors.RED.getIndex(), wb.getFontAt(data.getRow(1).getCell(1).getCellStyle().getFontIndex()).getColor());
            assertEquals(IndexedColors.ROSE.getIndex(), data.getRow(1).getCell(1).getCellStyle().getFillForegroundColor());
            assertNotEquals(IndexedColors.RED.getIndex(), wb.getFontAt(data.getRow(1).getCell(0).getCellStyle().getFontIndex()).getColor());
            assertEquals(HorizontalAlignment.CENTER, data.getRow(1).getCell(0).getCellStyle().getAlignment());
            assertEquals(VerticalAlignment.CENTER, data.getRow(1).getCell(0).getCellStyle().getVerticalAlignment());
            assertNotNull(data.getPaneInformation(), "数据页应冻结首行");
            assertNotNull(((XSSFSheet) data).getCTWorksheet().getAutoFilter(), "数据页应启用筛选");
            assertEquals("A1:D2", ((XSSFSheet) data).getCTWorksheet().getAutoFilter().getRef(),
                    "筛选和排序范围必须包含隐藏行 ID，否则排序后 ID 会与业务值脱节");

            Sheet issues = wb.getSheet("问题清单");
            assertEquals("6", issues.getRow(1).getCell(1).getStringCellValue());
            assertEquals("检修类别", issues.getRow(1).getCell(2).getStringCellValue());
            assertEquals("值不在字典中", issues.getRow(1).getCell(4).getStringCellValue());

            Sheet changes = wb.getSheet("自动修正记录");
            assertEquals("2.0", changes.getRow(1).getCell(3).getStringCellValue());
            assertEquals("2", changes.getRow(1).getCell(4).getStringCellValue());
            assertEquals("数字格式", changes.getRow(1).getCell(5).getStringCellValue());
            assertTrue(wb.getSheet("使用说明").getRow(8).getCell(1).getStringCellValue().contains("资料上传"));
        }

        ExcelService.Parsed reparsed = new ExcelService().parse(
                new ByteArrayInputStream(bytes), Set.of("设备编码", "检修类别", "数量", "备注"),
                "标准化数据", 6, Set.of());
        assertEquals(1, reparsed.rows.size(), "即使原模板数据从第 6 行开始，标准化导出文件也应从第 2 行完整回传");
        assertEquals("EQ-1", reparsed.rows.get(0).get("设备编码"));
        assertEquals("错误类别", reparsed.rows.get(0).get("检修类别"));
        assertFalse(reparsed.rows.get(0).containsKey("__row_id__"), "普通资料上传生成新批次时不得采集技术回填列");
    }

    private RulePackField field(String name) {
        RulePackField f = new RulePackField();
        f.setNameNorm(name);
        return f;
    }
}
