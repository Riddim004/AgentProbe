package com.agentprobe.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "agentprobe.llm")
public record LlmProperties(
        String baseUrl,
        String apiKey,
        String model,
        String judgeModel,
        Duration connectTimeout,
        Duration readTimeout,
        int maxRetries
) {
}
