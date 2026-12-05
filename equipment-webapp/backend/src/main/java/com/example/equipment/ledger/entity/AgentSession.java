package com.example.equipment.ledger.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/** 智能体会话：记住「当前正在处理哪个批次」这类上下文 */
@Data
@Entity
@Table(name = "agent_session")
public class AgentSession {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "session_id", unique = true)
    private String sessionId;

    /** 当前批次上下文：用户说「第 15 行改成 X」时靠它知道改哪个文件 */
    @Column(name = "current_batch_id")
    private Long currentBatchId;

    /** 当前模板上下文：智能体只能为此模板准备修改方案。 */
    @Column(name = "current_template_code", length = 64)
    private String currentTemplateCode;

    /** 待用户确认的方案标识和正文；确认前不执行任何模板写入。 */
    @Column(name = "pending_proposal_id", length = 36)
    private String pendingProposalId;

    @Column(name = "pending_proposal_json", columnDefinition = "TEXT")
    private String pendingProposalJson;

    @Column(name = "pending_proposal_owner_id", length = 64)
    private String pendingProposalOwnerId;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
