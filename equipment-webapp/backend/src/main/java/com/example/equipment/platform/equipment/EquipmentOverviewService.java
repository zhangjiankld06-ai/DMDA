package com.example.equipment.platform.equipment;

import com.example.equipment.entity.Equipment;
import com.example.equipment.repository.EquipmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class EquipmentOverviewService {

    private final EquipmentRepository equipmentRepository;
    private final EquipmentExternalMappingRepository mappingRepository;

    @Transactional(readOnly = true)
    public Map<String, Object> overview(Long equipmentId) {
        Equipment equipment = equipmentRepository.findById(equipmentId)
                .orElseThrow(() -> new IllegalArgumentException("设备不存在：" + equipmentId));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("equipment", equipment);
        result.put("externalMappings", mappingRepository.findByEquipmentIdOrderByIdAsc(equipmentId));
        return result;
    }
}
