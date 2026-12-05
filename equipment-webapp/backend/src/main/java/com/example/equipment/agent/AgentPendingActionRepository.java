package com.example.equipment.agent;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface AgentPendingActionRepository extends JpaRepository<AgentPendingAction, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from AgentPendingAction a where a.id = :id")
    Optional<AgentPendingAction> findByIdForUpdate(@Param("id") String id);

    List<AgentPendingAction> findBySessionIdAndStatus(String sessionId, String status);
}
