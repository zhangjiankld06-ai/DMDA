package com.example.equipment.ledger.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/** 会话消息：user / assistant / tool 三种角色 */
@Data
@Entity
@Table(name = "agent_message")
public class AgentMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "session_id")
    private String sessionId;

    private String role;

    @Column(columnDefinition = "TEXT")
    private String content;

    /** 工具调用记录 JSON（用于前端展示「思考过程」） */
    @Column(name = "tool_calls", columnDefinition = "TEXT")
    private String toolCalls;

    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
