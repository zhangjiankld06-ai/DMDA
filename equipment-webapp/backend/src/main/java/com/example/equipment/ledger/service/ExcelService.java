package com.example.equipment.ledger.service;

import com.example.equipment.ledger.entity.LedgerTemplate;
import com.example.equipment.ledger.entity.StagingIssue;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Excel 解析与报告生成（Apache POI） */
@Service
public class ExcelService {

    /** 解析结果 */
    public static class Parsed {
        public List<String> headers = new ArrayList<>();
        public List<Map<String, String>> rows = new ArrayList<>();
        public int headerRowIndex = 0;
    }

    /**
     * 解析 Excel：自动定位表头行（取命中模板字段最多的一行），逐行读取为 {中文列名: 值}
     */
    public Parsed parse(InputStream in, LedgerTemplate tpl, TemplateService templateService) throws Exception {
        Set<String> names = new HashSet<>();
        for (Map<String, Object> f : templateService.fields(tpl)) {
            names.add(String.valueOf(f.get("cn")));
        }
        return parse(in, names, null, null, Collections.emptySet());
    }

    /** 字段名规范化：去掉必填标记 * 与首尾空白 */
    public static String normField(String s) {
        if (s == null) return "";
        String t = s.trim();
        while (t.endsWith("*")) t = t.substring(0, t.length() - 1).trim();
        return t;
    }

    /**
     * 解析 Excel（规则包版）：knownFields 为已知字段名集合（已规范化）
     * 表头行 = 前 10 行中命中已知字段最多的一行；数据行 key 使用规范化后的字段名
     */
    public Parsed parse(InputStream in, Set<String> knownFields) throws Exception {
        return parse(in, knownFields, null, null, Collections.emptySet());
    }

    /**
     * 按模板元数据解析：匹配完成后可指定 Sheet、数据起始行和仅采集辅助列。
     * dataStartRow 使用 Excel 的 1 基行号；excludedFields 不进入表头、数据池或正式专表。
     */
    public Parsed parse(InputStream in, Set<String> knownFields, String defaultSheet,
                        Integer dataStartRow, Set<String> excludedFields) throws Exception {
        Parsed p = new Parsed();
        Set<String> known = new HashSet<>();
        for (String s : knownFields) known.add(normField(s));
        Set<String> excluded = new HashSet<>();
        if (excludedFields != null) {
            for (String s : excludedFields) excluded.add(normField(s));
        }

        try (Workbook wb = WorkbookFactory.create(in)) {
            Sheet sheet = defaultSheet == null || defaultSheet.isBlank() ? null : wb.getSheet(defaultSheet);
            if (sheet == null) sheet = wb.getSheetAt(0);
            int bestRow = 0, bestHit = -1;
            for (int r = 0; r <= Math.min(9, sheet.getLastRowNum()); r++) {
                Row row = sheet.getRow(r);
                if (row == null) continue;
                int hit = 0;
                for (int c = 0; c < row.getLastCellNum(); c++) {
                    String v = normField(cellText(row.getCell(c)));
                    if (!v.isEmpty() && known.contains(v)) hit++;
                }
                if (hit > bestHit) {
                    bestHit = hit;
                    bestRow = r;
                }
            }
            p.headerRowIndex = bestRow;
            Row header = sheet.getRow(bestRow);
            if (header == null) return p;
            boolean standardizedSheet = "标准化数据".equals(wb.getSheetName(wb.getSheetIndex(sheet)));
            List<Integer> columns = new ArrayList<>();
            for (int c = 0; c < header.getLastCellNum(); c++) {
                String text = cellText(header.getCell(c));
                if (excluded.contains(normField(text))) continue;
                if (standardizedSheet && StandardizedImportService.ROW_ID_HEADER.equals(normField(text))) continue;
                columns.add(c);
                p.headers.add(text);
            }
            // 系统标准化导出固定为“第 1 行表头、第 2 行起数据”，不能套用原模板的说明行/示例行起始位置。
            int firstDataRow = standardizedSheet ? bestRow + 1
                    : dataStartRow == null ? bestRow + 1 : Math.max(bestRow + 1, dataStartRow - 1);
            for (int r = firstDataRow; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                if (row == null) continue;
                Map<String, String> m = new LinkedHashMap<>();
                boolean allBlank = true;
                for (int i = 0; i < columns.size(); i++) {
                    String key = normField(p.headers.get(i));
                    if (key.isEmpty()) continue;
                    String v = cellText(row.getCell(columns.get(i)));
                    if (v != null && !v.isBlank()) allBlank = false;
                    // 保留原始单元格文本；去空白由 StandardizeService 统一处理并逐字段留痕，避免解析阶段静默改值。
                    m.put(key, v == null ? "" : v);
                }
                if (!allBlank) {
                    m.put("__row_no__", String.valueOf(r + 1));
                    p.rows.add(m);
                }
            }
        }
        return p;
    }

