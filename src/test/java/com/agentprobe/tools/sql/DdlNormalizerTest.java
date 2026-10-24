package com.agentprobe.tools.sql;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class DdlNormalizerTest {

    @Test
    void canonicalizesCreateAndAlterForms() {
        assertThat(DdlNormalizer.canonical("CREATE INDEX idx ON orders(user_id, created_at)"))
                .isEqualTo("orders|false|user_id,created_at");
        assertThat(DdlNormalizer.canonical("ALTER TABLE `orders` ADD UNIQUE KEY `idx` (`status`)"))
                .isEqualTo("orders|true|status");
    }

    @Test
    void acceptsExactAndCoveringIndexes() {
        Set<String> expected = Set.of("orders|false|user_id");

        assertThat(DdlNormalizer.coversAll(Set.of("orders|false|user_id"), expected)).isTrue();
        assertThat(DdlNormalizer.coversAll(Set.of("orders|false|user_id,created_at"), expected)).isTrue();
    }

    @Test
    void rejectsWrongLeadingColumnOrTable() {
        Set<String> expected = Set.of("orders|false|user_id");

        assertThat(DdlNormalizer.coversAll(Set.of("orders|false|created_at,user_id"), expected)).isFalse();
        assertThat(DdlNormalizer.coversAll(Set.of("users|false|user_id"), expected)).isFalse();
        assertThat(DdlNormalizer.coversAll(Set.of("orders|true|user_id"), expected)).isFalse();
    }

    @Test
    void coversEveryExpectedIndexInMultiIndexCases() {
        Set<String> expected = Set.of(
                "orders|false|user_id",
                "orders|false|product_id");

        assertThat(DdlNormalizer.coversAll(Set.of(
                "orders|false|user_id,created_at",
                "orders|false|product_id"), expected)).isTrue();
        assertThat(DdlNormalizer.coversAll(Set.of(
                "orders|false|user_id,created_at"), expected)).isFalse();
    }

    @Test
    void emptyExpectationIsTriviallyCovered() {
        assertThat(DdlNormalizer.coversAll(Set.of(), Set.of())).isTrue();
    }
}
