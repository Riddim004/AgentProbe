package com.agentprobe.eval;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "eval_case_result")
@Getter
@Setter
@NoArgsConstructor
public class EvalCaseResult {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "eval_run_id", nullable = false, length = 36)
    private String evalRunId;

    @Column(name = "case_id", nullable = false, length = 64)
    private String caseId;

    @Column(name = "run_id", length = 36)
    private String runId;

    @Column(nullable = false)
    private boolean passed;

    @Column(nullable = false)
    private double score;

    @Column(name = "checks_json", columnDefinition = "LONGTEXT")
    private String checksJson;

    private Double speedup;

    @Column(name = "latency_ms")
    private Integer latencyMs;

    @Column(name = "prompt_tokens")
    private Integer promptTokens;

    @Column(name = "completion_tokens")
    private Integer completionTokens;

    @Column(name = "judge_score")
    private Double judgeScore;

    @Column(name = "estimated_cost", nullable = false, precision = 12, scale = 6)
    private BigDecimal estimatedCost = BigDecimal.ZERO;

    @Column(name = "failure_reason", columnDefinition = "TEXT")
    private String failureReason;

    @Column(name = "created_at", nullable = false, columnDefinition = "DATETIME(3)")
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
