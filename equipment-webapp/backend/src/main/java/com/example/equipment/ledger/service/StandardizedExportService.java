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
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.io.OutputStream;
import java.util.*;

/**
 * 导出可线下修改的标准化 Excel：数据、问题、留痕均分页读取，配合 SXSSF 控制大批量内存。
 * 数据页不额外插入"问题说明"列，保证用户改完后能按原模板再次上传。
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class StandardizedExportService {

    private static final int PAGE_SIZE = 200;

    private final ImportBatchRepository batchRepo;
    private final StagingRowRepository rowRepo;
    private final StagingIssueRepository issueRepo;
    private final ImportLogRepository logRepo;
    private final RulePackService rulePackService;
    private final ObjectMapper mapper = new ObjectMapper();

    public String fileName(Long batchId) {
        ImportBatch b = batchRepo.findById(batchId).orElseThrow(() -> new IllegalArgumentException("批次不存在：" + batchId));
        return b.getBatchNo() + "_标准化数据.xlsx";
    }

    public void write(Long batchId, OutputStream out) throws Exception {
        ImportBatch batch = batchRepo.findById(batchId).orElseThrow(() -> new IllegalArgumentException("批次不存在：" + batchId));
        int rowCount = Math.toIntExact(rowRepo.countByBatchId(batchId));
        int issueCount = Math.toIntExact(issueRepo.countByBatchId(batchId));
        RulePackService.Pack pack = rulePackService.pack(batch.getTemplateCode());
        List<String> fields = includedFields(pack, batchId);

        try (SXSSFWorkbook wb = new SXSSFWorkbook(PAGE_SIZE)) {
            Styles st = new Styles(wb);
            writeDataSheet(wb, st, fields, batchId, rowCount);
            writeIssueSheet(wb, st, batchId, issueCount);
            writeStandardizeSheet(wb, st, batchId);
            writeHelpSheet(wb, st, batch, rowCount, issueCount);
            wb.write(out);
        }
    }

    private List<String> includedFields(RulePackService.Pack pack, Long batchId) throws Exception {
        List<String> fields = new ArrayList<>();
        for (RulePackField f : pack.fields) {
            if (f.getNameNorm() != null && !pack.excludedFields.contains(f.getNameNorm())) fields.add(f.getNameNorm());
        }
        if (fields.isEmpty()) {
            var first = rowRepo.findByBatchIdOrderByRowNo(batchId, PageRequest.of(0, 1));
            if (first.hasContent()) {
                Map<String, String> data = mapper.readValue(first.getContent().get(0).getDataJson(), Map.class);
                for (String k : data.keySet()) if (!"__row_no__".equals(k)) fields.add(k);
            }
        }
        return fields;
    }

    private Map<String, List<StagingIssue>> issueCellMap(List<StagingIssue> issues) {
        Map<String, List<StagingIssue>> m = new HashMap<>();
        for (StagingIssue i : issues) {
            String key = i.getRowNo() + "|" + (i.getFieldName() == null ? "" : i.getFieldName());
            m.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
        }
        return m;
    }

    private void writeDataSheet(Workbook wb, Styles st, List<String> fields, Long batchId,
                                int rowCount) throws Exception {
        Sheet sheet = wb.createSheet("标准化数据");
        for (int c = 0; c < fields.size(); c++) sheet.setColumnWidth(c, columnWidth(fields.get(c)) * 256);
        int rowIdColumn = fields.size();
        sheet.setColumnHidden(rowIdColumn, true);
        Row head = sheet.createRow(0);
        head.setHeightInPoints(30);
        for (int c = 0; c < fields.size(); c++) cell(head, c, fields.get(c), st.head);
        cell(head, rowIdColumn, StandardizedImportService.ROW_ID_HEADER, st.head);

        int outputRow = 1;
        for (int from = 0; from < rowCount; from += PAGE_SIZE) {
            List<StagingRow> rows = rowRepo.findByBatchIdOrderByRowNo(
                    batchId, PageRequest.of(from / PAGE_SIZE, PAGE_SIZE)).getContent();
            List<Integer> rowNos = rows.stream().map(StagingRow::getRowNo).filter(Objects::nonNull).toList();
            Map<String, List<StagingIssue>> issueByCell = rowNos.isEmpty()
                    ? Map.of() : issueCellMap(issueRepo.findByBatchIdAndRowNoIn(batchId, rowNos));
            for (StagingRow sr : rows) {
                Map<String, String> data = mapper.readValue(sr.getDataJson(), Map.class);
                Row row = sheet.createRow(outputRow++);
                row.setHeightInPoints(26);
                boolean rowProblem = issueByCell.containsKey(sr.getRowNo() + "|");
                for (int c = 0; c < fields.size(); c++) {
                    String field = fields.get(c);
                    String value = data.getOrDefault(field, "");
                    boolean problem = rowProblem || issueByCell.containsKey(sr.getRowNo() + "|" + field);
                    CellStyle style = problem ? st.problem : (outputRow % 2 == 0 ? st.zebra : st.data);
                    cell(row, c, value, style);
                }
                cell(row, rowIdColumn, sr.getId() == null ? "" : String.valueOf(sr.getId()), st.data);
            }
        }
        sheet.createFreezePane(0, 1);
        if (rowCount > 0 && !fields.isEmpty()) {
            // 隐藏行 ID 必须纳入筛选/排序区域，保证 Excel 排序时技术与业务列始终一起移动。
            sheet.setAutoFilter(new CellRangeAddress(0, rowCount, 0, rowIdColumn));
        }
    }

    private void writeIssueSheet(Workbook wb, Styles st, Long batchId, int issueCount) {
        Sheet sheet = wb.createSheet("问题清单");
        String[] heads = {"序号", "原文件行号", "字段", "级别", "问题说明", "当前值"};
        int[] widths = {8, 14, 20, 10, 70, 30};
        writeHead(sheet, st, heads, widths);
        int outputRow = 1;
        for (int from = 0; from < issueCount; from += PAGE_SIZE) {
            var page = issueRepo.findByBatchIdOrderByRowNoAscIdAsc(batchId, PageRequest.of(from / PAGE_SIZE, PAGE_SIZE));
            for (StagingIssue x : page.getContent()) {
                Row row = sheet.createRow(outputRow);
                row.setHeightInPoints(32);
                cell(row, 0, outputRow, st.data);
                cell(row, 1, x.getRowNo() == null ? 0 : x.getRowNo(), st.data);
                cell(row, 2, x.getFieldName(), st.data);
                cell(row, 3, x.getSeverity(), "错误".equals(x.getSeverity()) || "严重".equals(x.getSeverity()) ? st.problem : st.data);
                cell(row, 4, x.getMessage(), st.data);
                cell(row, 5, x.getCurrentValue(), st.data);
                outputRow++;
            }
        }
        finishTable(sheet, outputRow - 1, heads.length);
    }

    private void writeStandardizeSheet(Workbook wb, Styles st, Long batchId) {
        Sheet sheet = wb.createSheet("自动修正记录");
        String[] heads = {"序号", "原文件行号", "字段", "修改前", "修改后", "修正类型"};
        int[] widths = {8, 14, 20, 34, 34, 16};
        writeHead(sheet, st, heads, widths);
        int outputRow = 1;
        for (int pageNo = 0; ; pageNo++) {
            var page = logRepo.findByBatchIdAndActionOrderByIdAsc(batchId, "standardize", PageRequest.of(pageNo, PAGE_SIZE));
            for (ImportLog entry : page.getContent()) {
                if (entry.getDiffJson() == null) continue;
                try {
                    List<Map<String, Object>> changes = mapper.readValue(entry.getDiffJson(), List.class);
                    for (Map<String, Object> x : changes) {
                        Row row = sheet.createRow(outputRow);
                        row.setHeightInPoints(32);
                        cell(row, 0, outputRow, st.data);
                        cell(row, 1, entry.getRowNo(), st.data);
                        cell(row, 2, x.get("field"), st.data);
                        cell(row, 3, x.get("before"), st.data);
                        cell(row, 4, x.get("after"), st.data);
                        cell(row, 5, ruleCn(String.valueOf(x.get("rule"))), st.data);
                        outputRow++;
                    }
                } catch (Exception e) {
                    log.warn("批次 {} 行 {} 的标准化留痕解析失败，导出中已标明记录不完整", batchId, entry.getRowNo(), e);
                    Row row = sheet.createRow(outputRow++);
                    cell(row, 0, outputRow - 1, st.data);
                    cell(row, 1, entry.getRowNo(), st.data);
                    cell(row, 2, "（留痕解析失败）", st.problem);
                    cell(row, 3, "", st.data);
                    cell(row, 4, "", st.data);
                    cell(row, 5, "记录不完整，请查运行日志", st.problem);
                }
            }
            if (!page.hasNext()) break;
        }
        finishTable(sheet, outputRow - 1, heads.length);
    }

    private void writeHelpSheet(Workbook wb, Styles st, ImportBatch batch, int rowCount, int issueCount) {
        Sheet sheet = wb.createSheet("使用说明");
        sheet.setColumnWidth(0, 24 * 256);
        sheet.setColumnWidth(1, 100 * 256);
        String[][] lines = {
                {"导出批次", batch.getBatchNo()},
                {"匹配模板", batch.getTemplateCode()},
                {"当前规模", rowCount + " 行，" + issueCount + " 个待处理问题"},
                {"", ""},
                {"这张表怎么用", ""},
                {"1. 看红色单元格", "「标准化数据」页里红色 = 当前校验有问题的值；问题原因在「问题清单」页按原文件行号 + 字段查询。"},
                {"2. 线下修改", "直接在「标准化数据」页改值。不要新增/删除/重命名列，不要改表头，红色样式不影响再次导入。"},
                {"3. 核对自动修正", "「自动修正记录」页列出程序上传时自动清洗的内容；不认同的可在数据页改回。"},
                {"4. 回填或重新上传", "保存为 .xlsx 后，在原批次点「导入修改版」可回填并重新校验；也可点「资料上传」生成新批次。回填时不要增删行，不要取消隐藏或修改最后的行 ID 列。"},
                {"5. 线上修改", "也可以不导出：数据池点击单元格直接改，改完点「重新校验」，确认后点「入库」。"},
                {"", ""},
                {"注意", "自动标准化只处理明确的格式问题，不会替你判断业务对错；校验仍有问题时需要人工确认。"},
        };
        for (int i = 0; i < lines.length; i++) {
            Row row = sheet.createRow(i);
            row.setHeightInPoints(30);
            cell(row, 0, lines[i][0], st.head);
            cell(row, 1, lines[i][1], st.data);
        }
        sheet.createFreezePane(0, 1);
    }

    private void writeHead(Sheet sheet, Styles st, String[] heads, int[] widths) {
        for (int i = 0; i < widths.length; i++) sheet.setColumnWidth(i, widths[i] * 256);
        Row head = sheet.createRow(0);
        head.setHeightInPoints(26);
        for (int i = 0; i < heads.length; i++) cell(head, i, heads[i], st.head);
        sheet.createFreezePane(0, 1);
    }

    private void finishTable(Sheet sheet, int dataRows, int columns) {
        if (dataRows > 0) sheet.setAutoFilter(new CellRangeAddress(0, dataRows, 0, columns - 1));
    }

    private void cell(Row row, int col, Object value, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellStyle(style);
        c.setCellValue(value == null ? "" : String.valueOf(value));
    }

    private int columnWidth(String field) {
        if (field == null) return 14;
        if (field.contains("内容") || field.contains("描述") || field.contains("说明")) return 42;
        if (field.contains("日期") || field.contains("编码") || field.contains("编号")) return 20;
        return Math.min(28, Math.max(12, field.length() * 2 + 4));
    }

    private String ruleCn(String rule) {
        return switch (rule) {
            case "trim" -> "首尾空白";
            case "whitespace" -> "连续空白";
            case "blank" -> "空值标记";
            case "fullwidth" -> "全角转半角";
            case "number" -> "数字格式";
            case "date" -> "日期格式";
            case "dict" -> "字典值对齐";
            default -> "格式标准化";
        };
    }

    /** 全表水平+垂直居中；深蓝表头白字加粗、斑马纹、红色问题单元格 */
    private static class Styles {
        final CellStyle head;
        final CellStyle data;
        final CellStyle zebra;
        final CellStyle problem;

        Styles(Workbook wb) {
            head = base(wb, "微软雅黑", true, "2F5496", "FFFFFF");
            data = base(wb, "宋体", false, null, "000000");
            zebra = base(wb, "宋体", false, "F2F7FB", "000000");
            problem = base(wb, "宋体", false, "FFF1F0", "CF1322");
        }

        private static CellStyle base(Workbook wb, String fontName, boolean bold, String fill, String color) {
            CellStyle s = wb.createCellStyle();
            Font f = wb.createFont();
            f.setFontName(fontName);
            f.setFontHeightInPoints((short) 11);
            f.setBold(bold);
            f.setColor(indexed(color));
            s.setFont(f);
            if (fill != null) {
                s.setFillForegroundColor(indexed(fill));
                s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            }
            s.setAlignment(HorizontalAlignment.CENTER);
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            s.setWrapText(true);
            s.setBorderTop(BorderStyle.THIN);
            s.setBorderBottom(BorderStyle.THIN);
            s.setBorderLeft(BorderStyle.THIN);
            s.setBorderRight(BorderStyle.THIN);
            return s;
        }

        private static short indexed(String rgb) {
            return switch (rgb) {
                case "2F5496" -> IndexedColors.DARK_BLUE.getIndex();
                case "F2F7FB" -> IndexedColors.PALE_BLUE.getIndex();
                case "FFF1F0" -> IndexedColors.ROSE.getIndex();
                case "CF1322" -> IndexedColors.RED.getIndex();
                case "FFFFFF" -> IndexedColors.WHITE.getIndex();
                case "000000" -> IndexedColors.BLACK.getIndex();
                default -> throw new IllegalArgumentException("未配置的 Excel 颜色：" + rgb);
            };
        }
    }
}
