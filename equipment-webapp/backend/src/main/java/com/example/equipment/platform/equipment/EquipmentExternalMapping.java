package com.example.equipment.platform.equipment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "equipment_external_mapping",
        uniqueConstraints = @UniqueConstraint(name = "uk_equipment_external_mapping",
                columnNames = {"source_system", "external_equipment_code"}),
        indexes = @Index(name = "idx_equipment_mapping_equipment", columnList = "equipment_id"))
public class EquipmentExternalMapping {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "equipment_id", nullable = false)
    private Long equipmentId;

    @Column(name = "source_system", nullable = false, length = 64)
    private String sourceSystem;

    @Column(name = "external_equipment_code", nullable = false, length = 128)
    private String externalEquipmentCode;

    @Column(name = "mapping_metadata_json", columnDefinition = "TEXT")
    private String mappingMetadataJson;

    @Column(nullable = false)
    private Boolean enabled = true;

    @Column(name = "created_at", insertable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", insertable = false, updatable = false)
    private LocalDateTime updatedAt;
}
