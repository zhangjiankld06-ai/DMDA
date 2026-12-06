package com.example.equipment.knowledge.repository;

import com.example.equipment.knowledge.entity.KnowledgeDocument;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface KnowledgeDocumentRepository extends JpaRepository<KnowledgeDocument, Long> {

    @Query("select d from KnowledgeDocument d "
            + "where d.reviewStatus = 'PUBLISHED' and d.parseStatus = 'PARSED' "
            + "and d.equipmentId = :equipmentId and d.permissionScope in :permissionScopes "
            + "order by d.id")
    List<KnowledgeDocument> findSearchable(@Param("equipmentId") Long equipmentId,
                                           @Param("permissionScopes") Collection<String> permissionScopes);

    @Query("select d from KnowledgeDocument d where d.equipmentId = :equipmentId "
            + "and d.permissionScope in :permissionScopes order by d.id desc")
    List<KnowledgeDocument> findVisible(@Param("equipmentId") Long equipmentId,
                                        @Param("permissionScopes") Collection<String> permissionScopes);

    @Query("select d from KnowledgeDocument d where d.equipmentId = :equipmentId "
            + "and d.permissionScope in :permissionScopes and d.reviewStatus = :reviewStatus "
            + "order by d.id desc")
    List<KnowledgeDocument> findVisibleByReviewStatus(@Param("equipmentId") Long equipmentId,
                                                      @Param("reviewStatus") String reviewStatus,
                                                      @Param("permissionScopes") Collection<String> permissionScopes);
}
