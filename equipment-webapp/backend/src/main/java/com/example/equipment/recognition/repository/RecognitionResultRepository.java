package com.example.equipment.recognition.repository;

import com.example.equipment.recognition.entity.RecognitionResult;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface RecognitionResultRepository extends JpaRepository<RecognitionResult, Long> {
    List<RecognitionResult> findTop50ByOrderByIdDesc();
    List<RecognitionResult> findByAttachmentIdOrderByIdDesc(Long attachmentId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from RecognitionResult r where r.id = :id")
    Optional<RecognitionResult> findByIdForUpdate(@Param("id") Long id);
}
