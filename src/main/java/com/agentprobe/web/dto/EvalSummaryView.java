package com.agentprobe.web.dto;

public record EvalSummaryView(
        String id,
        String status,
        String datasetVersion,
        String promptVersion,
        String model,
        int casesTotal,
        int casesPassed,
        double passRate,
        double avgSpeedup,
        String createdAt
) {
}
