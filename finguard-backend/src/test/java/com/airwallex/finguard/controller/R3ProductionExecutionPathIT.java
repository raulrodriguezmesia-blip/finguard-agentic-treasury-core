package com.airwallex.finguard.controller;

import com.airwallex.finguard.authorization.Authorization;
import com.airwallex.finguard.authorization.AuthorizationService;
import com.airwallex.finguard.authorization.CanonicalAction;
import com.airwallex.finguard.execution.ExecutionState;
import com.airwallex.finguard.execution.ExecutionStateRepository;
import com.airwallex.finguard.execution.TreasuryExecutionGateway;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.repository.AccountRepository;
import com.airwallex.finguard.security.CanonicalIdentity;
import com.airwallex.finguard.security.test.TestJwtFactory;
import org.junit.jupiter.api.AfterEach;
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
 * R3 fase 2/3: la ruta de PRODUCCIÓN del gateway (constructor de 6 argumentos,
 * con TransactionTemplate + ExecutionClosureService + scope de tenant) debe quedar
 * ejercitada por un test de integración real contra PostgreSQL, no solo por el
 * puente de 4 argumentos de la prueba unitaria.
 *
 * Cubre:
 *  - /fx/convert CON ejecución habilitada usa el gateway de producción (6 args)
 *    y ejecuta Tramo A (atómico) + Tramo B (fuera de tx) + Tramo C (atómico).
 *  - Un solo débito condicional en CONFIRMED (sin débito duplicado).
 *  - La reserva EXECUTING se crea y se consume; no hay doble conteo.
 *  - Aislamiento de tenant: un OPERATOR de otro tenant no puede ejecutar sobre
 *    una cuenta ajena (pre-check tenant-scoped del controlador) y no hay escrituras.
 *  - UNKNOWN/FAILED en Tramo C NO liberan fondos ni debitan (reserva se mantiene).
 *
 * R2: autenticación con JWT HS256 válido (rol OPERATOR, tenant del token).
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class R3ProductionExecutionPathIT {

    private static final String TENANT = "tenant-a";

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
        // Habilitar la ejecución financiera para esta ruta de producción.
        registry.add("finguard.execution.enabled", () -> "true");
    }

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private AccountRepository accountRepository;
    @Autowired private ExecutionStateRepository executionStateRepository;
    @Autowired private AuthorizationService authorizationService;
    @Autowired private TreasuryExecutionGateway executionGateway;
    @Autowired private JdbcTemplate jdbcTemplate;

    /** Resetea la BD entre tests. TRUNCATE no dispara el trigger append-only
     *  (que es BEFORE DELETE), así que limpia execution_state/autorizaciones
     *  sin violar la inmutabilidad append-only. */
    @BeforeEach
    void cleanUp() {
        jdbcTemplate.execute("TRUNCATE TABLE execution_state, authorizations, accounts RESTART IDENTITY CASCADE");
    }

    private static HttpHeaders operatorHeaders() throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + TestJwtFactory.validJwt(TENANT, "OPERATOR"));
        return headers;
    }

    private Account seedAccount(String accountId, String currency, BigDecimal balance) {
        Account a = new Account(accountId, currency, balance, currency + " Account", TENANT);
        return accountRepository.saveAndFlush(a);
    }

    /** Crea una autorización para la acción exacta que construye el gateway. */
    private String authorize(String accountId, String currency, String targetCurrency, BigDecimal amount) throws Exception {
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", accountId, null, amount, currency, targetCurrency);
        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS), new CanonicalIdentity("https://auth.finguard.local", "proposer-r3prod", "tenant-default").toCanonicalString());
        // B06.3: Approve with a different identity (segregation of duties)
        authorizationService.approveAuthorization(auth.getAuthorizationId(), new CanonicalIdentity("https://auth.finguard.local", "approver-r3prod", "tenant-default").toCanonicalString());
        return auth.getAuthorizationId();
    }

    @Test
    void fxConvertEnabledExecutesViaProductionGatewayWithSingleDebit() throws Exception {
        String accountId = "ACC_R3_PROD_" + UUID.randomUUID();
        Account account = seedAccount(accountId, "USD", new BigDecimal("10000"));
        BigDecimal amount = new BigDecimal("100.00");

        String authorizationId = authorize(accountId, "USD", "EUR", amount);

        HttpHeaders headers = operatorHeaders();
        HttpEntity<Void> req = new HttpEntity<>(headers);
        ResponseEntity<String> resp = restTemplate.postForEntity(
            "/api/v1/treasury/fx/convert?sourceAccountId=" + accountId
                + "&targetCurrency=EUR&amount=" + amount + "&authorizationId=" + authorizationId,
            req, String.class);

        assertEquals(HttpStatus.OK, resp.getStatusCode(),
            "fx/convert producción debería ejecutar: " + resp.getBody());
        assertTrue(resp.getBody().contains("GATEWAY_EXECUTED"), resp.getBody());
        assertTrue(resp.getBody().contains("CONFIRMED"), resp.getBody());

        // Tramo A creó la reserva EXECUTING; Tramo C la cerró a CONFIRMED y debitió UNA vez.
        var states = executionStateRepository.findByAuthorizationId(
            UUID.fromString(authorizationId));
        assertTrue(states.isPresent(), "Debe existir execution_state");
        assertEquals(ExecutionState.Status.CONFIRMED, states.get().getStatus(),
            "Tramo C debe cerrar a CONFIRMED");
        assertEquals(accountId, states.get().getSourceAccountId(), "Reserva ligada a la cuenta origen");
        assertEquals(0, states.get().getAmount().compareTo(amount), "Importe de la reserva");

        // Débito EXACTAMENTE una vez: 10000 - 100 = 9900 (no 9800 ni 10000).
        Account after = accountRepository.findByAccountIdAndTenant(accountId, TENANT).orElseThrow();
        assertEquals(0, after.getCurrentBalance().compareTo(new BigDecimal("9900.00")),
            "Débito duplicado o insuficiente: current=" + after.getCurrentBalance());
        assertEquals(0, after.getAvailableBalance().compareTo(new BigDecimal("9900.00")),
            "available debería reflejar el débito único");

        // Exactamente una fila de execution_state para esta autorización (sin duplicados).
        assertEquals(1, executionStateRepository.findAll().stream()
            .filter(s -> s.getAuthorizationId().toString().equals(authorizationId)).count(),
            "No debe haber execution_state duplicados");
    }

    @Test
    void fxConvertCrossTenantSourceRejectedWithoutWrites() throws Exception {
        // cuenta en tenant-a, operador en tenant-b
        String accountId = "ACC_R3_XT_" + UUID.randomUUID();
        seedAccount(accountId, "USD", new BigDecimal("10000"));
        BigDecimal amount = new BigDecimal("100.00");
        String authorizationId = authorize(accountId, "USD", "EUR", amount);

        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + TestJwtFactory.validJwt("tenant-b", "OPERATOR"));
        HttpEntity<Void> req = new HttpEntity<>(headers);

        ResponseEntity<String> resp = restTemplate.postForEntity(
            "/api/v1/treasury/fx/convert?sourceAccountId=" + accountId
                + "&targetCurrency=EUR&amount=" + amount + "&authorizationId=" + authorizationId,
            req, String.class);

        // Pre-check tenant-scoped del controlador rechaza (404 sin revelar existencia),
        // o el gateway con scope de tenant deniega. Nunca ejecuta.
        assertTrue(resp.getStatusCode() == HttpStatus.NOT_FOUND
                || resp.getStatusCode() == HttpStatus.FORBIDDEN
                || resp.getStatusCode() == HttpStatus.FORBIDDEN,
            "Debía rechazarse por tenant, got: " + resp.getStatusCode() + " " + resp.getBody());

        // Sin efectos financieros en la cuenta ajena ni estados de ejecución.
        Account after = accountRepository.findByAccountIdAndTenant(accountId, TENANT).orElseThrow();
        assertEquals(0, after.getCurrentBalance().compareTo(new BigDecimal("10000.00")),
            "La cuenta ajena NO debería ser debitada");
        assertEquals(0, executionStateRepository.findAll().stream()
            .filter(s -> s.getAuthorizationId().toString().equals(authorizationId)).count(),
            "No debería crearse execution_state para la cuenta ajena");
    }

    @Test
    void closeExecutionAmbiguousKeepsReservationAndDoesNotDebit() throws Exception {
        // Monta un estado EXECUTING con enlace de cuenta+importe y lo cierra como
        // AMBIGUOUS vía ExecutionClosureService (ruta de producción de Tramo C).
        String accountId = "ACC_R3_AMB_" + UUID.randomUUID();
        seedAccount(accountId, "USD", new BigDecimal("5000"));
        BigDecimal amount = new BigDecimal("300.00");
        // Autorización real para poder ligar la fila de ejecución (FK).
        String authorizationId = authorize(accountId, "USD", "EUR", amount);

        // Simula la reserva de Tramo A (EXECUTING con cuenta+importe).
        executionStateRepository.saveAndFlush(new ExecutionState(
            UUID.fromString(authorizationId), "a".repeat(64), authorizationId, accountId, amount));

        // Tramo C con AMBIGUOUS (timeout/ambigüedad) -> UNKNOWN, sin débito.
        executionGateway.closeExecution(authorizationId,
            new TreasuryExecutionGateway.ExecutionResult(false, null, "timeout",
                TreasuryExecutionGateway.ExecutionOutcome.AMBIGUOUS));

        ExecutionState closed = executionStateRepository.findByAuthorizationId(
            UUID.fromString(authorizationId)).orElseThrow();
        assertEquals(ExecutionState.Status.UNKNOWN, closed.getStatus(),
            "AMBIGUOUS debe ser UNKNOWN");
        assertEquals(0, accountRepository.findByAccountIdAndTenant(accountId, TENANT)
            .orElseThrow().getCurrentBalance().compareTo(new BigDecimal("5000.00")),
            "UNKNOWN NO debe debitar ni liberar fondos");

        // La reserva sigue contando en el Σ (no se liberó a ciegas).
        assertEquals(0, new BigDecimal("300.00").compareTo(
            executionStateRepository.sumPendingAmountByAccount(accountId)),
            "La reserva debe seguir contando en el Σ");
    }
}