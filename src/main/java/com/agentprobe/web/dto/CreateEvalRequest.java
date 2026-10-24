package com.agentprobe.web.dto;

public record CreateEvalRequest(
        String datasetVersion,
        String promptVersion,
        String model,
        String baselineId,
        Integer limit
) {
}
