package com.example.equipment.common.service;

import com.example.equipment.attachment.repository.AttachmentRepository;
import com.example.equipment.ledger.repository.*;
import com.example.equipment.recognition.repository.RecognitionResultRepository;
import com.example.equipment.rulepack.service.LedgerTableService;
import com.example.equipment.rulepack.service.RulePackService;
import com.example.equipment.rulepack.entity.RulePackTemplate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/**
 * 一键清空业务数据
 *
 * 清空范围（保留主数据 equipment、模板 rule_pack_template、字段 rule_pack_field、
 * 字典 rule_pack_dict、规则包其余表）：
 *   - 导入批次 import_batch
 *   - 暂存行 staging_row
 *   - 校验问题 staging_issue
 *   - 导入留痕 import_log
 *   - 压缩包 import_package / package_file
 *   - 识别结果 recognition_result
 *   - 附件 attachment + 物理文件
 *   - 各台账专表 tpl_* 的行数据（保留表结构）
 *   - 上传原始文件、生成的校验报告
 *
 * 主数据 SBZSJ-02 对应 equipment 表，绝不清空。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResetService {

    private final JdbcTemplate jdbc;
    private final LedgerTableService ledgerTableService;
    private final RulePackService rulePackService;

    private final ImportBatchRepository batchRepo;
    private final StagingRowRepository rowRepo;
    private final StagingIssueRepository issueRepo;
    private final ImportLogRepository logRepo;
    private final AttachmentRepository attachmentRepo;
    private final RecognitionResultRepository recognitionRepo;

    private static final String UPLOAD_DIR = "uploads";
    private static final String REPORT_DIR = "reports";

    /** 业务数据表（按外键依赖从子到父） */
    private static final String[][] TABLES = {
            {"staging_issue", "校验问题"},
            {"staging_row", "数据池（暂存行）"},
            {"import_log", "导入留痕"},
            {"package_file", "压缩包文件明细"},
            {"import_package", "压缩包批次"},
            {"recognition_result", "智能识别结果"},
            {"import_batch", "导入批次"},
            {"attachment", "附件库"},
    };

    /** 统计：给前端弹窗展示"将要删除什么" */
    public Map<String, Object> stats() {
        Map<String, Object> res = new LinkedHashMap<>();
        List<Map<String, Object>> items = new ArrayList<>();

        for (String[] t : TABLES) {
            long n = count(t[0]);
            if (n > 0 || !"attachment".equals(t[0])) {
                items.add(item(t[0], t[1], n));
            }
        }

        // 台账专表
        long tplRows = 0;
        int tplTables = 0;
        for (RulePackTemplate t : rulePackService.templates()) {
            String code = t.getTemplateCode();
            if (ledgerTableService.isEquipmentTemplate(code)) continue;
            String table = ledgerTableService.tableName(code);
            if (!ledgerTableService.tableExists(table)) continue;
            long n = count(table);
            if (n > 0) {
                tplTables++;
                tplRows += n;
                items.add(item(table, "台账专表 " + code + "（" + t.getTemplateName() + "）", n));
            }
        }
        res.put("tplTables", tplTables);
        res.put("tplRows", tplRows);

        // 物理文件
        long[] upFiles = dirStat(resolveDir(UPLOAD_DIR));
        long[] rpFiles = dirStat(resolveDir(REPORT_DIR));
        items.add(item("__upload_files__", "上传原始文件（uploads/）", upFiles[0]));
        items.add(item("__report_files__", "校验报告文件（reports/）", rpFiles[0]));

        // 保留项
        Map<String, Object> keep = new LinkedHashMap<>();
        keep.put("equipment", count("equipment"));
        keep.put("templates", count("rule_pack_template"));
        keep.put("fields", count("rule_pack_field"));
        keep.put("dicts", count("rule_pack_dict"));

        long totalRows = items.stream()
                .filter(m -> !String.valueOf(m.get("table")).startsWith("__"))
                .mapToLong(m -> ((Number) m.get("count")).longValue()).sum();

        res.put("items", items);
        res.put("totalRows", totalRows);
        res.put("uploadBytes", upFiles[1]);
        res.put("reportBytes", rpFiles[1]);
        res.put("keep", keep);
        return res;
    }

    /** 解析目录：先找 CWD，再找 jar/classes 所在目录，都不存在就用 CWD 兜底 */
    private Path resolveDir(String name) {
        Path cwd = Paths.get(name);
        if (Files.exists(cwd)) return cwd.toAbsolutePath();
        try {
            java.security.CodeSource cs = ResetService.class.getProtectionDomain().getCodeSource();
            if (cs != null) {
                Path base = Paths.get(cs.getLocation().toURI()).getParent();
                // target/classes -> backend/target -> backend
                for (int i = 0; i < 3 && base != null; i++) {
                    Path cand = base.resolve(name);
                    if (Files.exists(cand)) return cand.toAbsolutePath();
                    base = base.getParent();
                }
            }
        } catch (Exception ignored) {
        }
        return cwd.toAbsolutePath();
    }

    private Map<String, Object> item(String table, String label, long n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("table", table);
        m.put("label", label);
        m.put("count", n);
        return m;
    }

    private long count(String table) {
        try {
            Long n = jdbc.queryForObject("SELECT COUNT(*) FROM `" + table + "`", Long.class);
            return n == null ? 0 : n;
        } catch (Exception e) {
            return 0; // 表不存在
        }
    }

    /** 目录下的文件数 + 总字节 */
    private long[] dirStat(Path dir) {
        long[] r = {0, 0};
        if (!Files.exists(dir)) return r;
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    r[0]++;
                    r[1] += attrs.size();
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.warn("统计目录失败 {}: {}", dir, e.getMessage());
        }
        return r;
    }

    /**
     * 执行清空
     * @param dropTplTables true=连台账专表一起 DROP（默认只清行，保留结构）
     * @param keepFiles     true=保留物理文件，只清数据库记录
     */
    @Transactional
    public Map<String, Object> resetAll(boolean dropTplTables, boolean keepFiles) {
        Map<String, Object> res = new LinkedHashMap<>();
        Map<String, Long> deleted = new LinkedHashMap<>();

        // 1) 台账专表
        List<String> tplDropped = new ArrayList<>();
        for (RulePackTemplate t : rulePackService.templates()) {
            String code = t.getTemplateCode();
            if (ledgerTableService.isEquipmentTemplate(code)) continue;
            String table = ledgerTableService.tableName(code);
            if (!ledgerTableService.tableExists(table)) continue;
            long before = count(table);
            if (dropTplTables) {
                jdbc.execute("DROP TABLE IF EXISTS `" + table + "`");
                tplDropped.add(table);
            } else {
                jdbc.execute("TRUNCATE TABLE `" + table + "`");
            }
            if (before > 0) deleted.put(table, before);
        }
        res.put("tplDropped", tplDropped);

        // 2) 业务表（DELETE + TRUNCATE，主数据不在列表内）
        for (String[] t : TABLES) {
            String tb = t[0];
            long before = count(tb);
            try {
                // 用 DELETE 而非 TRUNCATE：TRUNCATE 是 DDL 会隐式提交，破坏事务
                jdbc.update("DELETE FROM `" + tb + "`");
                deleted.put(tb, before);
            } catch (Exception e) {
                log.warn("清空 {} 失败：{}", tb, e.getMessage());
            }
        }

        // 3) 物理文件（uploads/ 与 reports/ 都在 backend 工作目录下，用绝对路径避免重启后 CWD 漂移）
        long[] fileInfo = {0, 0};
        if (!keepFiles) {
            Path upDir = resolveDir(UPLOAD_DIR);
            Path rpDir = resolveDir(REPORT_DIR);
            long[] r1 = purgeDir(upDir, false);
            long[] r2 = purgeDir(rpDir, false);
            fileInfo[0] = r1[0] + r2[0];
            fileInfo[1] = r1[1] + r2[1];
        }
        res.put("filesDeleted", fileInfo[0]);
        res.put("bytesFreed", fileInfo[1]);
        res.put("deleted", deleted);
        res.put("message", "已清空业务数据，主数据与模板规则未受影响");

        // 4) 保留项快照（让界面能立刻显示"还在")
        Map<String, Object> keep = new LinkedHashMap<>();
        keep.put("equipment", count("equipment"));
        keep.put("templates", count("rule_pack_template"));
        res.put("keep", keep);
        log.warn("【一键清空】业务数据已清空，共清理 {} 张表 / {} 个文件", deleted.size(), fileInfo[0]);
        return res;
    }

    /**
     * 清空目录内容（保留目录本身）
     * @param keepRootFiles true=只删子目录内容，根目录文件保留（reports 平铺，用 false）
     */
    private long[] purgeDir(Path dir, boolean keepRootFiles) {
        long[] r = {0, 0};
        if (!Files.exists(dir)) return r;
        try {
            List<Path> toDelete = new ArrayList<>();
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (keepRootFiles && dir.equals(file.getParent())) {
                        return FileVisitResult.CONTINUE;
                    }
                    toDelete.add(file);
                    r[1] += attrs.size();
                    return FileVisitResult.CONTINUE;
                }
            });
            for (Path p : toDelete) {
                Files.deleteIfExists(p);
                r[0]++;
            }
        } catch (IOException e) {
            log.warn("清空目录失败 {}: {}", dir, e.getMessage());
        }
        return r;
    }
}
