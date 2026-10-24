package com.agentprobe.tools.sql;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SqlGuardTest {

    private SchemaCatalog catalog;
    private SqlGuard guard;

    @BeforeEach
    void setUp() {
        catalog = mock(SchemaCatalog.class);
        lenient().when(catalog.isAllowed(anyString())).thenReturn(true);
        guard = new SqlGuard(catalog);
    }

    @Test
    void acceptsJoinsAndReportsTables() {
        SqlValidation validation = guard.validate(
                "SELECT o.id, u.city FROM orders o JOIN users u ON u.id = o.user_id WHERE o.status = 'PAID'");

        assertThat(validation.tables()).containsExactlyInAnyOrder("orders", "users");
    }

    @Test
    void rejectsNonSelectStatements() {
        assertThatThrownBy(() -> guard.validate("DELETE FROM orders"))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Only SELECT");
    }

    @Test
    void rejectsStackedStatements() {
        assertThatThrownBy(() -> guard.validate("SELECT * FROM orders; DROP TABLE users"))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Exactly one SQL statement");
    }

    @Test
    void rejectsSchemaQualifiedTables() {
        assertThatThrownBy(() -> guard.validate("SELECT * FROM mysql.user"))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Schema-qualified");
    }

    @Test
    void rejectsSleepAndBenchmarkFunctions() {
        assertThatThrownBy(() -> guard.validate("SELECT SLEEP(5) FROM orders"))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Forbidden function: sleep");
        assertThatThrownBy(() -> guard.validate("SELECT BENCHMARK(1000000, MD5('x')) FROM orders"))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Forbidden function: benchmark");
    }

    @Test
    void rejectsWriteClauses() {
        assertThatThrownBy(() -> guard.validate("SELECT * FROM orders FOR UPDATE"))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Forbidden SQL clause");
        assertThatThrownBy(() -> guard.validate("SELECT * FROM orders INTO OUTFILE '/tmp/x'"))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Forbidden SQL clause");
    }

    @Test
    void rejectsExecutableCommentsAndCtes() {
        assertThatThrownBy(() -> guard.validate("SELECT /*!50000 1 */ FROM orders"))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Executable comments");
        assertThatThrownBy(() -> guard.validate("WITH x AS (SELECT 1) SELECT * FROM x"))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("CTE/WITH");
    }

    @Test
    void rejectsTablesOutsideTheAllowList() {
        when(catalog.isAllowed("orders")).thenReturn(true);
        when(catalog.isAllowed("secret")).thenReturn(false);

        assertThatThrownBy(() -> guard.validate("SELECT * FROM secret"))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Table is not allowed");
    }
}
