package com.agentprobe.agent;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "agent_run")
@Getter
@Setter
@NoArgsConstructor
public class AgentRun {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "agent_name", nullable = false, length = 64)
    private String agentName;

    @Column(name = "prompt_version", length = 32)
    private String promptVersion;

    @Column(name = "prompt_hash", length = 64)
    private String promptHash;

    @Column(length = 64)
    private String model;

    @Column(name = "input_json", nullable = false, columnDefinition = "LONGTEXT")
    private String inputJson;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private RunStatus status;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private AgentState state;

    @Column(name = "step_no", nullable = false)
    private int stepNo;

    @Column(name = "repair_count", nullable = false)
    private int repairCount;

    @Column(name = "messages_json", columnDefinition = "LONGTEXT")
    private String messagesJson;

    @Column(name = "result_json", columnDefinition = "LONGTEXT")
    private String resultJson;

    @Column(name = "error_text", columnDefinition = "TEXT")
    private String errorText;

    @Column(name = "lease_owner", length = 96)
    private String leaseOwner;

    @Column(name = "lease_until", columnDefinition = "DATETIME(3)")
    private Instant leaseUntil;

    @Column(name = "total_prompt_tokens", nullable = false)
    private int totalPromptTokens;

    @Column(name = "total_completion_tokens", nullable = false)
    private int totalCompletionTokens;

    @Column(name = "estimated_cost", nullable = false, precision = 12, scale = 6)
    private BigDecimal estimatedCost = BigDecimal.ZERO;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, columnDefinition = "DATETIME(3)")
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false, columnDefinition = "DATETIME(3)")
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
        if (status == null) {
            status = RunStatus.QUEUED;
        }
        if (state == null) {
            state = AgentState.INIT;
        }
        if (estimatedCost == null) {
            estimatedCost = BigDecimal.ZERO;
        }
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public boolean isTerminal() {
        return status == RunStatus.SUCCEEDED || status == RunStatus.FAILED || status == RunStatus.CANCELLED;
    }
}
