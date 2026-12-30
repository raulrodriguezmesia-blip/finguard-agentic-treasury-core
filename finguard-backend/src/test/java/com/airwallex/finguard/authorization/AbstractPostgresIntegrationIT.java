package com.airwallex.finguard.authorization;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Shared PostgreSQL container for all @IT classes extending this base.
 *
 * Design: one container per JVM, started once in a static initializer and never
 * stopped per class. Its lifetime matches the single cached Spring
 * ApplicationContext shared across these tests (identical cache key: same
 * {@code @SpringBootTest} + same {@code @DynamicPropertySource} declaring
 * class). Previous per-class {@code @Container} lifecycle stopped the container
 * after each class while the cached context kept pointing at the stopped
 * container's port, causing every later class to fail with
 * "Connection refused".
 *
 * Ryuk (enabled by default) reaps this container when the JVM exits. No
 * hardcoded ports; no Hikari timeout changes.
 */
public abstract class AbstractPostgresIntegrationIT {

    public static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("finguard_test")
            .withUsername("finguard")
            .withPassword("finguard123");

    static {
        postgres.start();
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }
}