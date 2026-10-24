package com.agentprobe.tools.sql;

import com.agentprobe.config.ShopProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Component
public class ReadOnlySqlExecutor {

    private final ShopJdbc shopJdbc;
    private final SqlGuard sqlGuard;
    private final ShopProperties properties;
    private final ObjectMapper mapper;

    public ReadOnlySqlExecutor(ShopJdbc shopJdbc, SqlGuard sqlGuard, ShopProperties properties, ObjectMapper mapper) {
        this.shopJdbc = shopJdbc;
        this.sqlGuard = sqlGuard;
        this.properties = properties;
        this.mapper = mapper;
    }

    public List<Map<String, Object>> query(String sql) {
        sqlGuard.validate(sql);
        try {
            return shopJdbc.template().queryForList(sql);
        } catch (Exception e) {
            throw new SqlExecutionException("Query failed: " + e.getMessage(), e);
        }
    }

    public QueryMeasurement measure(String sql) {
        sqlGuard.validate(sql);
        List<Double> timings = new ArrayList<>();
        long rows = 0;
        for (int i = 0; i < 4; i++) {
            long start = System.nanoTime();
            long currentRows = execute(sql);
            double elapsedMs = (System.nanoTime() - start) / 1_000_000.0;
            if (i > 0) {
                timings.add(elapsedMs);
            }
            rows = currentRows;
        }
        timings.sort(Double::compareTo);
        double median = timings.get(timings.size() / 2);
        int p95Index = Math.max(0, Math.min(timings.size() - 1, (int) Math.ceil(timings.size() * 0.95) - 1));
        return new QueryMeasurement(round(median), round(timings.get(p95Index)), rows, timings.size());
    }

    public ExplainResult explain(String sql) {
        sqlGuard.validate(sql);
        String planJson = explainJson(sql);
        String analyze = null;
        try {
            analyze = explainAnalyze(sql);
        } catch (Exception e) {
            analyze = "EXPLAIN ANALYZE unavailable: " + e.getMessage();
        }
        return new ExplainResult(planJson, summarize(planJson), analyze);
    }

    public String explainJson(String sql) {
        try (Connection connection = shopJdbc.dataSource().getConnection()) {
            connection.setReadOnly(true);
            try (PreparedStatement statement = connection.prepareStatement("EXPLAIN FORMAT=JSON " + sql)) {
                statement.setQueryTimeout(properties.queryTimeoutSeconds());
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (resultSet.next()) {
                        return resultSet.getString(1);
                    }
                    return "{}";
                }
            }
        } catch (SQLException e) {
            throw new SqlExecutionException("EXPLAIN failed: " + e.getMessage(), e);
        }
    }

    private String explainAnalyze(String sql) {
        try (Connection connection = shopJdbc.dataSource().getConnection()) {
            connection.setReadOnly(true);
            try (PreparedStatement statement = connection.prepareStatement("EXPLAIN ANALYZE " + sql)) {
                statement.setQueryTimeout(properties.queryTimeoutSeconds());
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (resultSet.next()) {
                        return resultSet.getString(1);
                    }
                    return "";
                }
            }
        } catch (SQLException e) {
            throw new SqlExecutionException("EXPLAIN ANALYZE failed: " + e.getMessage(), e);
        }
    }

    private long execute(String sql) {
        try (Connection connection = shopJdbc.dataSource().getConnection()) {
            connection.setReadOnly(true);
            try (PreparedStatement statement = connection.prepareStatement(
                    sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
                statement.setQueryTimeout(properties.queryTimeoutSeconds());
                statement.setFetchSize(1000);
                long rows = 0;
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        rows++;
                    }
                }
                return rows;
            }
        } catch (SQLException e) {
            throw new SqlExecutionException("Query failed: " + e.getMessage(), e);
        }
    }

    private String summarize(String planJson) {
        try {
            JsonNode root = mapper.readTree(planJson);
            JsonNode queryBlock = root.path("query_block");
            StringBuilder summary = new StringBuilder();
            double cost = queryBlock.path("cost_info").path("query_cost").asDouble(Double.NaN);
            if (!Double.isNaN(cost)) {
                summary.append("query_cost=").append(cost).append("; ");
            }
            collectTables(queryBlock, summary);
            return summary.isEmpty() ? "no table access found" : summary.toString();
        } catch (Exception e) {
            return "unparseable plan: " + e.getMessage();
        }
    }

    private void collectTables(JsonNode node, StringBuilder summary) {
        if (node == null) {
            return;
        }
        if (node.has("table")) {
            JsonNode table = node.get("table");
            summary.append("table=").append(table.path("table_name").asText("?"))
                    .append(", access=").append(table.path("access_type").asText("?"))
                    .append(", rows_examined=").append(table.path("rows_examined_per_scan").asText("?"))
                    .append(", key=").append(table.path("key").asText("none"))
                    .append("; ");
        }
        node.fields().forEachRemaining(entry -> {
            JsonNode child = entry.getValue();
            if (child.isObject()) {
                collectTables(child, summary);
            } else if (child.isArray()) {
                child.forEach(item -> collectTables(item, summary));
            }
        });
    }

    private double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    public record QueryMeasurement(double medianMs, double p95Ms, long rows, int runs) {
    }

    public record ExplainResult(String planJson, String summary, String analyzeText) {
    }
}
