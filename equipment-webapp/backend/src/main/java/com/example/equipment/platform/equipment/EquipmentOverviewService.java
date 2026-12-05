package com.example.equipment.platform.equipment;

import com.example.equipment.entity.Equipment;
import com.example.equipment.platform.access.PlatformAccessService;
import com.example.equipment.repository.EquipmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class EquipmentOverviewService {

    private final EquipmentRepository equipmentRepository;
    private final EquipmentExternalMappingRepository mappingRepository;
    private final PlatformAccessService accessService;

    @Transactional(readOnly = true)
    public EquipmentOverviewResponse overview(Long equipmentId) {
        accessService.requirePermission(PlatformAccessService.EQUIPMENT_READ);
        Equipment equipment = equipmentRepository.findById(equipmentId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "设备不存在：" + equipmentId));
        return EquipmentOverviewResponse.of(equipment,
                mappingRepository.findByEquipmentIdOrderByIdAsc(equipmentId));
    }
}
