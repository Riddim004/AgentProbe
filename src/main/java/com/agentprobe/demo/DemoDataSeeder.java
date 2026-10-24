package com.agentprobe.demo;

import com.agentprobe.config.DemoProperties;
import com.agentprobe.config.ShopProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Random;

@Component
@Profile("!test")
@ConditionalOnProperty(prefix = "agentprobe.demo", name = "enabled", havingValue = "true")
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);
    private static final String[] CITIES = {
            "Beijing", "Shanghai", "Guangzhou", "Shenzhen", "Hangzhou", "Chengdu", "Wuhan", "Xi'an"
    };

    private final JdbcTemplate jdbcTemplate;
    private final DemoProperties properties;
    private final ShopProperties shopProperties;

    public DemoDataSeeder(JdbcTemplate jdbcTemplate, DemoProperties properties, ShopProperties shopProperties) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.shopProperties = shopProperties;
    }

    @Override
    public void run(ApplicationArguments args) {
        String schema = shopProperties.database();
        createTables(schema);
        if (count(schema, "orders") > 0) {
            log.info("demo data already present in schema {}; skipping seed", schema);
            return;
        }
        long start = System.nanoTime();
        log.info("seeding demo data into schema {} ({} users, {} products, {} orders, {} order_items, {} payments)",
                schema, properties.users(), properties.products(), properties.orders(),
                properties.orderItems(), properties.payments());
        Random random = new Random(42);
        double[] productPrices = seedProducts(schema, random);
        seedUsers(schema, random);
        seedOrders(schema, random, productPrices);
        seedOrderItems(schema, random, productPrices);
        seedPayments(schema, random, productPrices);
        analyze(schema);
        log.info("demo data seeded in {} ms", (System.nanoTime() - start) / 1_000_000);
    }

    private void createTables(String schema) {
        String s = quote(schema);
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS %s.users (
                    id BIGINT NOT NULL PRIMARY KEY,
                    name VARCHAR(64) NOT NULL,
                    email VARCHAR(128) NOT NULL,
                    city VARCHAR(32) NOT NULL,
                    status TINYINT NOT NULL,
                    created_at DATETIME NOT NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """.formatted(s));
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS %s.products (
                    id BIGINT NOT NULL PRIMARY KEY,
                    name VARCHAR(128) NOT NULL,
                    category_id INT NOT NULL,
                    price DECIMAL(10,2) NOT NULL,
                    stock INT NOT NULL,
                    created_at DATETIME NOT NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """.formatted(s));
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS %s.orders (
                    id BIGINT NOT NULL PRIMARY KEY,
                    user_id BIGINT NOT NULL,
                    product_id BIGINT NOT NULL,
                    quantity INT NOT NULL,
                    amount DECIMAL(10,2) NOT NULL,
                    status TINYINT NOT NULL,
                    created_at DATETIME NOT NULL,
                    paid_at DATETIME NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """.formatted(s));
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS %s.order_items (
                    id BIGINT NOT NULL PRIMARY KEY,
                    order_id BIGINT NOT NULL,
                    product_id BIGINT NOT NULL,
                    quantity INT NOT NULL,
                    price DECIMAL(10,2) NOT NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """.formatted(s));
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS %s.payments (
                    id BIGINT NOT NULL PRIMARY KEY,
                    order_id BIGINT NOT NULL,
                    amount DECIMAL(10,2) NOT NULL,
                    method VARCHAR(16) NOT NULL,
                    status TINYINT NOT NULL,
                    created_at DATETIME NOT NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """.formatted(s));
    }

    private void seedUsers(String schema, Random random) {
        Instant now = Instant.now();
        String sql = "INSERT INTO " + quote(schema) + ".users (id, name, email, city, status, created_at) VALUES (?,?,?,?,?,?)";
        batch(sql, properties.users(), (ps, i) -> {
            ps.setLong(1, i);
            ps.setString(2, "User " + i);
            ps.setString(3, "user" + i + "@example.com");
            ps.setString(4, CITIES[random.nextInt(CITIES.length)]);
            int r = random.nextInt(100);
            ps.setInt(5, r < 5 ? 0 : r < 95 ? 1 : 2);
            ps.setTimestamp(6, daysAgo(now, random.nextInt(730)));
        }, "users");
    }

    private double[] seedProducts(String schema, Random random) {
        int total = properties.products();
        double[] prices = new double[total + 1];
        Instant now = Instant.now();
        String sql = "INSERT INTO " + quote(schema)
                + ".products (id, name, category_id, price, stock, created_at) VALUES (?,?,?,?,?,?)";
        batch(sql, total, (ps, i) -> {
            double price = 10 + random.nextInt(99000) / 100.0;
            prices[i] = price;
            ps.setLong(1, i);
            ps.setString(2, "Product " + i);
            ps.setInt(3, 1 + random.nextInt(50));
            ps.setBigDecimal(4, money(price));
            ps.setInt(5, random.nextInt(1000));
            ps.setTimestamp(6, daysAgo(now, random.nextInt(730)));
        }, "products");
        return prices;
    }

    private void seedOrders(String schema, Random random, double[] prices) {
        int total = properties.orders();
        Instant now = Instant.now();
        String sql = "INSERT INTO " + quote(schema)
                + ".orders (id, user_id, product_id, quantity, amount, status, created_at, paid_at) VALUES (?,?,?,?,?,?,?,?)";
        batch(sql, total, (ps, i) -> {
            long userId = 1 + random.nextInt(properties.users());
            long productId = 1 + random.nextInt(properties.products());
            int quantity = 1 + random.nextInt(5);
            double amount = prices[(int) productId] * quantity;
            int r = random.nextInt(100);
            int status = r < 10 ? 0 : r < 30 ? 1 : r < 50 ? 2 : r < 99 ? 3 : 4;
            Instant createdAt = now.minus(Duration.ofDays(random.nextInt(730)))
                    .minusSeconds(random.nextInt(86_400));
            ps.setLong(1, i);
            ps.setLong(2, userId);
            ps.setLong(3, productId);
            ps.setInt(4, quantity);
            ps.setBigDecimal(5, money(amount));
            ps.setInt(6, status);
            ps.setTimestamp(7, Timestamp.from(createdAt));
            if (status >= 1) {
                ps.setTimestamp(8, Timestamp.from(createdAt.plusSeconds(random.nextInt(172_800))));
            } else {
                ps.setNull(8, java.sql.Types.TIMESTAMP);
            }
        }, "orders");
    }

    private void seedOrderItems(String schema, Random random, double[] prices) {
        int total = properties.orderItems();
        String sql = "INSERT INTO " + quote(schema)
                + ".order_items (id, order_id, product_id, quantity, price) VALUES (?,?,?,?,?)";
        batch(sql, total, (ps, i) -> {
            long productId = 1 + random.nextInt(properties.products());
            ps.setLong(1, i);
            ps.setLong(2, 1 + random.nextInt(properties.orders()));
            ps.setLong(3, productId);
            ps.setInt(4, 1 + random.nextInt(5));
            ps.setBigDecimal(5, money(prices[(int) productId]));
        }, "order_items");
    }

    private void seedPayments(String schema, Random random, double[] prices) {
        int total = properties.payments();
        Instant now = Instant.now();
        String sql = "INSERT INTO " + quote(schema)
                + ".payments (id, order_id, amount, method, status, created_at) VALUES (?,?,?,?,?,?)";
        batch(sql, total, (ps, i) -> {
            long productId = 1 + random.nextInt(properties.products());
            ps.setLong(1, i);
            ps.setLong(2, i);
            ps.setBigDecimal(3, money(prices[(int) productId] * (1 + random.nextInt(5))));
            ps.setString(4, switch (random.nextInt(3)) {
                case 0 -> "alipay";
                case 1 -> "wechat";
                default -> "card";
            });
            ps.setInt(5, random.nextInt(2));
            ps.setTimestamp(6, daysAgo(now, random.nextInt(730)));
        }, "payments");
    }

    private void batch(String sql, int total, Binder binder, String label) {
        long start = System.nanoTime();
        try (Connection connection = jdbcTemplate.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int i = 1; i <= total; i++) {
                    binder.bind(statement, i);
                    statement.addBatch();
                    if (i % 5000 == 0) {
                        statement.executeBatch();
                        connection.commit();
                        if (i % 50_000 == 0) {
                            log.info("seeded {} rows of {}", i, label);
                        }
                    }
                }
                statement.executeBatch();
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to seed " + label, e);
        }
        log.info("seeded {} rows of {} in {} ms", total, label, (System.nanoTime() - start) / 1_000_000);
    }

    private long count(String schema, String table) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + quote(schema) + "." + quote(table), Long.class);
        return value == null ? 0 : value;
    }

    private void analyze(String schema) {
        for (String table : new String[]{"users", "products", "orders", "order_items", "payments"}) {
            try {
                jdbcTemplate.execute("ANALYZE TABLE " + quote(schema) + "." + quote(table));
            } catch (Exception e) {
                log.warn("ANALYZE TABLE {} failed: {}", table, e.getMessage());
            }
        }
    }

    private Timestamp daysAgo(Instant now, int days) {
        return Timestamp.valueOf(LocalDateTime.ofInstant(now.minus(Duration.ofDays(days)), ZoneOffset.UTC));
    }

    private BigDecimal money(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }

    private String quote(String identifier) {
        return "`" + identifier.replace("`", "") + "`";
    }

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement statement, int index) throws SQLException;
    }
}
