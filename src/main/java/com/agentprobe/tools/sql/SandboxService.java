package com.agentprobe.tools.sql;

import com.agentprobe.config.SandboxProperties;
import com.agentprobe.config.ShopProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@Service
public class SandboxService {

    private static final Logger log = LoggerFactory.getLogger(SandboxService.class);
    private static final Pattern SAFE_DATABASE = Pattern.compile("^agent_sandbox_[a-z0-9_]+$");

    private final ShopJdbc shopJdbc;
    private final SandboxJdbc sandboxJdbc;
    private final SchemaCatalog schemaCatalog;
    private final SqlGuard sqlGuard;
    private final DdlGuard ddlGuard;
    private final ShopProperties shopProperties;
    private final SandboxProperties sandboxProperties;
    private final Semaphore semaphore;

    public SandboxService(ShopJdbc shopJdbc,
                          SandboxJdbc sandboxJdbc,
                          SchemaCatalog schemaCatalog,
                          SqlGuard sqlGuard,
                          DdlGuard ddlGuard,
                          ShopProperties shopProperties,
                          SandboxProperties sandboxProperties) {
        this.shopJdbc = shopJdbc;
        this.sandboxJdbc = sandboxJdbc;
        this.schemaCatalog = schemaCatalog;
        this.sqlGuard = sqlGuard;
        this.ddlGuard = ddlGuard;
        this.shopProperties = shopProperties;
        this.sandboxProperties = sandboxProperties;
        this.semaphore = new Semaphore(Math.max(1, sandboxProperties.maxConcurrent()), true);
    }

