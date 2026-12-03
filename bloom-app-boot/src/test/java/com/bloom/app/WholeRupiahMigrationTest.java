package com.bloom.app;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WholeRupiahMigrationTest {
    private static final String EXTERNAL_DATABASE_URL = System.getProperty("bloom.test.database.url");
    private static PostgreSQLContainer<?> postgres;

    @BeforeAll
    static void startPostgresWhenRequired() {
        if (EXTERNAL_DATABASE_URL == null) {
            postgres = new PostgreSQLContainer<>("postgres:15-alpine");
            postgres.start();
        }
    }

    @AfterAll
    static void stopPostgres() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Test
    void upgradesWholeValuesAndPreservesFractionalStock() throws SQLException {
        String schema = migrateToV23();
        try (var connection = connect(schema); var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE items SET price = 999999999999999.0000, stock_store = 0.5000 WHERE id = 1");
            statement.executeUpdate("""
                INSERT INTO cash_sessions (opened_by_id, opening_cash, expected_closing_cash, status, opened_at, version)
                VALUES (1, 12500.0000, 12500.0000, 'OPEN', CURRENT_TIMESTAMP, 0)
                """);

            assertThat(flyway(schema, "24").migrate().migrationsExecuted).isEqualTo(1);

            try (var row = statement.executeQuery("SELECT price, stock_store FROM items WHERE id = 1")) {
                assertThat(row.next()).isTrue();
                assertThat(row.getBigDecimal("price")).isEqualTo(new BigDecimal("999999999999999"));
                assertThat(row.getBigDecimal("stock_store")).isEqualTo(new BigDecimal("0.5000"));
            }
            try (var row = statement.executeQuery("SELECT opening_cash, expected_closing_cash FROM cash_sessions")) {
                assertThat(row.next()).isTrue();
                assertThat(row.getBigDecimal("opening_cash")).isEqualTo(new BigDecimal("12500"));
                assertThat(row.getBigDecimal("expected_closing_cash")).isEqualTo(new BigDecimal("12500"));
            }
        }
    }

    @Test
    void reportsEveryFractionalColumnAndLeavesStoredDataIntact() throws SQLException {
        String schema = migrateToV23();
        try (var connection = connect(schema); var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE items SET price = 12500.0100 WHERE id = 1");
            statement.executeUpdate("""
                INSERT INTO cash_sessions (opened_by_id, opening_cash, expected_closing_cash, status, opened_at, version)
                VALUES (1, 12500.0100, 12500.0100, 'OPEN', CURRENT_TIMESTAMP, 0)
                """);

            Flyway upgrade = flyway(schema, "24");
            assertThatThrownBy(upgrade::migrate).isInstanceOf(FlywayException.class)
                .hasStackTraceContaining("items.price (1 rows)")
                .hasStackTraceContaining("cash_sessions.opening_cash (1 rows)")
                .hasStackTraceContaining("cash_sessions.expected_closing_cash (1 rows)");
            assertThat(upgrade.info().current().getVersion().getVersion()).isEqualTo("23");
            try (var row = statement.executeQuery("SELECT price FROM items WHERE id = 1")) {
                assertThat(row.next()).isTrue();
                assertThat(row.getBigDecimal("price")).isEqualTo(new BigDecimal("12500.0100"));
            }
        }
    }

    private static String migrateToV23() {
        String schema = "test_rupiah_" + UUID.randomUUID().toString().replace("-", "");
        flyway(schema, "23").migrate();
        return schema;
    }

    private static Flyway flyway(String schema, String targetVersion) {
        return Flyway.configure()
            .dataSource(url(), username(), password())
            .defaultSchema(schema)
            .locations("classpath:migration")
            .target(targetVersion)
            .load();
    }

    private static Connection connect(String schema) throws SQLException {
        Connection connection = DriverManager.getConnection(url(), username(), password());
        connection.setSchema(schema);
        return connection;
    }

    private static String url() {
        return postgres == null ? EXTERNAL_DATABASE_URL : postgres.getJdbcUrl();
    }

    private static String username() {
        return postgres == null ? System.getProperty("bloom.test.database.username", "postgres") : postgres.getUsername();
    }

    private static String password() {
        return postgres == null ? System.getProperty("bloom.test.database.password", "postgres") : postgres.getPassword();
    }
}
