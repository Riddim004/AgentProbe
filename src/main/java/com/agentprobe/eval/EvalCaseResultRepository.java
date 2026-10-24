package com.agentprobe.eval;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface EvalCaseResultRepository extends JpaRepository<EvalCaseResult, Long> {

    List<EvalCaseResult> findByEvalRunIdOrderByCaseIdAsc(String evalRunId);

    long countByEvalRunIdAndPassedTrue(String evalRunId);
}
