package com.agentprobe.tool;

import com.fasterxml.jackson.databind.JsonNode;

public interface AgentTool {

    String name();

    String description();

    JsonNode parameterSchema();

    ToolResult execute(ToolContext context, JsonNode arguments);

    default boolean sideEffecting() {
        return false;
    }

    default int timeoutSeconds() {
        return 30;
    }
}
