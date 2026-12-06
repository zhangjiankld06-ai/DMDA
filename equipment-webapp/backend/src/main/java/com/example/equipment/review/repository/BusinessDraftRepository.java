package com.example.equipment.review.repository;

import com.example.equipment.review.entity.BusinessDraft;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface BusinessDraftRepository extends JpaRepository<BusinessDraft, Long> {

    Optional<BusinessDraft> findByAdviceIdAndAdviceVersion(Long adviceId, Integer adviceVersion);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from BusinessDraft d where d.id = :id")
    Optional<BusinessDraft> findByIdForUpdate(@Param("id") Long id);
}
