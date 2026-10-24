package com.agentprobe.llm;

import com.fasterxml.jackson.databind.JsonNode;

public record ToolSpec(String type, Function function) {

    public record Function(String name, String description, JsonNode parameters) {
    }

    public static ToolSpec of(String name, String description, JsonNode parameters) {
        return new ToolSpec("function", new Function(name, description, parameters));
    }
}
