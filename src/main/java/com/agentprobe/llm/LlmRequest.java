package com.agentprobe.llm;

import java.util.List;

public record LlmRequest(
        String model,
        List<LlmMessage> messages,
        List<ToolSpec> tools,
        Double temperature,
        Integer maxTokens
) {
}
