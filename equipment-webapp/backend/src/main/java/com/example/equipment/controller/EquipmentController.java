package com.example.equipment.controller;

import com.example.equipment.dto.StatsDTO;
import com.example.equipment.entity.Equipment;
import com.example.equipment.service.EquipmentService;
import com.example.equipment.service.StatsService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 接口层：定义 REST API
 *
 * GET    /api/equipments          分页查询（支持筛选）
 * GET    /api/equipments/{id}     单条详情
 * GET    /api/equipments/stats    统计数据
 * GET    /api/equipments/options  下拉筛选选项
 */
@RestController
@RequestMapping("/api/equipments")
@RequiredArgsConstructor
public class EquipmentController {

    private final EquipmentService equipmentService;
    private final StatsService statsService;

    /**
     * 分页查询
     * 示例：/api/equipments?page=1&size=20&keyword=泵&specialty=动设备
     */
    @GetMapping
    public Page<Equipment> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String specialty,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String grade,
            @RequestParam(required = false) String isSpecial,
            @RequestParam(required = false) String companyCode) {
        return equipmentService.search(keyword, specialty, status, grade,
                isSpecial, companyCode, page, size);
    }

    /** 详情 */
    @GetMapping("/{id}")
    public ResponseEntity<Equipment> detail(@PathVariable Long id) {
        Equipment e = equipmentService.getById(id);
        return e == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(e);
    }

    /** 统计 */
    @GetMapping("/stats")
    public StatsDTO stats() {
        return statsService.getStats();
    }

    /** 下拉筛选的选项列表（专业/状态/等级去重值） */
    @GetMapping("/options")
    public Map<String, List<String>> options() {
        return Map.of(
                "specialties", statsService.distinctValues("specialty"),
                "statuses", statsService.distinctValues("status"),
                "grades", statsService.distinctValues("grade"));
    }
}
