package com.example.equipment.archive;

import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnProperty(name = "dmda.r01.enabled", havingValue = "true")
@RequiredArgsConstructor
public class LedgerPreviewController {
    private final ArchiveService archives;
    private final Optional<LedgerTemplateProvider> templates;

    @GetMapping("/api/archives/{archiveId}/ledger-preview")
    public ResponseEntity<LedgerPreview> preview(@PathVariable long archiveId) {
        if (archiveId < 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "档案编号无效");
        var provider = templates.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "模板服务未启用"));
        var detail = archives.detail(archiveId);
        var template = provider.forDevice(detail.device())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到适用该设备的台账模板"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(LedgerPreview.assemble(detail, template));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> error(ResponseStatusException ex) {
        String message = ex.getStatusCode().value() == 403 ? "没有该设备的档案权限" : ex.getReason();
        return ResponseEntity.status(ex.getStatusCode()).cacheControl(CacheControl.noStore())
            .body(Map.of("message", message));
    }
}
