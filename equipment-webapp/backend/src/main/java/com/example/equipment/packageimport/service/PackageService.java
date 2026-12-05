package com.example.equipment.packageimport.service;

import com.example.equipment.ledger.service.ExcelService;
import com.example.equipment.ledger.service.LedgerService;
import com.example.equipment.packageimport.entity.ImportPackage;
import com.example.equipment.packageimport.entity.PackageFile;
import com.example.equipment.packageimport.repository.ImportPackageRepository;
import com.example.equipment.packageimport.repository.PackageFileRepository;
import com.example.equipment.rulepack.service.RulePackService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 压缩包导入：先「清点」（解压+分类+试匹配模板），再「执行」（Excel 入池，附件归档）
 *
 * 安全：Zip Slip 防护、解压大小/数量上限、GBK 文件名修复、SHA256 去重
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PackageService {

    private final ImportPackageRepository packageRepo;
    private final PackageFileRepository fileRepo;
    private final LedgerService ledgerService;
    private final ExcelService excelService;
    private final RulePackService rulePackService;

    private static final String PKG_ROOT = "uploads/packages";
    private static final int MAX_FILES = 500;
    private static final long MAX_SINGLE_FILE = 300L * 1024 * 1024;   // 300MB
    private static final long MAX_TOTAL = 3L * 1024 * 1024 * 1024;    // 3GB
    /** 自动处理同时要求表头命中率和最低命中字段数；人工指定模板不受此限制。 */
    private static final double READY_SCORE = 0.5;
    private static final int READY_MIN_HIT = 3;

    // ==================== 清点 ====================

    @Transactional
    public Map<String, Object> inspect(MultipartFile zip) throws Exception {
        String original = zip.getOriginalFilename() == null ? "package.zip" : zip.getOriginalFilename();
        if (!original.toLowerCase().endsWith(".zip")) {
            throw new IllegalArgumentException("只支持 .zip 压缩包（当前文件：" + original + "）");
        }

        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path baseDir = Paths.get(PKG_ROOT, "PKG-" + stamp).toAbsolutePath().normalize();
        Files.createDirectories(baseDir);

        Path zipPath = baseDir.resolve("__source.zip");
        zip.transferTo(zipPath.toFile());

        ImportPackage pkg = new ImportPackage();
        pkg.setPackageNo("PKG-" + stamp);
        pkg.setFileName(original);
        pkg.setDirPath(baseDir.toString());
        pkg.setStatus("inspected");
        pkg.setCreatedAt(LocalDateTime.now());
        pkg.setUpdatedAt(LocalDateTime.now());
        packageRepo.save(pkg);

        List<PackageFile> files = new ArrayList<>();
        int known = 0, unknown = 0, pdf = 0, image = 0, other = 0;
        long totalSize = 0;
        List<String> notes = new ArrayList<>();

        try (ZipFile zf = openZip(zipPath.toFile())) {
            int count = 0;
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry entry = en.nextElement();
                if (entry.isDirectory()) continue;
                if (++count > MAX_FILES) {
                    notes.add("文件数超过 " + MAX_FILES + " 个，超出部分已跳过");
                    break;
                }
                String name = entry.getName();
                // Zip Slip 防护
                Path target = baseDir.resolve(name).normalize();
                if (!target.startsWith(baseDir)) {
                    notes.add("跳过可疑路径：" + name);
                    continue;
                }
                if (entry.getSize() > MAX_SINGLE_FILE) {
                    notes.add("单文件超过 300MB 已跳过：" + name);
                    continue;
                }
                if (totalSize + Math.max(0, entry.getSize()) > MAX_TOTAL) {
                    notes.add("解压总量超过 3GB，后续文件已跳过");
                    break;
                }
                Files.createDirectories(target.getParent());
                try (InputStream is = zf.getInputStream(entry)) {
                    Files.copy(is, target, StandardCopyOption.REPLACE_EXISTING);
                }
                long size = Files.size(target);
                totalSize += size;

                PackageFile pf = new PackageFile();
                pf.setPackageId(pkg.getId());
                pf.setRelPath(name);
                pf.setFileName(Paths.get(name).getFileName().toString());
                pf.setExt(com.example.equipment.common.FileTypeUtil.extOf(name));
                pf.setSize(size);
                pf.setSha256(sha256(target));

                String kind = com.example.equipment.common.FileTypeUtil.detect(target, name);
                pf.setKind(kind);

                if ("excel".equals(kind)) {
                    try (InputStream in = Files.newInputStream(target)) {
                        ExcelService.Parsed parsed = excelService.parse(in, rulePackService.allFieldNames());
                        List<Map<String, Object>> cands = ledgerService.matchTemplatesForImport(parsed.headers);
                        Map<String, Object> closest = cands.isEmpty() ? null : cands.get(0);
                        Map<String, Object> best = cands.stream().filter(c ->
                                ((Number) c.get("score")).doubleValue() >= READY_SCORE
                                        && ((Number) c.get("hit")).intValue() >= READY_MIN_HIT)
                                .findFirst().orElse(null);
                        Map<String, Object> scoreSource = best == null ? closest : best;
                        double score = scoreSource == null ? 0 : ((Number) scoreSource.get("score")).doubleValue();
                        pf.setMatchScore(BigDecimal.valueOf(score));
                        if (best != null) {
                            pf.setTemplateCode(String.valueOf(best.get("templateCode")));
                            pf.setStatus("ready");
                            pf.setNote("匹配 " + best.get("templateCode") + "（命中 " + best.get("hit")
                                    + "/" + best.get("total") + " 字段），可自动入池");
                            known++;
                        } else {
                            pf.setStatus("unknown");
                            pf.setNote(closest == null ? "未匹配到任何模板（表头 " + parsed.headers.size() + " 列）"
                                    : "最接近 " + closest.get("templateCode") + "（" + Math.round(score * 100)
                                    + "%），建议人工确认");
                            unknown++;
                        }
                    } catch (Exception e) {
                        pf.setStatus("failed");
                        pf.setNote("Excel 解析失败：" + e.getMessage());
                        unknown++;
                    }
                } else if ("pdf".equals(kind)) {
                    pf.setStatus("archived");
                    pf.setNote("PDF 已归档（v1 不抽取内容）");
                    pdf++;
                } else if ("image".equals(kind)) {
                    pf.setStatus("archived");
                    pf.setNote("图片已归档（v1 不抽取内容）");
                    image++;
                } else {
                    pf.setStatus("archived");
                    pf.setNote("其他类型已归档");
                    other++;
                }
                files.add(pf);
            }
        }

        fileRepo.saveAll(files);

        pkg.setFileCount(files.size());
        pkg.setExcelKnown(known);
        pkg.setExcelUnknown(unknown);
        pkg.setPdfCount(pdf);
        pkg.setImageCount(image);
        pkg.setOtherCount(other);
        pkg.setTotalSize(totalSize);
        pkg.setNote(notes.isEmpty() ? null : String.join("；", notes));
        packageRepo.save(pkg);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("packageId", pkg.getId());
        res.put("packageNo", pkg.getPackageNo());
        res.put("fileName", original);
        res.put("fileCount", files.size());
        res.put("totalSize", totalSize);
        res.put("excelKnown", known);
        res.put("excelUnknown", unknown);
        res.put("pdfCount", pdf);
        res.put("imageCount", image);
        res.put("otherCount", other);
        res.put("notes", notes);
        res.put("files", files.stream().map(this::fileView).toList());
        return res;
    }

    // ==================== 执行 ====================

    @Transactional
    public Map<String, Object> execute(Long packageId, boolean includeUnknown) throws Exception {
        ImportPackage pkg = packageRepo.findById(packageId)
                .orElseThrow(() -> new IllegalArgumentException("导入包不存在：" + packageId));
        pkg.setStatus("processing");
        packageRepo.save(pkg);

        List<PackageFile> files = fileRepo.findByPackageIdOrderByIdAsc(packageId);
        Path baseDir = Paths.get(pkg.getDirPath());

        int imported = 0, failed = 0, skipped = 0;
        List<Map<String, Object>> results = new ArrayList<>();

        for (PackageFile pf : files) {
            if ("ready".equals(pf.getStatus())) {
                try {
                    Path target = baseDir.resolve(pf.getRelPath()).normalize();
                    Map<String, Object> r = ledgerService.uploadFile(target.toFile(), pf.getFileName(), pf.getTemplateCode());
                    pf.setBatchId(((Number) r.get("batchId")).longValue());
                    pf.setStatus("imported");
                    pf.setNote("已入数据池：批次 " + r.get("batchNo") + "，" + r.get("totalRows") + " 行");
                    imported++;
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("file", pf.getFileName());
                    item.put("status", "已入池");
                    item.put("batchId", pf.getBatchId());
                    item.put("rows", r.get("totalRows"));
                    results.add(item);
                } catch (Exception e) {
                    pf.setStatus("failed");
                    pf.setNote("入池失败：" + e.getMessage());
                    failed++;
                }
            } else if ("unknown".equals(pf.getStatus()) && includeUnknown) {
                pf.setNote(pf.getNote() + "（未指定模板，暂未入池）");
                skipped++;
            } else {
                skipped++;
            }
            fileRepo.save(pf);
        }

        pkg.setStatus("done");
        pkg.setUpdatedAt(LocalDateTime.now());
        packageRepo.save(pkg);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("packageId", packageId);
        res.put("packageNo", pkg.getPackageNo());
        res.put("imported", imported);
        res.put("failed", failed);
        res.put("skipped", skipped);
        res.put("results", results);
        return res;
    }

    // ==================== 查询 ====================

    public List<Map<String, Object>> list() {
        return packageRepo.findTop30ByOrderByIdDesc().stream().map(this::pkgView).toList();
    }

    public Map<String, Object> detail(Long id) {
        ImportPackage pkg = packageRepo.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("导入包不存在：" + id));
        Map<String, Object> m = pkgView(pkg);
        m.put("files", fileRepo.findByPackageIdOrderByIdAsc(id).stream().map(this::fileView).toList());
        return m;
    }

    /** 人工指定模板（给"未知模板"文件用） */
    @Transactional
    public Map<String, Object> assignTemplate(Long fileId, String templateCode) {
        PackageFile pf = fileRepo.findById(fileId)
                .orElseThrow(() -> new IllegalArgumentException("文件不存在：" + fileId));
        pf.setTemplateCode(templateCode);
        pf.setStatus("ready");
        pf.setNote("人工指定模板 " + templateCode + "，可执行入池");
        fileRepo.save(pf);
        return fileView(pf);
    }

    private Map<String, Object> pkgView(ImportPackage p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId());
        m.put("packageNo", p.getPackageNo());
        m.put("fileName", p.getFileName());
        m.put("fileCount", p.getFileCount());
        m.put("excelKnown", p.getExcelKnown());
        m.put("excelUnknown", p.getExcelUnknown());
        m.put("pdfCount", p.getPdfCount());
        m.put("imageCount", p.getImageCount());
        m.put("otherCount", p.getOtherCount());
        m.put("totalSize", p.getTotalSize());
        m.put("status", p.getStatus());
        m.put("note", p.getNote());
        m.put("createdAt", p.getCreatedAt());
        return m;
    }

    private Map<String, Object> fileView(PackageFile f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", f.getId());
        m.put("relPath", f.getRelPath());
        m.put("fileName", f.getFileName());
        m.put("ext", f.getExt());
        m.put("size", f.getSize());
        m.put("kind", f.getKind());
        m.put("templateCode", f.getTemplateCode());
        m.put("matchScore", f.getMatchScore());
        m.put("batchId", f.getBatchId());
        m.put("status", f.getStatus());
        m.put("note", f.getNote());
        return m;
    }

    // ==================== 工具方法 ====================

    /** 打开 zip，自动识别文件名编码（UTF-8 乱码则用 GBK） */
    private ZipFile openZip(File f) throws IOException {
        ZipFile zf = new ZipFile(f, Charset.forName("UTF-8"));
        if (looksGarbled(zf)) {
            zf.close();
            zf = new ZipFile(f, Charset.forName("GBK"));
        }
        return zf;
    }

    private boolean looksGarbled(ZipFile zf) {
        int bad = 0, total = 0;
        Enumeration<? extends ZipEntry> en = zf.entries();
        while (en.hasMoreElements() && total < 20) {
            String n = en.nextElement().getName();
            total++;
            if (n.indexOf('\uFFFD') >= 0) bad++;
        }
        return bad > 0;
    }

    private String sha256(Path p) {
        try (InputStream in = Files.newInputStream(p)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }
}
