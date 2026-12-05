package com.example.equipment.agent;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Entity
@Table(name = "agent_pending_action", indexes = {
        @Index(name = "idx_pending_action_session", columnList = "session_id,status"),
        @Index(name = "idx_pending_action_user", columnList = "user_id,status"),
        @Index(name = "idx_pending_action_expiry", columnList = "expires_at")
})
public class AgentPendingAction {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "session_id", nullable = false, length = 64)
    private String sessionId;

    @Column(name = "user_id", nullable = false, length = 64)
    private String userId;

    @Column(name = "tool_name", nullable = false, length = 64)
    private String toolName;

    @Column(name = "args_json", nullable = false, columnDefinition = "TEXT")
    private String argsJson;

    @Column(name = "args_hash", nullable = false, length = 64)
    private String argsHash;

    @Column(nullable = false, length = 500)
    private String summary;

    @Column(nullable = false, length = 32)
    private String status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "consumed_at")
    private LocalDateTime consumedAt;
}
