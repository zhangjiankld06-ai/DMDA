package com.example.equipment.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 设备主数据实体 —— 与 MySQL 表 equipment_db.equipment 一一对应
 * JPA 的核心思想：Java 对象 <=> 数据库表 的自动映射（ORM）
 */
@Getter
@Setter
@Entity
@Table(name = "equipment")
public class Equipment {

    /** 主键，数据库自增 */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "erp_code", length = 64)
    private String erpCode;              // ERP设备编码

    @Column(name = "equipment_code", length = 64)
    private String equipmentCode;        // 设备编码

    @Column(name = "equipment_name", length = 255)
    private String equipmentName;        // 设备名称

    @Column(length = 32)
    private String specialty;            // 设备专业

    @Column(name = "tag_number", length = 64)
    private String tagNumber;            // 设备位号

    @Column(length = 8)
    private String grade;                // 设备等级 A/B/C/D

    @Column(name = "category_code", length = 32)
    private String categoryCode;         // 设备分类编码

    @Column(name = "func_location_code", length = 64)
    private String funcLocationCode;     // 功能位置编码

    @Column(name = "planner_group_code", length = 64)
    private String plannerGroupCode;     // 计划员组编码

    @Column(length = 32)
    private String status;                // 设备状态（在用/停用等）

    @Column(name = "tech_status", length = 32)
    private String techStatus;           // 设备技术状态

    @Column(name = "is_special", length = 8)
    private String isSpecial;            // 是否特种设备

    @Column(name = "is_high_risk_pump", length = 8)
    private String isHighRiskPump;       // 是否高危泵

    @Column(name = "company_code", length = 16)
    private String companyCode;          // 公司代码

    @Column(name = "cost_center_code", length = 32)
    private String costCenterCode;       // 成本中心编码

    @Column(name = "parent_code", length = 64)
    private String parentCode;           // 上一级设备编码

    @Column(precision = 16, scale = 3)
    private BigDecimal weight;           // 重量

    @Column(name = "weight_unit", length = 16)
    private String weightUnit;           // 重量单位

    @Column(length = 128)
    private String dimension;            // 尺寸大小

    @Column(name = "commission_date")
    private LocalDate commissionDate;    // 投入运行日期

    @Column(name = "purchase_amount", precision = 16, scale = 2)
    private BigDecimal purchaseAmount;   // 购置金额（元）

    @Column(name = "purchase_date")
    private LocalDate purchaseDate;      // 购置日期

    @Column(length = 255)
    private String manufacturer;         // 制造商

    @Column(name = "manufacturer_country", length = 64)
    private String manufacturerCountry;  // 制造商国家

    @Column(name = "spec_model", length = 255)
    private String specModel;            // 规格型号

    @Column(name = "manufacture_year")
    private Integer manufactureYear;     // 制造年

    @Column(name = "manufacture_month")
    private Integer manufactureMonth;    // 制造月

    @Column(name = "factory_number", length = 128)
    private String factoryNumber;        // 出厂编号

    @Column(length = 255)
    private String seller;               // 销售商

    @Column(name = "asset_code", length = 64)
    private String assetCode;            // 资产编码

    @Column(name = "depreciation_years")
    private Integer depreciationYears;  // 折旧年限（年）

    @Column(name = "repair_unit_code", length = 64)
    private String repairUnitCode;       // 维修单位编码

    @Column(name = "wbs_code", length = 64)
    private String wbsCode;              // WBS编码

    @Column(name = "install_date")
    private LocalDate installDate;       // 安装日期

    @Column(name = "install_location", length = 255)
    private String installLocation;     // 安装地点

    @Column(name = "install_unit", length = 255)
    private String installUnit;          // 安装单位

    @Column(name = "plant_area_code", length = 64)
    private String plantAreaCode;        // 工厂区域编码

    @Column(name = "design_unit", length = 255)
    private String designUnit;           // 设计单位

    @Column(name = "created_at", insertable = false, updatable = false)
    private LocalDateTime createdAt;     // 入库时间
}
