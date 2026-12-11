package com.example.equipment.workorder.entity;

import com.example.equipment.workorder.model.WorkOrderCommandType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "integration_work_order_command",
        uniqueConstraints = @UniqueConstraint(name = "uk_work_order_command", columnNames = "command_id"))
public class WorkOrderCommand {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "command_id", nullable = false, length = 36)
    private String commandId;

    @Column(name = "agent_action_id", length = 36)
    private String agentActionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 32)
    private WorkOrderCommandType type;

    @Column(name = "operator_id", nullable = false, length = 64)
    private String operatorId;

    @Column(name = "external_work_order_id", length = 128)
    private String externalWorkOrderId;

    @Column(name = "payload_json", nullable = false, columnDefinition = "MEDIUMTEXT")
    private String payloadJson;

    @Column(name = "result_json", columnDefinition = "MEDIUMTEXT")
    private String resultJson;

    @Column(name = "write_attempted", nullable = false)
    private Boolean writeAttempted = false;

    @Column(name = "status", nullable = false, length = 32)
    private String status = "EXECUTING";

    @Column(name = "remote_status_before", length = 128)
    private String remoteStatusBefore;

    @Column(name = "remote_status_after", length = 128)
    private String remoteStatusAfter;

    @Column(name = "correlation_id", length = 64)
    private String correlationId;

    @Column(name = "error_code", length = 64)
    private String errorCode;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;
}
