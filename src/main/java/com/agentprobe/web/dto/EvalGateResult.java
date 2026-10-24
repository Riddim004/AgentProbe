package com.agentprobe.web.dto;

public record EvalGateResult(
        String evalId,
        String baselineId,
        boolean passed,
        String reason,
        double currentPassRate,
        double baselinePassRate,
        double threshold
) {
}
