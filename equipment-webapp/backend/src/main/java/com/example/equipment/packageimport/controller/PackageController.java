package com.example.equipment.packageimport.controller;

import com.example.equipment.packageimport.service.PackageService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/** 压缩包导入接口 */
@RestController
@RequestMapping("/api/ledger/packages")
@RequiredArgsConstructor
public class PackageController {

    private final PackageService packageService;

    /** 上传压缩包 → 清点（解压、分类、试匹配模板），不写业务数据 */
    @PostMapping("/upload")
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file) throws Exception {
        return packageService.inspect(file);
    }

    /** 执行：把已识别模板的 Excel 逐个入数据池 */
    @PostMapping("/{id}/execute")
    public Map<String, Object> execute(@PathVariable Long id,
                                       @RequestParam(defaultValue = "false") boolean includeUnknown) throws Exception {
        return packageService.execute(id, includeUnknown);
    }

    @GetMapping
    public List<Map<String, Object>> list() {
        return packageService.list();
    }

    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable Long id) {
        return packageService.detail(id);
    }

    /** 给"未知模板"的文件人工指定模板，之后可执行入池 */
    @PostMapping("/files/{fileId}/template")
    public Map<String, Object> assignTemplate(@PathVariable Long fileId,
                                              @RequestParam String templateCode) {
        return packageService.assignTemplate(fileId, templateCode);
    }
}
