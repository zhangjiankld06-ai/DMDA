package com.example.equipment.workorder.entity;

import com.example.equipment.workorder.model.StandardWorkOrderStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "integration_work_order",
        uniqueConstraints = @UniqueConstraint(name = "uk_work_order_mirror",
                columnNames = {"source_system", "external_work_order_id"}))
public class WorkOrderMirror {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "source_system", nullable = false, length = 64)
    private String sourceSystem;

    @Column(name = "external_work_order_id", nullable = false, length = 128)
    private String externalWorkOrderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "standard_status", nullable = false, length = 32)
    private StandardWorkOrderStatus standardStatus;

    @Column(name = "remote_status", nullable = false, length = 128)
    private String remoteStatus;

    @Column(name = "title", length = 500)
    private String title;

    @Column(name = "device_external_code", length = 128)
    private String deviceExternalCode;

    @Column(name = "snapshot_json", columnDefinition = "TEXT")
    private String snapshotJson;

    @Column(name = "last_synced_at", nullable = false)
    private LocalDateTime lastSyncedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version = 0L;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false, insertable = false, updatable = false)
    private LocalDateTime updatedAt;
}
