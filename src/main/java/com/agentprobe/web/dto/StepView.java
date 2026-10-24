package com.agentprobe.web.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record StepView(
        Long id,
        int stepNo,
        String state,
        String model,
        String reasoning,
        String content,
        JsonNode toolCalls,
        JsonNode observation,
        int promptTokens,
        int completionTokens,
        int latencyMs,
        String createdAt
) {
}
