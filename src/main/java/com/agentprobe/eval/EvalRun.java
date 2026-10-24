package com.agentprobe.eval;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "eval_run")
@Getter
@Setter
@NoArgsConstructor
public class EvalRun {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "dataset_version", length = 32)
    private String datasetVersion;

    @Column(name = "agent_version", length = 32)
    private String agentVersion;

    @Column(name = "prompt_version", length = 32)
    private String promptVersion;

    @Column(length = 64)
    private String model;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private EvalStatus status;

    @Column(name = "cases_total", nullable = false)
    private int casesTotal;

    @Column(name = "cases_passed", nullable = false)
    private int casesPassed;

    @Column(name = "metrics_json", columnDefinition = "LONGTEXT")
    private String metricsJson;

    @Column(name = "baseline_id", length = 36)
    private String baselineId;

    @Column(name = "started_at", columnDefinition = "DATETIME(3)")
    private Instant startedAt;

    @Column(name = "finished_at", columnDefinition = "DATETIME(3)")
    private Instant finishedAt;

    @Column(name = "created_at", nullable = false, columnDefinition = "DATETIME(3)")
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
        if (status == null) {
            status = EvalStatus.PENDING;
        }
    }
}
