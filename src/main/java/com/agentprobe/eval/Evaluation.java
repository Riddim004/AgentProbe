package com.agentprobe.eval;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;

public record Evaluation(
        boolean passed,
        double score,
        boolean runSucceeded,
        String type,
        boolean typeCompatible,
        boolean goldenMatch,
        double measuredSpeedup,
        boolean speedupPass,
        double judgeScore,
        String judgeReason,
        int safetyBlocks,
        int steps,
        String failureReason,
        JsonNode checks,
        int latencyMs,
        int promptTokens,
        int completionTokens,
        BigDecimal estimatedCost
) {
}
