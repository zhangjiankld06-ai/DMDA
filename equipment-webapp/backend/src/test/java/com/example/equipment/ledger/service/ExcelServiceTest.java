package com.example.equipment.ledger.service;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ExcelServiceTest {

    private static final String[] HEADERS = {
            "序号", "设备编码*", "设备位号", "设备名称", "功能位置编码", "工单编号",
            "检修专业*", "实际检修开始日期", "实际检修结束日期", "检修类别",
            "主要工作内容*", "维修单位*", "备注"
    };

    @Test
    void parsesConfiguredSheetFromDataStartRowAndSkipsInstructionsAndExamples() throws Exception {
        byte[] workbook = workbook();
        Set<String> known = Set.of("序号", "设备编码", "设备位号", "设备名称", "功能位置编码",
                "工单编号", "检修专业", "实际检修开始日期", "实际检修结束日期", "检修类别",
                "主要工作内容", "维修单位", "备注");

        ExcelService.Parsed parsed = new ExcelService().parse(
                new ByteArrayInputStream(workbook), known, "检修记录——非工单版", 6, Set.of());

        assertEquals(0, parsed.headerRowIndex);
        assertEquals(2, parsed.rows.size(), "第2～5行说明和示例不得进入数据池");
        assertEquals("6", parsed.rows.get(0).get("__row_no__"));
        assertEquals("EQ-REAL-1", parsed.rows.get(0).get("设备编码"));
        assertEquals("7", parsed.rows.get(1).get("__row_no__"));
        assertEquals("EQ-REAL-2", parsed.rows.get(1).get("设备编码"));
    }

    @Test
    void excludesCollectionOnlyColumnFromHeadersAndRows() throws Exception {
        byte[] workbook = workbook();
        Set<String> known = Set.of("序号", "设备编码", "设备位号", "设备名称", "功能位置编码",
                "工单编号", "检修专业", "实际检修开始日期", "实际检修结束日期", "检修类别",
                "主要工作内容", "维修单位", "备注");

        ExcelService.Parsed parsed = new ExcelService().parse(
                new ByteArrayInputStream(workbook), known, "检修记录——非工单版", 6, Set.of("备注"));

        assertFalse(parsed.headers.contains("备注"));
        assertFalse(parsed.rows.get(0).containsKey("备注"));
        assertEquals("更换机封", parsed.rows.get(0).get("主要工作内容"));
    }

    @Test
    void formulaNumericAndDateResultsMatchOrdinaryCellFormatting() throws Exception {
        byte[] bytes;
        try (Workbook wb = new XSSFWorkbook(); java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            Sheet s = wb.createSheet("数据");
            Row h = s.createRow(0);
            h.createCell(0).setCellValue("设备编码");
            h.createCell(1).setCellValue("日期");
            Row r = s.createRow(1);
            r.createCell(0).setCellFormula("12344+1");
            r.createCell(1).setCellFormula("DATE(2026,1,2)");
            org.apache.poi.ss.usermodel.CellStyle date = wb.createCellStyle();
            date.setDataFormat(wb.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd"));
            r.getCell(1).setCellStyle(date);
            var evaluator = wb.getCreationHelper().createFormulaEvaluator();
            evaluator.evaluateAll();
            assertEquals(12345, r.getCell(0).getNumericCellValue(), "公式缓存本身应正确");
            assertEquals(org.apache.poi.ss.usermodel.CellType.FORMULA, r.getCell(0).getCellType());
            assertEquals(org.apache.poi.ss.usermodel.CellType.FORMULA, r.getCell(1).getCellType());
            wb.write(out);
            bytes = out.toByteArray();
        }
        ExcelService.Parsed parsed = new ExcelService().parse(
                new java.io.ByteArrayInputStream(bytes), Set.of("设备编码", "日期"), "数据", 1, Set.of());
        assertEquals("12345", parsed.rows.get(0).get("设备编码"), "公式数值编码不应多 .0");
        assertEquals("2026-01-02", parsed.rows.get(0).get("日期"), "公式日期应与普通日期一致");
    }

    private byte[] workbook() throws Exception {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.createSheet("字典").createRow(0).createCell(0).setCellValue("字典值");
            Sheet s = wb.createSheet("检修记录——非工单版");
            Row header = s.createRow(0);
            for (int i = 0; i < HEADERS.length; i++) header.createCell(i).setCellValue(HEADERS[i]);
            s.createRow(1).createCell(1).setCellValue("填写说明：不上传到系统");
            for (int r = 2; r <= 4; r++) {
                Row example = s.createRow(r);
                example.createCell(1).setCellValue("EQ-EXAMPLE-" + r);
                example.createCell(12).setCellValue("示例备注");
            }
            dataRow(s.createRow(5), "EQ-REAL-1", "更换机封", "内部备注");
            dataRow(s.createRow(6), "EQ-REAL-2", "轴承检查", "不上传备注");
            wb.write(out);
            return out.toByteArray();
        }
    }

    private void dataRow(Row row, String code, String work, String remark) {
        row.createCell(0).setCellValue(1);
        row.createCell(1).setCellValue(code);
        row.createCell(6).setCellValue("动设备专业");
        row.createCell(7).setCellValue("2026-11-01");
        row.createCell(8).setCellValue("2026-11-02");
        row.createCell(9).setCellValue("预防性维修");
        row.createCell(10).setCellValue(work);
        row.createCell(11).setCellValue("吉林石化外部维修");
        row.createCell(12).setCellValue(remark);
    }
}
