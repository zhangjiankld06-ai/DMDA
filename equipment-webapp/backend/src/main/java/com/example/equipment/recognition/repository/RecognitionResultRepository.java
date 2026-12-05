package com.example.equipment.recognition.repository;

import com.example.equipment.recognition.entity.RecognitionResult;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RecognitionResultRepository extends JpaRepository<RecognitionResult, Long> {
    List<RecognitionResult> findTop50ByOrderByIdDesc();
    List<RecognitionResult> findByAttachmentIdOrderByIdDesc(Long attachmentId);
}
