package com.agentprobe.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "agentprobe.shop")
public record ShopProperties(
        String host,
        int port,
        String database,
        String username,
        String password,
        int queryTimeoutSeconds,
        int maxRows,
        List<String> allowedTables
) {
    public String jdbcUrl() {
        return "jdbc:mysql://" + host + ":" + port + "/" + database
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
                + "&characterEncoding=utf8&useCursorFetch=true";
    }
}
