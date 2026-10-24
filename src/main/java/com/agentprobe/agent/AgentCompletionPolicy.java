package com.agentprobe.agent;

import com.fasterxml.jackson.databind.JsonNode;

public interface AgentCompletionPolicy {

    CompletionResult check(String runId, JsonNode answer);

    record CompletionResult(boolean ok, String reason) {

        public static CompletionResult pass() {
            return new CompletionResult(true, "ok");
        }

        public static CompletionResult fail(String reason) {
            return new CompletionResult(false, reason);
        }
    }
}
