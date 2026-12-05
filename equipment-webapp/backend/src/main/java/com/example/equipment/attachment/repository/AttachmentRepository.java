package com.example.equipment.attachment.repository;

import com.example.equipment.attachment.entity.Attachment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AttachmentRepository extends JpaRepository<Attachment, Long> {
    List<Attachment> findTop100ByOrderByIdDesc();
    Optional<Attachment> findFirstBySha256(String sha256);
    long countByKind(String kind);
}
