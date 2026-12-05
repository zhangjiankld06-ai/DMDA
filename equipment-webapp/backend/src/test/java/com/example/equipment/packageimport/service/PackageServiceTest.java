package com.example.equipment.packageimport.service;

import com.example.equipment.ledger.service.ExcelService;
import com.example.equipment.ledger.service.LedgerService;
import com.example.equipment.packageimport.entity.ImportPackage;
import com.example.equipment.packageimport.repository.ImportPackageRepository;
import com.example.equipment.packageimport.repository.PackageFileRepository;
import com.example.equipment.rulepack.service.RulePackService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.*;

/** 压缩包模板匹配测试：仓储均为内存模拟，测试产生的解压目录只限本用例并自动清理。 */
class PackageServiceTest {

    @Test
    void highScoreCandidateWithOnlyTwoHitsRemainsUnknown() throws Exception {
        Map<String, Object> result = inspectWithCandidates(List.of(
                candidate("T-LOW-HIT", 2, 4, 0.5)));

        assertEquals(0, result.get("excelKnown"), "只有 2 个命中字段时不能自动判定为已知模板");
        assertEquals(1, result.get("excelUnknown"));
        List<Map<String, Object>> files = files(result);
        assertEquals("unknown", files.get(0).get("status"));
        assertNull(files.get(0).get("templateCode"), "低命中候选不能作为后续执行阶段的强制模板");
    }

    @Test
    void qualifiedCandidateAfterTheDisplayTopFiveIsSelected() throws Exception {
        Map<String, Object> result = inspectWithCandidates(List.of(
                candidate("T-LOW-1", 2, 2, 1.0),
                candidate("T-LOW-2", 2, 2, 1.0),
                candidate("T-LOW-3", 2, 2, 1.0),
                candidate("T-LOW-4", 2, 2, 1.0),
                candidate("T-LOW-5", 2, 2, 1.0),
                candidate("T-QUALIFIED", 3, 6, 0.5)));

        assertEquals(1, result.get("excelKnown"), "不能因前五名低命中就漏掉后续合格模板");
        assertEquals(0, result.get("excelUnknown"));
        List<Map<String, Object>> files = files(result);
        assertEquals("ready", files.get(0).get("status"));
        assertEquals("T-QUALIFIED", files.get(0).get("templateCode"));
    }

    @Test
    void manualTemplateAssignmentStillBypassesAutomaticThresholds() {
        ImportPackageRepository packageRepo = mock(ImportPackageRepository.class);
        PackageFileRepository fileRepo = mock(PackageFileRepository.class);
        com.example.equipment.packageimport.entity.PackageFile file =
                new com.example.equipment.packageimport.entity.PackageFile();
        file.setId(7L);
        file.setStatus("unknown");
        when(fileRepo.findById(7L)).thenReturn(java.util.Optional.of(file));
        PackageService service = new PackageService(packageRepo, fileRepo,
                mock(LedgerService.class), mock(ExcelService.class), mock(RulePackService.class));

        Map<String, Object> result = service.assignTemplate(7L, "T-MANUAL");

        assertEquals("ready", result.get("status"));
        assertEquals("T-MANUAL", result.get("templateCode"));
    }

    private Map<String, Object> inspectWithCandidates(List<Map<String, Object>> candidates) throws Exception {
        ImportPackageRepository packageRepo = mock(ImportPackageRepository.class);
        PackageFileRepository fileRepo = mock(PackageFileRepository.class);
        LedgerService ledgerService = mock(LedgerService.class);
        ExcelService excelService = mock(ExcelService.class);
        RulePackService rulePackService = mock(RulePackService.class);
        AtomicReference<ImportPackage> packageRef = new AtomicReference<>();
        when(packageRepo.save(any(ImportPackage.class))).thenAnswer(inv -> {
            ImportPackage pkg = inv.getArgument(0);
            if (pkg.getId() == null) pkg.setId(91L);
            packageRef.set(pkg);
            return pkg;
        });
        when(rulePackService.allFieldNames()).thenReturn(Set.of("设备编码", "设备名称"));
        ExcelService.Parsed parsed = new ExcelService.Parsed();
        parsed.headers.addAll(List.of("设备编码", "设备名称", "陌生列"));
        when(excelService.parse(any(), anySet())).thenReturn(parsed);
        when(ledgerService.matchTemplatesForImport(parsed.headers)).thenReturn(candidates);
        PackageService service = new PackageService(
                packageRepo, fileRepo, ledgerService, excelService, rulePackService);

        try {
            return service.inspect(new MockMultipartFile(
                    "file", "thresholds.zip", "application/zip", zipWithOneExcel()));
        } finally {
            deleteTestPackageDirectory(packageRef.get());
        }
    }

    private Map<String, Object> candidate(String code, int hit, int total, double score) {
        return Map.of("templateCode", code, "templateName", code,
                "hit", hit, "total", total, "score", score);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> files(Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("files");
    }

    private byte[] zipWithOneExcel() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("low-hit.xlsx"));
            zip.write("mock excel; parsing is replaced at the repository boundary".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private void deleteTestPackageDirectory(ImportPackage pkg) throws Exception {
        if (pkg == null || pkg.getDirPath() == null) return;
        Path root = Paths.get("uploads", "packages").toAbsolutePath().normalize();
        Path dir = Paths.get(pkg.getDirPath()).toAbsolutePath().normalize();
        assertTrue(dir.startsWith(root) && !dir.equals(root), "只允许清理本测试创建的包目录");
        if (!Files.exists(dir)) return;
        try (var paths = Files.walk(dir)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
