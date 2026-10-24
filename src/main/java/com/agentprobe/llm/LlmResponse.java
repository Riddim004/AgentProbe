package com.agentprobe.llm;

import java.util.List;

public record LlmResponse(
        String model,
        String content,
        String reasoningContent,
        List<ToolCall> toolCalls,
        String finishReason,
        Usage usage,
        long latencyMs
) {

    public record Usage(int promptTokens, int completionTokens, int totalTokens) {
        public static Usage empty() {
            return new Usage(0, 0, 0);
        }
    }

    public boolean hasToolCalls() {
        return toolCalls != null && !toolCalls.isEmpty();
    }
}
