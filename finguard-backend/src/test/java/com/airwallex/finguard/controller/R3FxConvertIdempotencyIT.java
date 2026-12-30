package com.airwallex.finguard.controller;

import com.airwallex.finguard.authorization.Authorization;
import com.airwallex.finguard.authorization.AuthorizationService;
import com.airwallex.finguard.authorization.CanonicalAction;
import com.airwallex.finguard.execution.ExecutionState;
import com.airwallex.finguard.execution.ExecutionStateRepository;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.repository.AccountRepository;
import com.airwallex.finguard.security.CanonicalIdentity;
import com.airwallex.finguard.security.test.TestJwtFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T9 — Idempotencia de /fx/convert (ADR-005/B04).
 *
 * Cubre:
 *  - Mismo X-Request-ID + mismo payload (2ª vez) -> REPLAY, sin nuevo débito
 *    (la cuenta no se debita dos veces) y se devuelve la respuesta cacheado.
 *  - Misma clave + payload distinto -> 409 CONFLICT, sin efecto nuevo.
 *
 * Usa la ruta de producción (gateway 6-arg, ejecución habilitada) y el tenant
 * del JWT. La cuenta y la autorización se crean por tenant.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class R3FxConvertIdempotencyIT {

    private static final String TENANT = "tenant-fxidem";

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
        registry.add("finguard.execution.enabled", () -> "true");
    }

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private AccountRepository accountRepository;
    @Autowired private ExecutionStateRepository executionStateRepository;
    @Autowired private AuthorizationService authorizationService;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void clean() {
        jdbcTemplate.execute("TRUNCATE TABLE execution_state, authorizations, accounts RESTART IDENTITY CASCADE");
    }

    private HttpHeaders operatorHeaders() throws Exception {
        HttpHeaders h = new HttpHeaders();
        h.set("Authorization", "Bearer " + TestJwtFactory.validJwt(TENANT, "OPERATOR"));
        return h;
    }

    private String seedAndAuthorize(String accountId, String amount) {
        accountRepository.save(new Account(accountId, "USD", new BigDecimal("100000.00"), "USD Account", TENANT));
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", accountId, null, new BigDecimal(amount), "USD", "EUR");
        String proposerIdentity = new CanonicalIdentity("https://auth.finguard.local", "proposer-r3fx", "tenant-default").toCanonicalString();
        String approverIdentity = new CanonicalIdentity("https://auth.finguard.local", "approver-r3fx", "tenant-default").toCanonicalString();
        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS), proposerIdentity);
        // B06.3: Approve with a different identity (segregation of duties)
        authorizationService.approveAuthorization(auth.getAuthorizationId(), approverIdentity);
        return auth.getAuthorizationId();
    }

    private ResponseEntity<String> convert(String accountId, String amount, String authId, String requestId) throws Exception {
        HttpHeaders headers = operatorHeaders();
        headers.set("X-Request-ID", requestId);
        String url = "/api/v1/treasury/fx/convert?sourceAccountId=" + accountId
            + "&targetCurrency=EUR&amount=" + amount + "&authorizationId=" + authId;
        return restTemplate.postForEntity(url, new HttpEntity<>(headers), String.class);
    }

    private BigDecimal balance(String accountId) {
        return accountRepository.findByAccountIdAndTenant(accountId, TENANT)
            .orElseThrow().getCurrentBalance();
    }

    @Test
    void t9_sameRequestId_replaysWithoutSecondDebit() throws Exception {
        String accountId = "ACC_FXIDEM_" + UUID.randomUUID();
        String authId = seedAndAuthorize(accountId, "100.00");
        BigDecimal before = balance(accountId);

        // 1ª ejecución
        ResponseEntity<String> r1 = convert(accountId, "100.00", authId, "fx-idem-001");
        assertEquals(HttpStatus.OK, r1.getStatusCode(), r1.getBody());
        assertTrue(r1.getBody().contains("GATEWAY_EXECUTED"), r1.getBody());
        BigDecimal after1 = balance(accountId);
        assertEquals(0, after1.compareTo(before.subtract(new BigDecimal("100.00"))),
            "primer ejecución debe debitar 100: " + after1);

        // 2ª llamada con el MISMO X-Request-ID y mismo payload -> REPLAY, sin débito
        ResponseEntity<String> r2 = convert(accountId, "100.00", authId, "fx-idem-001");
        assertEquals(HttpStatus.OK, r2.getStatusCode(), r2.getBody());
        assertTrue(r2.getBody().contains("REPLAY"), "se esperaba REPLAY: " + r2.getBody());

        BigDecimal after2 = balance(accountId);
        assertEquals(0, after2.compareTo(after1), "REPLAY NO debe debitar de nuevo: " + after2);

        // Solo un execution_state CONFIRMED para esa autorización
        long confirmed = executionStateRepository.findAll().stream()
            .filter(s -> s.getAuthorizationId().toString().equals(authId))
            .filter(s -> s.getStatus() == ExecutionState.Status.CONFIRMED)
            .count();
        assertEquals(1, confirmed, "debe haber exactamente 1 CONFIRMED");
    }

    @Test
    void t9_sameKeyDifferentPayload_isConflict() throws Exception {
        String accountId = "ACC_FXIDEM2_" + UUID.randomUUID();
        String authId = seedAndAuthorize(accountId, "100.00");

        ResponseEntity<String> r1 = convert(accountId, "100.00", authId, "fx-idem-002");
        assertEquals(HttpStatus.OK, r1.getStatusCode(), r1.getBody());

        // Misma clave, payload distinto (otro importe) -> 409 CONFLICT
        ResponseEntity<String> r2 = convert(accountId, "200.00", authId, "fx-idem-002");
        assertEquals(HttpStatus.CONFLICT, r2.getStatusCode(),
            "se esperaba 409 CONFLICT: " + r2.getBody());
        assertTrue(r2.getBody().contains("CONFLICT") || r2.getBody().contains("different payload"),
            "mensaje de conflicto: " + r2.getBody());

        // Sin nuevo débito por el intento conflictivo
        BigDecimal after = balance(accountId);
        assertEquals(0, after.compareTo(new BigDecimal("99900.00")),
            "el conflicto NO debe debitar: " + after);
    }
}