    /** 普通数值单元格和公式的数值缓存共用同一套格式，避免公式编码出现 12345.0。 */
    private String numericText(Cell cell) {
        if (DateUtil.isCellDateFormatted(cell)) {
            LocalDate d = cell.getLocalDateTimeCellValue().toLocalDate();
            return d.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
        }
        double d = cell.getNumericCellValue();
        if (d == Math.floor(d) && !Double.isInfinite(d)) return String.valueOf((long) d);
        return String.valueOf(d);
    }

    private String cellText(Cell cell) {
        if (cell == null) return null;
        switch (cell.getCellType()) {
            case STRING:
                return cell.getStringCellValue();
            case NUMERIC:
                return numericText(cell);
            case BOOLEAN:
                return String.valueOf(cell.getBooleanCellValue());
            case FORMULA:
                try {
                    if (cell.getCachedFormulaResultType() == CellType.NUMERIC) return numericText(cell);
                    if (cell.getCachedFormulaResultType() == CellType.BOOLEAN) {
                        return String.valueOf(cell.getBooleanCellValue());
                    }
                    return cell.getStringCellValue();
                } catch (Exception e) {
                    return "";
                }
            default:
                return "";
        }
    }

    // ==================== 报告生成 ====================

    private static final String BLUE = "2F5496";
    private static final String ZEBRA = "F2F7FB";

    /** 生成校验报告：汇总概览 + 校验问题明细（按用户规范美化） */
    public void writeReport(OutputStream out, String batchNo, String fileName, String templateCode,
                            int totalRows, List<StagingIssue> issues) throws Exception {
        try (Workbook wb = new XSSFWorkbook()) {
            CellStyle title = titleStyle(wb);
            CellStyle head = headStyle(wb);
            CellStyle data = dataStyle(wb, false);
            CellStyle dataZebra = dataStyle(wb, true);

            // ---------- Sheet1 汇总概览 ----------
            Sheet s1 = wb.createSheet("汇总概览");
            s1.setColumnWidth(0, 40 * 256);
            s1.setColumnWidth(1, 24 * 256);
            s1.setColumnWidth(2, 24 * 256);

            Row t = s1.createRow(0);
            t.setHeightInPoints(30);
            Cell tc = t.createCell(0);
            tc.setCellValue("台账数据校验报告 · 批次汇总概览");
            tc.setCellStyle(title);
            s1.addMergedRegion(new CellRangeAddress(0, 0, 0, 2));

            int r = 2;
            r = kv(s1, r, "批次号", batchNo, head, data);
            r = kv(s1, r, "原始文件", fileName, head, data);
            r = kv(s1, r, "模板编码", templateCode, head, data);
            r = kv(s1, r, "数据规模", totalRows + " 行", head, data);
            r = kv(s1, r, "问题总数", String.valueOf(issues.size()), head, data);

            long serious = issues.stream().filter(i -> "严重".equals(i.getSeverity())).count();
            long normal = issues.stream().filter(i -> "一般".equals(i.getSeverity())).count();
            long advice = issues.stream().filter(i -> "改进建议".equals(i.getSeverity())).count();
            r = kv(s1, r, "严重 / 一般 / 改进建议", serious + " / " + normal + " / " + advice, head, data);

            // 错误类型分布
            r += 1;
            Row d0 = s1.createRow(r++);
            Cell d0c = d0.createCell(0);
            d0c.setCellValue("一、问题类型分布");
            d0c.setCellStyle(title);
            s1.addMergedRegion(new CellRangeAddress(r - 1, r - 1, 0, 2));

            String[] heads = {"问题字段", "问题数量", "典型问题"};
            Row hr = s1.createRow(r++);
            hr.setHeightInPoints(22);
            for (int i = 0; i < heads.length; i++) {
                Cell c = hr.createCell(i);
                c.setCellValue(heads[i]);
                c.setCellStyle(head);
            }
            Map<String, List<StagingIssue>> byField = new LinkedHashMap<>();
            for (StagingIssue i : issues) {
                byField.computeIfAbsent(i.getFieldName() == null ? "未知" : i.getFieldName(), k -> new ArrayList<>()).add(i);
            }
            List<Map.Entry<String, List<StagingIssue>>> list = new ArrayList<>(byField.entrySet());
            list.sort((a, b) -> b.getValue().size() - a.getValue().size());
            int idx = 0;
            for (Map.Entry<String, List<StagingIssue>> e : list) {
                Row dr = s1.createRow(r++);
                dr.setHeightInPoints(24);
                styleRow(dr, 3, idx % 2 == 1 ? dataZebra : data);
                dr.getCell(0).setCellValue(e.getKey());
                dr.getCell(1).setCellValue(e.getValue().size());
                dr.getCell(2).setCellValue(e.getValue().get(0).getMessage());
                idx++;
            }

            // ---------- Sheet2 校验问题明细 ----------
            Sheet s2 = wb.createSheet("校验问题明细");
            int[] widths = {8, 8, 18, 14, 12, 60, 24};
            for (int i = 0; i < widths.length; i++) s2.setColumnWidth(i, widths[i] * 256);
            String[] cols = {"序号", "行号", "字段", "问题类型", "严重级别", "问题描述", "当前值"};
            Row h2 = s2.createRow(0);
            h2.setHeightInPoints(22);
            for (int i = 0; i < cols.length; i++) {
                Cell c = h2.createCell(i);
                c.setCellValue(cols[i]);
                c.setCellStyle(head);
            }
            int n = 1;
            for (StagingIssue i : issues) {
                Row dr = s2.createRow(n);
                dr.setHeightInPoints(28);
                styleRow(dr, cols.length, n % 2 == 0 ? dataZebra : data);
                dr.getCell(0).setCellValue(n);
                dr.getCell(1).setCellValue(i.getRowNo() == null ? 0 : i.getRowNo());
                dr.getCell(2).setCellValue(i.getFieldName() == null ? "" : i.getFieldName());
                dr.getCell(3).setCellValue(ruleTypeCn(i.getRuleType()));
                dr.getCell(4).setCellValue(i.getSeverity() == null ? "" : i.getSeverity());
                dr.getCell(5).setCellValue(i.getMessage() == null ? "" : i.getMessage());
                dr.getCell(6).setCellValue(i.getCurrentValue() == null ? "" : i.getCurrentValue());
                n++;
            }
            s2.createFreezePane(0, 1);
            if (issues.size() > 0) {
                s2.setAutoFilter(new CellRangeAddress(0, issues.size(), 0, cols.length - 1));
            }

            wb.write(out);
        }
    }

