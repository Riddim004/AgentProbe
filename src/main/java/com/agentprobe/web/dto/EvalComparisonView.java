package com.agentprobe.web.dto;

public record EvalComparisonView(
        String currentId,
        String baselineId,
        double currentPassRate,
        double baselinePassRate,
        double passRateDelta,
        double currentCost,
        double baselineCost,
        double costDelta,
        double currentLatencyMs,
        double baselineLatencyMs,
        double latencyDelta,
        boolean regression,
        double threshold
) {
}
