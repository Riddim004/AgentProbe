package com.agentprobe.tool;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ToolResult(boolean success, JsonNode data, String error, long durationMs) {

    public static ToolResult ok(JsonNode data) {
        return new ToolResult(true, data, null, 0);
    }

    public static ToolResult error(String error) {
        return new ToolResult(false, null, error, 0);
    }

    public String toLlmContent(ObjectMapper mapper, int maxChars) {
        ObjectNode node = mapper.createObjectNode();
        node.put("success", success);
        if (data != null) {
            node.set("data", data);
        }
        if (error != null) {
            node.put("error", error);
        }
        String text = node.toString();
        if (text.length() > maxChars) {
            return text.substring(0, maxChars) + "...[truncated]";
        }
        return text;
    }

    public String toStorageJson(ObjectMapper mapper) {
        try {
            return mapper.writeValueAsString(this);
        } catch (Exception e) {
            return "{\"success\":false,\"error\":\"failed to serialize tool result\"}";
        }
    }
}
