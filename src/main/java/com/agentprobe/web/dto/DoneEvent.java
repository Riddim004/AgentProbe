package com.agentprobe.web.dto;

import com.fasterxml.jackson.databind.JsonNode;

public record DoneEvent(String runId, String status, JsonNode result, String error) {
}
