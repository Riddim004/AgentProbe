package com.agentprobe.web.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.List;

public record RunView(
        String id,
        String agentName,
        String promptVersion,
        String promptHash,
        String model,
        String status,
        String state,
        int stepNo,
        JsonNode input,
        JsonNode result,
        String error,
        int totalPromptTokens,
        int totalCompletionTokens,
        BigDecimal estimatedCost,
        String createdAt,
        String updatedAt,
        long durationMs,
        List<StepView> steps,
        List<ToolCallView> toolCalls
) {
}
