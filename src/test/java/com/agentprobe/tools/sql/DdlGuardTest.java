package com.agentprobe.tools.sql;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DdlGuardTest {

    private SchemaCatalog catalog;
    private DdlGuard guard;

    @BeforeEach
    void setUp() {
        catalog = mock(SchemaCatalog.class);
        lenient().when(catalog.requireAllowed("orders")).thenReturn("orders");
        lenient().when(catalog.columns("orders"))
                .thenReturn(Set.of("id", "user_id", "status", "created_at", "amount"));
        guard = new DdlGuard(catalog);
    }

    @Test
    void parsesCreateIndex() {
        List<IndexSpec> specs = guard.validate(List.of(
                "CREATE INDEX idx_orders_user_created ON orders(user_id, created_at)"));

        assertThat(specs).hasSize(1);
        assertThat(specs.getFirst().table()).isEqualTo("orders");
        assertThat(specs.getFirst().columns()).containsExactly("user_id", "created_at");
        assertThat(specs.getFirst().unique()).isFalse();
    }

    @Test
    void parsesAlterTableAddUniqueIndex() {
        List<IndexSpec> specs = guard.validate(List.of(
                "ALTER TABLE orders ADD UNIQUE INDEX idx_orders_status (status)"));

        assertThat(specs.getFirst().unique()).isTrue();
        assertThat(specs.getFirst().columns()).containsExactly("status");
    }

    @Test
    void rejectsNonIndexDdl() {
        assertThatThrownBy(() -> guard.validate(List.of("DROP TABLE orders")))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Only simple CREATE INDEX");
    }

    @Test
    void rejectsMultipleStatementsInOneDdl() {
        assertThatThrownBy(() -> guard.validate(List.of(
                "CREATE INDEX a ON orders(status); DROP TABLE orders")))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Multiple DDL statements");
    }

    @Test
    void rejectsUnknownColumn() {
        assertThatThrownBy(() -> guard.validate(List.of(
                "CREATE INDEX idx_orders_missing ON orders(nope)")))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Column does not exist");
    }

    @Test
    void rejectsTooManyColumnsAndIndexes() {
        assertThatThrownBy(() -> guard.validate(List.of(
                "CREATE INDEX idx_wide ON orders(user_id, status, created_at, amount, id)")))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("too many columns");

        assertThatThrownBy(() -> guard.validate(List.of(
                "CREATE INDEX a ON orders(user_id)",
                "CREATE INDEX b ON orders(status)",
                "CREATE INDEX c ON orders(created_at)",
                "CREATE INDEX d ON orders(amount)")))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("At most 3");
    }

    @Test
    void rejectsDuplicateIndexNames() {
        assertThatThrownBy(() -> guard.validate(List.of(
                "CREATE INDEX idx_a ON orders(user_id)",
                "CREATE INDEX idx_a ON orders(status)")))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Duplicate index name");
    }

    @Test
    void rejectsTablesOutsideTheAllowList() {
        when(catalog.requireAllowed("secret"))
                .thenThrow(new UnsafeSqlException("Table is not allowed: secret"));

        assertThatThrownBy(() -> guard.validate(List.of(
                "CREATE INDEX idx_secret ON secret(value)")))
                .isInstanceOf(UnsafeSqlException.class)
                .hasMessageContaining("Table is not allowed");
    }
}
