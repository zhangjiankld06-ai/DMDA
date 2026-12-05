package com.example.equipment.repository;

import com.example.equipment.entity.Equipment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.Optional;

/**
 * 数据访问层（DAO）
 *
 * 继承两个接口就拥有全部 CRUD 能力，无需写 SQL：
 * - JpaRepository：save / findById / count / delete 等现成方法
 * - JpaSpecificationExecutor：支持动态条件查询（按筛选参数拼 WHERE）
 */
public interface EquipmentRepository
        extends JpaRepository<Equipment, Long>, JpaSpecificationExecutor<Equipment> {

    /**
     * 方法名派生查询：JPA 按方法名自动生成 SQL
     * countByIsSpecial("是") => SELECT COUNT(*) FROM equipment WHERE is_special = '是'
     */
    long countByIsSpecial(String isSpecial);

    long countByIsHighRiskPump(String isHighRiskPump);

    /** 按设备编码查（台账入库时判断新增还是更新） */
    Optional<Equipment> findByEquipmentCode(String equipmentCode);
}
