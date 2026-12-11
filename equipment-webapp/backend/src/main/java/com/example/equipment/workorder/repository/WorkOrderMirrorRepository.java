package com.example.equipment.workorder.repository;

import com.example.equipment.workorder.entity.WorkOrderMirror;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface WorkOrderMirrorRepository extends JpaRepository<WorkOrderMirror, Long> {

    Optional<WorkOrderMirror> findBySourceSystemAndExternalWorkOrderId(
            String sourceSystem, String externalWorkOrderId);
}
