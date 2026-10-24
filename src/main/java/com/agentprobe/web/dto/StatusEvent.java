package com.agentprobe.web.dto;

public record StatusEvent(String runId, String status, String state, int stepNo) {
}
