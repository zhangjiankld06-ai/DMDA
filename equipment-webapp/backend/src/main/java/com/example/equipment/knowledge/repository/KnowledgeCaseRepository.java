package com.example.equipment.knowledge.repository;

import com.example.equipment.knowledge.entity.KnowledgeCase;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface KnowledgeCaseRepository extends JpaRepository<KnowledgeCase, Long> {

    @Query("select c from KnowledgeCase c "
            + "where c.reviewStatus = 'PUBLISHED' and c.equipmentId = :equipmentId "
            + "and c.permissionScope in :permissionScopes order by c.id")
    List<KnowledgeCase> findSearchable(@Param("equipmentId") Long equipmentId,
                                       @Param("permissionScopes") Collection<String> permissionScopes);
}
