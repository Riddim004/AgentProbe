package com.agentprobe.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "agentprobe.runtime")
public record RuntimeProperties(
        int maxSteps,
        int maxRepairs,
        int maxToolOutputChars,
        Duration leaseTtl,
        long recoveryIntervalMs,
        int workerCoreSize,
        int workerMaxSize,
        int workerQueueCapacity
) {
}
