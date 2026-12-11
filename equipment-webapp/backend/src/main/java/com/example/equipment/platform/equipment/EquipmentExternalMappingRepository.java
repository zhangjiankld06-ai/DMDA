package com.example.equipment.platform.equipment;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface EquipmentExternalMappingRepository extends JpaRepository<EquipmentExternalMapping, Long> {

    List<EquipmentExternalMapping> findByEquipmentIdOrderByIdAsc(Long equipmentId);

    Optional<EquipmentExternalMapping> findBySourceSystemAndExternalEquipmentCodeAndEnabledTrue(
            String sourceSystem, String externalEquipmentCode);

    List<EquipmentExternalMapping> findBySourceSystemAndEnabledTrue(String sourceSystem);
}
