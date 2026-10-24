package com.agentprobe.agent;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ToolCallRepository extends JpaRepository<ToolCallRecord, Long> {

    Optional<ToolCallRecord> findByIdempotencyKey(String idempotencyKey);

    List<ToolCallRecord> findByRunIdOrderByStepNoAscIdAsc(String runId);

    List<ToolCallRecord> findByRunIdAndToolNameOrderByIdAsc(String runId, String toolName);
}
