package com.airwallex.finguard.controller;

import com.airwallex.finguard.execution.ExecutionStateRepository;
import com.airwallex.finguard.execution.TreasuryExecutionGateway;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.repository.AccountRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * R1: HTTP-level tests that disabled financial execution returns HTTP 503 and
 * /evaluate remains read-only. Self-contained Testcontainers PostgreSQL 16 + Flyway.
 * Default finguard.execution.enabled=false (fail-closed).
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class R1DisabledExecutionAndEvaluateReadOnlyTest {

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
        .withDatabaseName("finguard_test")
        .withUsername("finguard")
        .withPassword("finguard123");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private TreasuryExecutionGateway executionGateway;

    @Autowired
    private ExecutionStateRepository executionStateRepository;

    @AfterEach
    void cleanUp() {
        executionStateRepository.deleteAll();
        accountRepository.deleteAll();
    }

    /**
     * /evaluate must be read-only: no financial execution, no provider calls,
     * no balance changes, no execution states. Returns recommendations only.
     */
    @Test
    void evaluateIsReadOnlyAndReturnsRecommendations() {
        String accountId = "ACC_R1_EVAL_" + UUID.randomUUID();
        accountRepository.saveAndFlush(new Account(accountId, "USD", BigDecimal.valueOf(10000), "USD Account"));

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Request-ID", UUID.randomUUID().toString());
        HttpEntity<Void> requestEntity = new HttpEntity<>(headers);

        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/v1/treasury/evaluate?amount=100&accountBalance=10000",
            requestEntity,
            String.class
        );

        assertEquals(HttpStatus.OK, response.getStatusCode(),
            "evaluate failed: " + response.getBody());

        String body = response.getBody();
        assertNotNull(body);
        assertTrue(body.contains("\"executedActions\""), "Response must contain executedActions field");
        assertTrue(body.contains("[]"), "executedActions should be empty (read-only)");

        // No financial side effects: no execution states created
        assertTrue(executionStateRepository.findAll().isEmpty(),
            "/evaluate must not create execution states (no financial execution)");
    }

    /**
     * /fx/convert with disabled execution returns HTTP 503 and creates no
     * execution state or financial effects.
     */
    @Test
    void fxConvertDisabledReturns503AndCreatesNoEffects() {
        String authorizationId = UUID.randomUUID().toString();
        String accountId = "ACC_R1_DISABLED_" + UUID.randomUUID();

        accountRepository.save(new Account(accountId, "USD", BigDecimal.valueOf(10000), "USD Account"));

        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/v1/treasury/fx/convert?sourceAccountId=" + accountId
                + "&targetCurrency=EUR&amount=100&authorizationId=" + authorizationId,
            null,
            String.class
        );

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode(),
            "Disabled execution must return HTTP 503, got: " + response.getStatusCode() + " body=" + response.getBody());

        String body = response.getBody();
        assertNotNull(body);
        assertTrue(body.contains("DISABLED"), "Response must indicate DISABLED outcome");

        // No execution state created (fail-closed before Tramo A)
        assertTrue(executionStateRepository.findAll().isEmpty(),
            "Disabled execution must not create execution state");
    }

    /**
     * TreasuryExecutionGateway.callProvider with disabled execution returns
     * DISABLED, never CONFIRMED.
     */
    @Test
    void callProviderDisabledNeverReturnsConfirmed() {
        TreasuryExecutionGateway.ExecutionResult result = executionGateway.callProvider(
            UUID.randomUUID().toString(),
            BigDecimal.valueOf(100),
            "USD",
            "EUR"
        );

        assertFalse(result.success(), "Disabled callProvider must not succeed");
        assertEquals(TreasuryExecutionGateway.ExecutionOutcome.DISABLED, result.outcome(),
            "Disabled callProvider must return DISABLED, not CONFIRMED");
        assertNull(result.providerReference(), "Disabled callProvider must not return provider reference");
    }

    /**
     * /fx/convert without authorization returns 503 (DISABLED, fail-closed before
     * auth check) — never 500, never creates execution state.
     */
    @Test
    void fxConvertDeniedOrDisabledNoStateCreated() {
        String authorizationId = UUID.randomUUID().toString();
        String accountId = "ACC_R1_DENIED_" + UUID.randomUUID();

        accountRepository.save(new Account(accountId, "USD", BigDecimal.valueOf(10000), "USD Account"));

        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/v1/treasury/fx/convert?sourceAccountId=" + accountId
                + "&targetCurrency=EUR&amount=100&authorizationId=" + authorizationId,
            null,
            String.class
        );

        // Disabled execution returns 503 before authorization verification (fail-closed)
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode(),
            "Disabled execution returns 503 before authorization check, got: " + response.getStatusCode()
                + " body=" + response.getBody());

        assertTrue(executionStateRepository.findAll().isEmpty(),
            "Disabled execution must not create execution state");
    }
}
