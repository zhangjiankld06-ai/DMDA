package com.example.equipment.platform.equipment;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/platform/equipment")
@RequiredArgsConstructor
public class PlatformEquipmentController {

    private final EquipmentOverviewService overviewService;

    @GetMapping("/{id}/overview")
    public EquipmentOverviewResponse overview(@PathVariable Long id) {
        return overviewService.overview(id);
    }
}
