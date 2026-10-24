package com.agentprobe.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agentprobe.sandbox")
public record SandboxProperties(
        String host,
        int port,
        String username,
        String password,
        String databasePrefix,
        int maxConcurrent,
        int copyRowLimit,
        int queryTimeoutSeconds,
        int ddlTimeoutSeconds
) {
    public String serverJdbcUrl() {
        return "jdbc:mysql://" + host + ":" + port + "/"
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
                + "&characterEncoding=utf8&allowMultiQueries=false";
    }
}
