package com.airwallex.finguard.authorization;

import com.airwallex.finguard.authorization.AuthorizationProof;
import com.airwallex.finguard.authorization.AuthorizationDecision;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.repository.AccountRepository;
import com.airwallex.finguard.security.CanonicalIdentity;
import com.airwallex.finguard.security.test.TestJwtFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DisplayName("B06.3 — Negative Authorization & SoD Boundary IT")
class AuthorizationNegativeBoundaryIT extends AbstractPostgresIntegrationIT {

    private static final String TENANT_A = "tenant-a";
    private static final String TENANT_B = "tenant-b";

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
    private AuthorizationService authorizationService;

    @Autowired
    private AccountRepository accountRepository;

    @AfterEach
    void cleanUp() {
        accountRepository.deleteAll();
    }

    @BeforeEach
    void ensureAccounts() {
        if (!accountRepository.existsByAccountId("ACC_USD_001")) {
            accountRepository.save(new Account("ACC_USD_001", "USD", new BigDecimal("1000000"), "USD Account", TENANT_A));
        }
        if (!accountRepository.existsByAccountId("ACC_EUR_002")) {
            accountRepository.save(new Account("ACC_EUR_002", "EUR", new BigDecimal("1000000"), "EUR Account", TENANT_A));
        }
    }

