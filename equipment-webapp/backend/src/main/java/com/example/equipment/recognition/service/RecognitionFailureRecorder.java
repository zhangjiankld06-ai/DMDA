package com.example.equipment.recognition.service;

import com.example.equipment.recognition.entity.RecognitionResult;
import com.example.equipment.recognition.repository.RecognitionResultRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/** 在独立事务中保存识别失败留痕，避免随主事务回滚。 */
@Service
@RequiredArgsConstructor
public class RecognitionFailureRecorder {

    private final RecognitionResultRepository recRepo;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(Long attachmentId, String fileName, String engine, String rawText, Exception error) {
        RecognitionResult result = new RecognitionResult();
        result.setAttachmentId(attachmentId);
        result.setFileName(fileName);
        result.setEngine(engine);
        result.setRawText(truncate(rawText, 60000));
        result.setReason(truncate(error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage(), 1000));
        result.setStatus("failed");
        result.setCreatedAt(LocalDateTime.now());
        recRepo.save(result);
    }

    private String truncate(String value, int limit) {
        if (value == null) return null;
        return value.length() <= limit ? value : value.substring(0, limit);
    }
}
