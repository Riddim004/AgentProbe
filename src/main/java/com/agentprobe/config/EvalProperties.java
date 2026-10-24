package com.agentprobe.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agentprobe.eval")
public record EvalProperties(
        int concurrency,
        int maxCases,
        double regressionThreshold,
        boolean judgeEnabled
) {
}
