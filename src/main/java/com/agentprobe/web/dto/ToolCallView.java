package com.agentprobe.web.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record ToolCallView(
        Long id,
        int stepNo,
        String toolName,
        JsonNode arguments,
        JsonNode result,
        String status,
        String error,
        int durationMs,
        String createdAt
) {
}