    private int kv(Sheet s, int r, String k, String v, CellStyle ks, CellStyle vs) {
        Row row = s.createRow(r);
        row.setHeightInPoints(24);
        Cell c0 = row.createCell(0);
        c0.setCellValue(k);
        c0.setCellStyle(ks);
        Cell c1 = row.createCell(1);
        c1.setCellValue(v);
        c1.setCellStyle(vs);
        Cell c2 = row.createCell(2);
        c2.setCellStyle(vs);
        return r + 1;
    }

    private void styleRow(Row row, int cols, CellStyle style) {
        for (int i = 0; i < cols; i++) {
            Cell c = row.createCell(i);
            c.setCellStyle(style);
        }
    }

    private CellStyle titleStyle(Workbook wb) {
        CellStyle s = wb.createCellStyle();
        Font f = wb.createFont();
        f.setFontName("微软雅黑");
        f.setBold(true);
        f.setFontHeightInPoints((short) 13);
        f.setColor(IndexedColors.WHITE.getIndex());
        s.setFont(f);
        s.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
        s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        s.setAlignment(HorizontalAlignment.CENTER);
        s.setVerticalAlignment(VerticalAlignment.CENTER);
        return s;
    }

    private CellStyle headStyle(Workbook wb) {
        CellStyle s = wb.createCellStyle();
        Font f = wb.createFont();
        f.setFontName("微软雅黑");
        f.setBold(true);
        f.setFontHeightInPoints((short) 11);
        f.setColor(IndexedColors.WHITE.getIndex());
        s.setFont(f);
        s.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
        s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        s.setAlignment(HorizontalAlignment.CENTER);
        s.setVerticalAlignment(VerticalAlignment.CENTER);
        border(s);
        return s;
    }

    private CellStyle dataStyle(Workbook wb, boolean zebra) {
        CellStyle s = wb.createCellStyle();
        Font f = wb.createFont();
        f.setFontName("宋体");
        f.setFontHeightInPoints((short) 11);
        s.setFont(f);
        if (zebra) {
            s.setFillForegroundColor(IndexedColors.LIGHT_TURQUOISE.getIndex());
            s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        }
        s.setAlignment(HorizontalAlignment.CENTER);
        s.setVerticalAlignment(VerticalAlignment.CENTER);
        s.setWrapText(true);
        border(s);
        return s;
    }

    private void border(CellStyle s) {
        s.setBorderTop(BorderStyle.THIN);
        s.setBorderBottom(BorderStyle.THIN);
        s.setBorderLeft(BorderStyle.THIN);
        s.setBorderRight(BorderStyle.THIN);
    }

    /** 规则类型英文 → 中文 */
    private String ruleTypeCn(String t) {
        if (t == null) return "";
        switch (t) {
            case "required": return "必填";
            case "length": return "长度";
            case "regex": return "格式";
            case "dict":
            case "enum": return "字典值";
            case "type":
            case "datatype": return "数据类型";
            case "range": return "数值范围";
            case "duplicate":
            case "unique": return "唯一性";
            case "date_order": return "日期逻辑";
            case "multivalue": return "多值";
            case "conditional": return "条件规则";
            case "cross_field": return "跨字段";
            case "reference": return "关联主数据";
            case "composite_unique": return "组合唯一";
            case "preflight": return "表头预检";
            case "whitespace": return "空格检查";
            default: return t;
        }
    }
}
