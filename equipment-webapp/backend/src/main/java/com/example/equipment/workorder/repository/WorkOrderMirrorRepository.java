package com.example.equipment.workorder.repository;

import com.example.equipment.workorder.entity.WorkOrderMirror;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface WorkOrderMirrorRepository extends JpaRepository<WorkOrderMirror, Long> {

    Optional<WorkOrderMirror> findBySourceSystemAndExternalWorkOrderId(
            String sourceSystem, String externalWorkOrderId);

    List<WorkOrderMirror> findByExternalWorkOrderId(String externalWorkOrderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from WorkOrderMirror m where m.sourceSystem = :sourceSystem "
            + "and m.externalWorkOrderId = :externalWorkOrderId")
    Optional<WorkOrderMirror> findBySourceSystemAndExternalWorkOrderIdForUpdate(
            @Param("sourceSystem") String sourceSystem,
            @Param("externalWorkOrderId") String externalWorkOrderId);
}
