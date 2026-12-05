package com.example.equipment.platform.equipment;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface EquipmentExternalMappingRepository extends JpaRepository<EquipmentExternalMapping, Long> {

    List<EquipmentExternalMapping> findByEquipmentIdOrderByIdAsc(Long equipmentId);
}
