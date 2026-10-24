package com.agentprobe.web.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;

public record EvalCaseResultView(
        String caseId,
        String runId,
        boolean passed,
        double score,
        Double speedup,
        Integer latencyMs,
        Integer promptTokens,
        Integer completionTokens,
        Double judgeScore,
        BigDecimal estimatedCost,
        String failureReason,
        JsonNode checks
) {
}