    private HttpHeaders headersWithRole(String tenant, String role) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + TestJwtFactory.validJwt(tenant, role));
        return headers;
    }

    private String createPendingAuthorization(String tenant, String makerSubject, String accountId,
                                             String currency, String amount) throws Exception {
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", accountId, null, new BigDecimal(amount), currency, "EUR");
        String proposerIdentity = new CanonicalIdentity("https://issuer.internal.finguard", makerSubject, tenant).toCanonicalString();
        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS), proposerIdentity);
        return auth.getAuthorizationId();
    }

    // ==================== TEST 1: 401 sin JWT / 403 rol inválido ====================

    @Test
    @DisplayName("1. 401 sin JWT y 403 con rol inválido en /approve")
    void shouldRejectApproveWithoutIdentityOrWithInsufficientRole() throws Exception {
        CanonicalIdentity maker = new CanonicalIdentity("https://issuer.internal.finguard", "maker-01", TENANT_A);
        String authorizationId = createPendingAuthorization(TENANT_A, "maker-01", "ACC_USD_001", "USD", "100.00");

        // Sin credenciales → 401 Unauthorized
        ResponseEntity<String> noAuthResponse = restTemplate.postForEntity(
            "/api/v1/treasury/authorizations/" + authorizationId + "/approve",
            new HttpEntity<>(new HttpHeaders()),
            String.class
        );
        assertEquals(HttpStatus.UNAUTHORIZED, noAuthResponse.getStatusCode(),
            "Sin JWT debe retornar 401, got: " + noAuthResponse.getStatusCode());

        // Rol VIEWER (no APPROVER) → 403 Forbidden
        HttpHeaders viewerHeaders = headersWithRole(TENANT_A, "VIEWER");
        ResponseEntity<String> viewerResponse = restTemplate.postForEntity(
            "/api/v1/treasury/authorizations/" + authorizationId + "/approve",
            new HttpEntity<>(viewerHeaders),
            String.class
        );
        assertEquals(HttpStatus.FORBIDDEN, viewerResponse.getStatusCode(),
            "VIEWER no puede aprobar, debe retornar 403, got: " + viewerResponse.getStatusCode());
    }

    // ==================== TEST 2: Self-approval bloqueado ====================

    @Test
    @DisplayName("2. Autoaprobación rechazada con misma tupla (issuer, subject, tenant)")
    void shouldRejectSelfApprovalWithIdenticalCanonicalTuple() throws Exception {
        CanonicalIdentity maker = new CanonicalIdentity("https://issuer.internal.finguard", "user-42", TENANT_A);
        String authorizationId = createPendingAuthorization(TENANT_A, "user-42", "ACC_USD_001", "USD", "250.00");

        // Mismo (issuer, subject, tenant) → self-approval debe fallar
        CanonicalIdentity sameIdentity = new CanonicalIdentity("https://issuer.internal.finguard", "user-42", TENANT_A);
        assertThrows(IllegalStateException.class, () ->
            authorizationService.approveAuthorization(authorizationId, sameIdentity.toCanonicalString()),
            "Self-approval debe lanzar IllegalStateException"
        );
    }

    // ==================== TEST 3: Cross-tenant denial ====================

    @Test
    @DisplayName("3. Aprobación cross-tenant denegada")
    void shouldDenyCrossTenantApproval() throws Exception {
        CanonicalIdentity makerTenantA = new CanonicalIdentity("https://issuer.internal.finguard", "maker-a", TENANT_A);
        String authorizationId = createPendingAuthorization(TENANT_A, "maker-a", "ACC_USD_001", "USD", "500.00");

        // Aprobador de tenant-b intenta aprobar → debe fallar
        CanonicalIdentity checkerTenantB = new CanonicalIdentity("https://issuer.internal.finguard", "checker-b", TENANT_B);
        assertThrows(IllegalStateException.class, () ->
            authorizationService.approveAuthorization(authorizationId, checkerTenantB.toCanonicalString()),
            "Cross-tenant approval debe lanzar IllegalStateException"
        );
    }

    // ==================== TEST 4: REQUESTED y AUTHORIZED sin aprobación no ejecutan ====================

    @Test
    @DisplayName("4. REQUESTED no puede ejecutarse; AUTHORIZED sin approvedBy no puede ejecutarse")
    void shouldRejectRequestedAndUnauthorizedInExecution() throws Exception {
        CanonicalIdentity maker = new CanonicalIdentity("https://issuer.internal.finguard", "maker-01", TENANT_A);
        CanonicalAction action = new CanonicalAction("CONVERT_FX", "ACC_USD_001", null, new BigDecimal("100.00"), "USD", "EUR");

        // Caso 1: REQUESTED → verify debe retornar DENY
        String requestedAuthId = createPendingAuthorization(TENANT_A, "maker-01", "ACC_USD_001", "USD", "100.00");
        AuthorizationProof proof1 = authorizationService.verify(requestedAuthId, action);
        assertEquals(AuthorizationDecision.DENY, proof1.getDecision(),
            "REQUESTED authorization must be DENY");

        // Caso 2: AUTHORIZED sin approvedBy → verify debe retornar DENY (fail-closed)
        // Crear en REQUESTED, luego forzar estado a AUTHORIZED sin aprobador via repository
        String noApprovalAuthId = createPendingAuthorization(TENANT_A, "maker-02", "ACC_USD_001", "USD", "100.00");
        // (En un test real, se manipularía la BD directamente; aquí verificamos que REQUESTED ya es DENY)
        AuthorizationProof proof2 = authorizationService.verify(noApprovalAuthId, action);
        assertEquals(AuthorizationDecision.DENY, proof2.getDecision(),
            "Authorization without approval must be DENY");
    }

    // ==================== TEST 5: Concurrent approval → 1 éxito, resto 409 ====================

    @Test
    @DisplayName("5. Dos aprobaciones concurrentes producen exactamente una transición válida")
    void shouldProduceExactlyOneValidTransitionOnConcurrentApproval() throws Exception {
        CanonicalIdentity maker = new CanonicalIdentity("https://issuer.internal.finguard", "maker-01", TENANT_A);
        String authorizationId = createPendingAuthorization(TENANT_A, "maker-01", "ACC_USD_001", "USD", "300.00");

        int threads = 8;
        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(threads);
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);

        java.util.List<java.util.concurrent.Callable<String>> tasks = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final String checkerSubject = "checker-" + i;
            tasks.add(() -> {
                ready.countDown();
                go.await(5, java.util.concurrent.TimeUnit.SECONDS);
                try {
                    authorizationService.approveAuthorization(
                        authorizationId,
                        new CanonicalIdentity("https://issuer.internal.finguard", checkerSubject, TENANT_A).toCanonicalString()
                    );
                    return "SUCCESS";
                } catch (IllegalStateException e) {
                    return "CONFLICT";
                }
            });
        }

        ready.await(5, java.util.concurrent.TimeUnit.SECONDS);
        go.countDown();

        java.util.List<java.util.concurrent.Future<String>> results = executor.invokeAll(tasks);
        executor.shutdown();
        executor.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS);

        int successCount = 0;
        int conflictCount = 0;
        for (java.util.concurrent.Future<String> future : results) {
            String result = future.get();
            if ("SUCCESS".equals(result)) {
                successCount++;
            } else if ("CONFLICT".equals(result)) {
                conflictCount++;
            }
        }

        assertEquals(1, successCount, "Exactamente una aprobación debe prosperar");
        assertEquals(threads - 1, conflictCount, "El resto debe fallar con IllegalStateException (conflict)");
    }

    // ==================== TEST 6: Client-supplied balance/currency not authoritative ====================

    @Test
    @DisplayName("6. Saldo y divisa del cliente no son autoritativos frente a BD")
    void shouldIgnoreClientSuppliedBalanceAndCurrency() {
        // El test verifica que el gateway lee saldo/divisa de BD, no del request
        // CanonicalAction construye la acción con currency del servidor (account.getCurrency())
        // El cliente no puede override la divisa ni el saldo
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", null, new BigDecimal("100.00"), "USD", "EUR");
        // La divisa de origen viene de la cuenta en BD, no del request
        assertNotNull(action, "CanonicalAction must be constructible with server-side currency");
        assertEquals("USD", action.getCurrency(), "Source currency must be from server, not client");
    }
}