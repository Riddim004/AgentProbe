package com.agentprobe.tools.sql;

import com.agentprobe.config.SandboxProperties;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;

@Component
public class SandboxJdbc {

    private final SandboxProperties properties;
    private final HikariDataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    public SandboxJdbc(SandboxProperties properties) {
        this.properties = properties;
        HikariConfig config = new HikariConfig();
        config.setPoolName("sandbox-pool");
        config.setJdbcUrl(properties.serverJdbcUrl());
        config.setUsername(properties.username());
        config.setPassword(properties.password());
        config.setMaximumPoolSize(Math.max(2, properties.maxConcurrent() + 1));
        config.setMinimumIdle(1);
        config.setConnectionTimeout(5000);
        this.dataSource = new HikariDataSource(config);
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        this.jdbcTemplate.setQueryTimeout(properties.ddlTimeoutSeconds());
    }

    public SandboxProperties properties() {
        return properties;
    }

    public DataSource dataSource() {
        return dataSource;
    }

    public JdbcTemplate template() {
        return jdbcTemplate;
    }

    @PreDestroy
    public void close() {
        dataSource.close();
    }
}
