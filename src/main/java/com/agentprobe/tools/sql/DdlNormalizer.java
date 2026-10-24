package com.agentprobe.tools.sql;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DdlNormalizer {

    private static final Pattern CREATE_INDEX = Pattern.compile(
            "(?is)^CREATE\\s+(UNIQUE\\s+)?INDEX\\s+[A-Za-z0-9_]+\\s+ON\\s+([A-Za-z0-9_]+)\\s*\\(([^)]+)\\)$");
    private static final Pattern ALTER_ADD_INDEX = Pattern.compile(
            "(?is)^ALTER\\s+TABLE\\s+([A-Za-z0-9_]+)\\s+ADD\\s+(UNIQUE\\s+)?(?:INDEX|KEY)\\s+[A-Za-z0-9_]+\\s*\\(([^)]+)\\)$");

    private DdlNormalizer() {
    }

    public static String canonical(String ddl) {
        if (ddl == null || ddl.isBlank()) {
            return null;
        }
        String value = ddl.replace("`", "")
                .replaceAll("\\s+", " ")
                .trim();
        if (value.endsWith(";")) {
            value = value.substring(0, value.length() - 1).trim();
        }
        Matcher create = CREATE_INDEX.matcher(value);
        if (create.matches()) {
            return build(create.group(2), create.group(1) != null, create.group(3));
        }
        Matcher alter = ALTER_ADD_INDEX.matcher(value);
        if (alter.matches()) {
            return build(alter.group(1), alter.group(2) != null, alter.group(3));
        }
        return null;
    }

    public static Set<String> canonicalSet(List<String> ddls) {
        Set<String> result = new LinkedHashSet<>();
        if (ddls == null) {
            return result;
        }
        for (String ddl : ddls) {
            String canonical = canonical(ddl);
            if (canonical != null) {
                result.add(canonical);
            }
        }
        return result;
    }

    /**
     * A candidate index satisfies an expected index when it starts with the expected
     * columns. Adding trailing columns (for example a covering id) keeps the access path
     * valid, while a different leading column does not.
     */
    public static boolean coversAll(Set<String> candidates, Set<String> expected) {
        if (expected.isEmpty()) {
            return true;
        }
        for (String wanted : expected) {
            if (candidates.stream().noneMatch(candidate -> covers(candidate, wanted))) {
                return false;
            }
        }
        return true;
    }

    private static boolean covers(String candidate, String expected) {
        IndexKey left = parse(candidate);
        IndexKey right = parse(expected);
        if (left == null || right == null) {
            return false;
        }
        if (!left.table.equals(right.table) || left.unique != right.unique) {
            return false;
        }
        if (right.columns.size() > left.columns.size()) {
            return false;
        }
        for (int i = 0; i < right.columns.size(); i++) {
            if (!left.columns.get(i).equals(right.columns.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static IndexKey parse(String key) {
        if (key == null) {
            return null;
        }
        String[] parts = key.split("\\|", 3);
        if (parts.length != 3) {
            return null;
        }
        List<String> columns = new ArrayList<>();
        for (String column : parts[2].split(",")) {
            if (!column.isBlank()) {
                columns.add(column.trim());
            }
        }
        return new IndexKey(parts[0], Boolean.parseBoolean(parts[1]), columns);
    }

    private record IndexKey(String table, boolean unique, List<String> columns) {
    }

    private static String build(String table, boolean unique, String rawColumns) {
        List<String> columns = new java.util.ArrayList<>();
        for (String raw : rawColumns.split(",")) {
            String column = raw.trim().toLowerCase(Locale.ROOT);
            column = column.replaceAll("\\s+(asc|desc)$", "").trim();
            if (!column.isEmpty()) {
                columns.add(column);
            }
        }
        return table.toLowerCase(Locale.ROOT) + "|" + unique + "|" + String.join(",", columns);
    }
}
