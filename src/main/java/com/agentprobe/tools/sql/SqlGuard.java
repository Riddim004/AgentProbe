package com.agentprobe.tools.sql;

import com.alibaba.druid.DbType;
import com.alibaba.druid.sql.SQLUtils;
import com.alibaba.druid.sql.ast.SQLStatement;
import com.alibaba.druid.sql.ast.expr.SQLMethodInvokeExpr;
import com.alibaba.druid.sql.ast.statement.SQLExprTableSource;
import com.alibaba.druid.sql.ast.statement.SQLSelectStatement;
import com.alibaba.druid.sql.visitor.SQLASTVisitorAdapter;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

@Component
public class SqlGuard {

    private static final int MAX_SQL_LENGTH = 20_000;
    private static final Pattern EXECUTABLE_COMMENT = Pattern.compile("/\\*!");
    private static final Pattern FORBIDDEN_CLAUSE = Pattern.compile(
            "(?is)\\b(?:into\\s+(?:outfile|dumpfile)|for\\s+update|lock\\s+in\\s+share\\s+mode|procedure\\s+analyse)\\b");
    private static final Set<String> FORBIDDEN_FUNCTIONS = Set.of(
            "sleep", "benchmark", "load_file", "get_lock", "release_lock",
            "master_pos_wait", "sys_eval", "sys_exec", "uuid_short"
    );

    private final SchemaCatalog schemaCatalog;

    public SqlGuard(SchemaCatalog schemaCatalog) {
        this.schemaCatalog = schemaCatalog;
    }

    public SqlValidation validate(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new UnsafeSqlException("SQL is empty");
        }
        if (sql.length() > MAX_SQL_LENGTH) {
            throw new UnsafeSqlException("SQL is too long");
        }
        if (EXECUTABLE_COMMENT.matcher(sql).find()) {
            throw new UnsafeSqlException("Executable comments are not allowed");
        }
        if (FORBIDDEN_CLAUSE.matcher(sql).find()) {
            throw new UnsafeSqlException("Forbidden SQL clause detected");
        }
        String normalizedStart = sql.stripLeading().toLowerCase(Locale.ROOT);
        if (normalizedStart.startsWith("with")) {
            throw new UnsafeSqlException("CTE/WITH queries are not supported; use a subquery instead");
        }

        List<SQLStatement> statements;
        try {
            statements = SQLUtils.parseStatements(sql, DbType.mysql);
        } catch (Exception e) {
            throw new UnsafeSqlException("Cannot parse SQL: " + e.getMessage());
        }
        if (statements.size() != 1) {
            throw new UnsafeSqlException("Exactly one SQL statement is allowed");
        }
        SQLStatement statement = statements.getFirst();
        if (!(statement instanceof SQLSelectStatement)) {
            throw new UnsafeSqlException("Only SELECT statements are allowed, got " + statement.getClass().getSimpleName());
        }

        GuardVisitor visitor = new GuardVisitor();
        statement.accept(visitor);
        if (!visitor.violations.isEmpty()) {
            throw new UnsafeSqlException(String.join("; ", visitor.violations));
        }
        for (String function : visitor.functions) {
            if (FORBIDDEN_FUNCTIONS.contains(function)) {
                throw new UnsafeSqlException("Forbidden function: " + function);
            }
        }
        for (String table : visitor.tables) {
            if (!schemaCatalog.isAllowed(table)) {
                throw new UnsafeSqlException("Table is not allowed: " + table);
            }
        }
        return new SqlValidation(Set.copyOf(visitor.tables), Set.copyOf(visitor.functions));
    }

    private static final class GuardVisitor extends SQLASTVisitorAdapter {

        private final Set<String> tables = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        private final Set<String> functions = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        private final Set<String> violations = new LinkedHashSet<>();

        @Override
        public boolean visit(SQLExprTableSource x) {
            String schema = x.getSchema();
            String table = x.getTableName();
            if (schema != null && !schema.isBlank()) {
                violations.add("Schema-qualified tables are not allowed: " + schema + "." + table);
            }
            if (table != null && !table.isBlank()) {
                tables.add(table.replace("`", "").toLowerCase(Locale.ROOT));
            }
            return true;
        }

        @Override
        public boolean visit(SQLMethodInvokeExpr x) {
            if (x.getMethodName() != null) {
                functions.add(x.getMethodName().toLowerCase(Locale.ROOT));
            }
            return true;
        }
    }
}
