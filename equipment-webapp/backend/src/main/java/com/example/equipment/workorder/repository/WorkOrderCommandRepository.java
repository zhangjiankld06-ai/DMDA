package com.example.equipment.workorder.repository;

import com.example.equipment.workorder.entity.WorkOrderCommand;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface WorkOrderCommandRepository extends JpaRepository<WorkOrderCommand, Long> {

    Optional<WorkOrderCommand> findByCommandId(String commandId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from WorkOrderCommand c where c.id = :id")
    Optional<WorkOrderCommand> findByIdForUpdate(@Param("id") Long id);
}
