package com.agentprobe.tools.sql;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class DdlGuard {

    private static final int MAX_INDEXES = 3;
    private static final int MAX_COLUMNS = 4;
    private static final Pattern CREATE_INDEX = Pattern.compile(
            "(?is)^\\s*CREATE\\s+(UNIQUE\\s+)?INDEX\\s+`?([A-Za-z0-9_]+)`?\\s+ON\\s+`?([A-Za-z0-9_]+)`?\\s*\\(([^)]+)\\)\\s*$");
    private static final Pattern ALTER_ADD_INDEX = Pattern.compile(
            "(?is)^\\s*ALTER\\s+TABLE\\s+`?([A-Za-z0-9_]+)`?\\s+ADD\\s+(UNIQUE\\s+)?(?:INDEX|KEY)\\s+`?([A-Za-z0-9_]+)`?\\s*\\(([^)]+)\\)\\s*$");
    private static final Pattern COLUMN = Pattern.compile(
            "(?is)^\\s*`?([A-Za-z0-9_]+)`?\\s*(?:ASC|DESC)?\\s*$");

    private final SchemaCatalog schemaCatalog;

    public DdlGuard(SchemaCatalog schemaCatalog) {
        this.schemaCatalog = schemaCatalog;
    }

    public List<IndexSpec> validate(List<String> ddls) {
        if (ddls == null || ddls.isEmpty()) {
            throw new UnsafeSqlException("At least one index DDL is required");
        }
        if (ddls.size() > MAX_INDEXES) {
            throw new UnsafeSqlException("At most " + MAX_INDEXES + " index DDLs are allowed");
        }
        Set<String> names = new HashSet<>();
        List<IndexSpec> result = new ArrayList<>();
        for (String raw : ddls) {
            String ddl = raw == null ? "" : raw.trim();
            if (ddl.endsWith(";")) {
                ddl = ddl.substring(0, ddl.length() - 1).trim();
            }
            if (ddl.contains(";")) {
                throw new UnsafeSqlException("Multiple DDL statements are not allowed");
            }
            IndexSpec spec = parseOne(ddl);
            if (!names.add(spec.indexName().toLowerCase(Locale.ROOT))) {
                throw new UnsafeSqlException("Duplicate index name: " + spec.indexName());
            }
            result.add(spec);
        }
        return result;
    }

    private IndexSpec parseOne(String ddl) {
        Matcher create = CREATE_INDEX.matcher(ddl);
        if (create.matches()) {
            return build(
                    create.group(2),
                    create.group(3),
                    create.group(1) != null,
                    create.group(4)
            );
        }
        Matcher alter = ALTER_ADD_INDEX.matcher(ddl);
        if (alter.matches()) {
            return build(
                    alter.group(3),
                    alter.group(1),
                    alter.group(2) != null,
                    alter.group(4)
            );
        }
        throw new UnsafeSqlException("Only simple CREATE INDEX / ALTER TABLE ADD INDEX statements are allowed: " + ddl);
    }

    private IndexSpec build(String indexName, String table, boolean unique, String rawColumns) {
        if (indexName.length() > 64) {
            throw new UnsafeSqlException("Index name is too long: " + indexName);
        }
        String normalizedTable = schemaCatalog.requireAllowed(table);
        List<String> columns = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String rawColumn : rawColumns.split(",")) {
            Matcher matcher = COLUMN.matcher(rawColumn);
            if (!matcher.matches()) {
                throw new UnsafeSqlException("Only plain column indexes are supported: " + rawColumn.trim());
            }
            String column = matcher.group(1).toLowerCase(Locale.ROOT);
            if (!seen.add(column)) {
                throw new UnsafeSqlException("Duplicate column in index: " + column);
            }
            columns.add(column);
        }
        if (columns.isEmpty()) {
            throw new UnsafeSqlException("Index must contain at least one column");
        }
        if (columns.size() > MAX_COLUMNS) {
            throw new UnsafeSqlException("Index has too many columns (max " + MAX_COLUMNS + ")");
        }
        Set<String> existing = schemaCatalog.columns(normalizedTable);
        for (String column : columns) {
            if (!existing.contains(column)) {
                throw new UnsafeSqlException("Column does not exist: " + normalizedTable + "." + column);
            }
        }
        return new IndexSpec(normalizedTable, indexName, unique, List.copyOf(columns));
    }
}
