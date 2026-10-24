package com.agentprobe.tools.sql;

import com.agentprobe.config.ShopProperties;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;

@Component
public class ShopJdbc {

    private final ShopProperties properties;
    private final HikariDataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    public ShopJdbc(ShopProperties properties) {
        this.properties = properties;
        HikariConfig config = new HikariConfig();
        config.setPoolName("shop-readonly-pool");
        config.setJdbcUrl(properties.jdbcUrl());
        config.setUsername(properties.username());
        config.setPassword(properties.password());
        config.setMaximumPoolSize(4);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(5000);
        config.setReadOnly(true);
        config.setConnectionInitSql("SET SESSION TRANSACTION READ ONLY");
        this.dataSource = new HikariDataSource(config);
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        this.jdbcTemplate.setQueryTimeout(properties.queryTimeoutSeconds());
        this.jdbcTemplate.setMaxRows(properties.maxRows());
    }

    public ShopProperties properties() {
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
