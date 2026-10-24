package com.agentprobe.agent;

import java.util.List;

public record AgentDefinition(
        String name,
        String promptVersion,
        String promptHash,
        String systemPrompt,
        String userPrompt,
        String model,
        double temperature,
        int maxSteps,
        List<String> toolNames
) {
}
