package com.example.equipment.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;
import java.util.Map;

/**
 * 统计结果 DTO（Data Transfer Object）：
 * 专门用于接口返回，避免把统计中间结构直接暴露给前端
 */
@Getter
@Setter
public class StatsDTO {
    private Long total;                 // 设备总数
    private Long specialCount;           // 特种设备数
    private Long highRiskPumpCount;     // 高危泵数
    private List<ItemCount> bySpecialty; // 按专业统计
    private List<ItemCount> byStatus;    // 按状态统计
    private List<ItemCount> byGrade;     // 按等级统计

    @Getter
    @Setter
    public static class ItemCount {
        private final String name;
        private final Long count;

        public ItemCount(String name, Long count) {
            this.name = name;
            this.count = count;
        }
    }
}
