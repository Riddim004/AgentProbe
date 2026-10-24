package com.agentprobe.tools.sql;

import com.agentprobe.config.ShopProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

@Component
public class SchemaCatalog {

    private static final Pattern IDENTIFIER = Pattern.compile("^[A-Za-z0-9_]+$");

    private final ShopJdbc shopJdbc;
    private final ShopProperties properties;

    public SchemaCatalog(ShopJdbc shopJdbc, ShopProperties properties) {
        this.shopJdbc = shopJdbc;
        this.properties = properties;
    }

    public List<TableSummary> tables() {
        JdbcTemplate jdbc = shopJdbc.template();
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT TABLE_NAME, COALESCE(TABLE_ROWS, 0) AS ROWS_EST,
                       COALESCE(DATA_LENGTH, 0) AS DATA_BYTES,
                       COALESCE(INDEX_LENGTH, 0) AS INDEX_BYTES
                FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = ?
                ORDER BY TABLE_NAME
                """, properties.database());
        List<TableSummary> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String name = String.valueOf(row.get("TABLE_NAME"));
            if (!isAllowed(name)) {
                continue;
            }
            result.add(new TableSummary(
                    name,
                    number(row.get("ROWS_EST")),
                    number(row.get("DATA_BYTES")),
                    number(row.get("INDEX_BYTES"))
            ));
        }
        return result;
    }

    public TableDescription describe(String table) {
        String name = requireAllowed(table);
        JdbcTemplate jdbc = shopJdbc.template();
        List<ColumnInfo> columns = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList("""
                SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_KEY, EXTRA
                FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ?
                ORDER BY ORDINAL_POSITION
                """, properties.database(), name)) {
            columns.add(new ColumnInfo(
                    String.valueOf(row.get("COLUMN_NAME")),
                    String.valueOf(row.get("COLUMN_TYPE")),
                    "YES".equalsIgnoreCase(String.valueOf(row.get("IS_NULLABLE"))),
                    String.valueOf(row.get("COLUMN_KEY")),
                    String.valueOf(row.get("EXTRA"))
            ));
        }
        Map<String, List<String>> indexColumns = new LinkedHashMap<>();
        Map<String, Boolean> indexUnique = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList("SHOW INDEX FROM `" + name + "`")) {
            String indexName = String.valueOf(row.get("Key_name"));
            indexColumns.computeIfAbsent(indexName, k -> new ArrayList<>())
                    .add(String.valueOf(row.get("Column_name")));
            indexUnique.put(indexName, number(row.get("Non_unique")) == 0);
        }
        List<IndexInfo> indexes = new ArrayList<>();
        indexColumns.forEach((indexName, cols) -> indexes.add(
                new IndexInfo(indexName, indexUnique.getOrDefault(indexName, false), List.copyOf(cols))
        ));
        String createSql = "";
        List<Map<String, Object>> createRows = jdbc.queryForList("SHOW CREATE TABLE `" + name + "`");
        if (!createRows.isEmpty()) {
            Map<String, Object> row = createRows.getFirst();
            Object value = row.get("Create Table");
            if (value == null) {
                value = row.values().stream().skip(1).findFirst().orElse("");
            }
            createSql = String.valueOf(value);
        }
        return new TableDescription(name, columns, indexes, createSql);
    }

    public Set<String> columns(String table) {
        Set<String> result = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (ColumnInfo column : describe(table).columns()) {
            result.add(column.name());
        }
        return result;
    }

    public String requireAllowed(String table) {
        if (table == null) {
            throw new UnsafeSqlException("Table name is required");
        }
        String normalized = table.replace("`", "").trim().toLowerCase(Locale.ROOT);
        if (!IDENTIFIER.matcher(normalized).matches()) {
            throw new UnsafeSqlException("Invalid table name: " + table);
        }
        if (!isAllowed(normalized)) {
            throw new UnsafeSqlException("Table is not allowed: " + table);
        }
        return normalized;
    }

    public boolean isAllowed(String table) {
        if (table == null) {
            return false;
        }
        String normalized = table.replace("`", "").trim().toLowerCase(Locale.ROOT);
        return properties.allowedTables().stream().anyMatch(t -> t.equalsIgnoreCase(normalized));
    }

    private long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    public record TableSummary(String name, long estimatedRows, long dataBytes, long indexBytes) {
    }

    public record ColumnInfo(String name, String type, boolean nullable, String key, String extra) {
    }

    public record IndexInfo(String name, boolean unique, List<String> columns) {
    }

    public record TableDescription(String name, List<ColumnInfo> columns, List<IndexInfo> indexes, String createSql) {
    }
}