    public SandboxValidation validateIndexes(String runId, int stepNo, String sql, List<String> ddls) {
        SqlValidation validation = sqlGuard.validate(sql);
        List<IndexSpec> indexes = ddlGuard.validate(ddls);
        for (IndexSpec index : indexes) {
            if (!validation.tables().contains(index.table().toLowerCase(Locale.ROOT))) {
                throw new UnsafeSqlException("Index table is not referenced by the query: " + index.table());
            }
        }
        boolean acquired;
        try {
            acquired = semaphore.tryAcquire(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SandboxException("Interrupted while waiting for sandbox slot", e);
        }
        if (!acquired) {
            throw new SandboxException("Too many concurrent sandbox validations", null);
        }

        String sandbox = sandboxName(runId, stepNo);
        long rowsCopied = 0;
        try {
            createDatabase(sandbox);
            for (String table : validation.sortedTables()) {
                rowsCopied += copyTable(sandbox, schemaCatalog.requireAllowed(table));
            }
            String planBefore = explainJson(sandbox, sql);
            QueryMeasurement before = measure(sandbox, sql);
            List<String> applied = new ArrayList<>();
            for (IndexSpec index : indexes) {
                String ddl = index.sandboxDdl(sandbox);
                sandboxJdbc.template().execute(ddl);
                applied.add(index.displayDdl());
            }
            String planAfter = explainJson(sandbox, sql);
            QueryMeasurement after = measure(sandbox, sql);
            double speedup = before.medianMs() / Math.max(after.medianMs(), 0.01);
            log.info("sandbox validated runId={} step={} sandbox={} tables={} rows={} beforeMs={} afterMs={} speedup={}",
                    runId, stepNo, sandbox, validation.tables(), rowsCopied,
                    before.medianMs(), after.medianMs(), round(speedup));
            return new SandboxValidation(
                    sandbox,
                    List.copyOf(applied),
                    validation.sortedTables(),
                    rowsCopied,
                    before.medianMs(),
                    after.medianMs(),
                    round(speedup),
                    planBefore,
                    planAfter
            );
        } catch (UnsafeSqlException | SandboxException e) {
            throw e;
        } catch (Exception e) {
            throw new SandboxException("Sandbox validation failed: " + e.getMessage(), e);
        } finally {
            dropDatabase(sandbox);
            semaphore.release();
        }
    }

    private void createDatabase(String sandbox) {
        if (!SAFE_DATABASE.matcher(sandbox).matches()) {
            throw new SandboxException("Unsafe sandbox database name: " + sandbox, null);
        }
        sandboxJdbc.template().execute("CREATE DATABASE `" + sandbox + "` CHARACTER SET utf8mb4");
    }

    private long copyTable(String sandbox, String table) {
        String source = "`" + shopProperties.database() + "`.`" + table + "`";
        String target = "`" + sandbox + "`.`" + table + "`";
        sandboxJdbc.template().execute("CREATE TABLE " + target + " LIKE " + source);
        long start = System.nanoTime();
        int copied = sandboxJdbc.template().update(
                "INSERT INTO " + target + " SELECT * FROM " + source + " LIMIT " + sandboxProperties.copyRowLimit());
        log.info("sandbox copied table={} rows={} durationMs={}", table, copied,
                (System.nanoTime() - start) / 1_000_000);
        return copied;
    }

    private QueryMeasurement measure(String sandbox, String sql) {
        List<Double> timings = new ArrayList<>();
        long rows = 0;
        try (Connection connection = sandboxJdbc.dataSource().getConnection()) {
            connection.setCatalog(sandbox);
            connection.setReadOnly(true);
            for (int i = 0; i < 4; i++) {
                long start = System.nanoTime();
                long currentRows = 0;
                try (PreparedStatement statement = connection.prepareStatement(
                        sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
                    statement.setQueryTimeout(sandboxProperties.queryTimeoutSeconds());
                    statement.setFetchSize(1000);
                    try (ResultSet resultSet = statement.executeQuery()) {
                        while (resultSet.next()) {
                            currentRows++;
                        }
                    }
                }
                if (i > 0) {
                    timings.add((System.nanoTime() - start) / 1_000_000.0);
                }
                rows = currentRows;
            }
        } catch (SQLException e) {
            throw new SandboxException("Sandbox query failed: " + e.getMessage(), e);
        }
        timings.sort(Double::compareTo);
        double median = timings.get(timings.size() / 2);
        int p95Index = Math.max(0, Math.min(timings.size() - 1, (int) Math.ceil(timings.size() * 0.95) - 1));
        return new QueryMeasurement(round(median), round(timings.get(p95Index)), rows, timings.size());
    }

    private String explainJson(String sandbox, String sql) {
        try (Connection connection = sandboxJdbc.dataSource().getConnection()) {
            connection.setCatalog(sandbox);
            connection.setReadOnly(true);
            try (PreparedStatement statement = connection.prepareStatement("EXPLAIN FORMAT=JSON " + sql)) {
                statement.setQueryTimeout(sandboxProperties.queryTimeoutSeconds());
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (resultSet.next()) {
                        return resultSet.getString(1);
                    }
                }
            }
        } catch (SQLException e) {
            throw new SandboxException("Sandbox EXPLAIN failed: " + e.getMessage(), e);
        }
        return "{}";
    }

    private void dropDatabase(String sandbox) {
        try {
            sandboxJdbc.template().execute("DROP DATABASE IF EXISTS `" + sandbox + "`");
        } catch (Exception e) {
            log.warn("Failed to drop sandbox {}: {}", sandbox, e.getMessage());
        }
    }

    private String sandboxName(String runId, int stepNo) {
        String safeRunId = runId == null ? "run" : runId.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
        String prefix = sandboxProperties.databasePrefix() == null ? "agent_sandbox_" : sandboxProperties.databasePrefix();
        String name = (prefix + safeRunId + "_" + stepNo + "_" + ThreadLocalRandom.current().nextInt(1000, 10000))
                .toLowerCase(Locale.ROOT);
        if (name.length() > 64) {
            name = name.substring(0, 64);
        }
        return name;
    }

    private double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    public record QueryMeasurement(double medianMs, double p95Ms, long rows, int runs) {
    }

    public record SandboxValidation(
            String sandbox,
            List<String> appliedDdl,
            List<String> tables,
            long rowsCopied,
            double beforeMs,
            double afterMs,
            double speedup,
            String planBefore,
            String planAfter
    ) {
    }
}
