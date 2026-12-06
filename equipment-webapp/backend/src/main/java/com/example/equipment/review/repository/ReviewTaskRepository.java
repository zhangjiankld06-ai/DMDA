package com.example.equipment.review.repository;

import com.example.equipment.review.entity.ReviewTask;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ReviewTaskRepository extends JpaRepository<ReviewTask, Long> {

    Optional<ReviewTask> findByTargetTypeAndTargetIdAndVersion(String targetType, Long targetId, Integer version);

    List<ReviewTask> findAllByOrderByIdDesc();
}
