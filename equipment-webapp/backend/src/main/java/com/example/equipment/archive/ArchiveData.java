package com.example.equipment.archive;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 面向档案页的受限数据。所有设备与外部业务标识均以字符串传输。 */
public final class ArchiveData {
    private ArchiveData() {}

    public record Device(String id, String equipmentId, String source, String platformId, String code,
                         String name, String tag, String org, String unit, String period, String status) {}
    public record FileVersion(String documentId, String title, String docCode, String archiveNo,
                              String catalogId, String catalogCode, String category,
                              String fileId, String fileName, String revision, String sha256) {}
    public record Evidence(String documentId, String fileId, String fileName, String revision,
                           String sha256, String recognitionId, String fieldKey, Integer rowNo,
                           String locator, String excerpt, String sourceUnit) {}
    public record Field(String id, String featureId, String code, String name, String original,
                        String unit, String kind, int maxLength, Integer digits, String detected,
                        Double confidence, Evidence evidence, String hold) {}
    public record Maintenance(String billNo, String status, String materialCode, String material,
                              BigDecimal consumption, String unit) {}
    public record Part(String bomId, String componentId, String component, String materialCode,
                       String material, BigDecimal amount, String unit) {}
    public record Decision(String id, Boolean confirmed, String value) {}
    public record Submission(String basis, List<Decision> decisions) {}
    public record ReviewedField(Field field, String value) {}
    public record Review(long number, String actor, LocalDateTime time, Device device, List<ReviewedField> fields) {}
    public record Detail(Device device, List<FileVersion> files, List<Field> fields,
                         List<Maintenance> maintenance, List<Part> bom, double threshold,
                         String basis, List<Review> reviews) {}
}
