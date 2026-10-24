package com.agentprobe.web.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

public record EvalView(
        String id,
        String datasetVersion,
        String promptVersion,
        String model,
        String status,
        int casesTotal,
        int casesPassed,
        JsonNode metrics,
        String baselineId,
        String startedAt,
        String finishedAt,
        String createdAt,
        List<EvalCaseResultView> results
) {
}
