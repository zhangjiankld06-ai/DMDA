package com.example.equipment.platform.equipment;

import com.example.equipment.entity.Equipment;

import java.util.List;

/** 设备全景的受限响应，避免泄露主数据实体中的财务和组织敏感字段。 */
public record EquipmentOverviewResponse(
        EquipmentView equipment,
        List<ExternalMappingView> externalMappings) {

    public static EquipmentOverviewResponse of(
            Equipment equipment, List<EquipmentExternalMapping> mappings) {
        EquipmentView equipmentView = new EquipmentView(
                equipment.getId(), equipment.getEquipmentCode(), equipment.getEquipmentName(),
                equipment.getSpecialty(), equipment.getTagNumber(), equipment.getGrade(), equipment.getStatus());
        List<ExternalMappingView> mappingViews = mappings.stream()
                .map(mapping -> new ExternalMappingView(mapping.getId(), mapping.getSourceSystem(),
                        mapping.getExternalEquipmentCode(), mapping.getMappingMetadataJson(), mapping.getEnabled()))
                .toList();
        return new EquipmentOverviewResponse(equipmentView, mappingViews);
    }

    public record EquipmentView(
            Long id,
            String equipmentCode,
            String equipmentName,
            String specialty,
            String tagNumber,
            String grade,
            String status) {
    }

    public record ExternalMappingView(
            Long id,
            String sourceSystem,
            String externalEquipmentCode,
            String mappingMetadataJson,
            Boolean enabled) {
    }
}
