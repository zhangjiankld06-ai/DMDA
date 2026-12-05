package com.example.equipment.service;

import com.example.equipment.dto.StatsDTO;
import com.example.equipment.repository.EquipmentRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 统计服务：演示两种聚合查询方式
 * 1. 方法名派生查询（countBy...）—— Spring Data JPA 的魔法
 * 2. EntityManager 原生 SQL —— GROUP BY 聚合的直观写法
 */
@Service
@RequiredArgsConstructor
public class StatsService {

    private final EquipmentRepository repository;
    private final EntityManager entityManager;

    @SuppressWarnings("unchecked")
    public StatsDTO getStats() {
        StatsDTO dto = new StatsDTO();
        dto.setTotal(repository.count());

        // 方法名派生查询：JPA 自动根据方法名生成 SQL
        dto.setSpecialCount(repository.countByIsSpecial("是"));
        dto.setHighRiskPumpCount(repository.countByIsHighRiskPump("是"));

        // 原生 SQL 分组统计
        dto.setBySpecialty(groupCount("specialty"));
        dto.setByStatus(groupCount("status"));
        dto.setByGrade(groupCount("grade"));
        return dto;
    }

    @SuppressWarnings("unchecked")
    private List<StatsDTO.ItemCount> groupCount(String column) {
        String sql = "SELECT COALESCE(NULLIF(" + column + ", ''), '未知'), COUNT(*) " +
                "FROM equipment GROUP BY COALESCE(NULLIF(" + column + ", ''), '未知') " +
                "ORDER BY COUNT(*) DESC";
        Query q = entityManager.createNativeQuery(sql);
        return ((List<Object[]>) q.getResultList()).stream()
                .map(r -> new StatsDTO.ItemCount((String) r[0], ((Number) r[1]).longValue()))
                .toList();
    }

    /** 下拉筛选选项：专业 / 状态 / 等级的去重值列表 */
    public List<String> distinctValues(String column) {
        List<String> allowed = List.of("specialty", "status", "grade");
        if (!allowed.contains(column)) {
            throw new IllegalArgumentException("不支持的列: " + column);
        }
        Query q = entityManager.createNativeQuery(
                "SELECT DISTINCT " + column + " FROM equipment WHERE " + column + " IS NOT NULL AND " + column + " != '' ORDER BY 1");
        return ((List<Object>) q.getResultList()).stream().map(String::valueOf).toList();
    }
}
