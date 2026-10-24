package com.agentprobe.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agentprobe.demo")
public record DemoProperties(
        boolean enabled,
        int users,
        int products,
        int orders,
        int orderItems,
        int payments
) {
}
