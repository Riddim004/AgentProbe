package com.agentprobe.agent;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AgentStepRepository extends JpaRepository<AgentStep, Long> {

    List<AgentStep> findByRunIdOrderByStepNoAsc(String runId);

    Optional<AgentStep> findTopByRunIdOrderByStepNoDesc(String runId);
}
