package com.agentprobe.tool;

import com.fasterxml.jackson.databind.JsonNode;

public record ToolContext(String runId, int stepNo, String traceId, JsonNode runInput) {
}
