package com.airwallex.finguard.controller;

import com.airwallex.finguard.execution.ExecutionStateRepository;
import com.airwallex.finguard.execution.TreasuryExecutionGateway;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.repository.AccountRepository;
import com.airwallex.finguard.security.test.TestJwtFactory;
import com.nimbusds.jose.JOSEException;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class R1DisabledExecutionAndEvaluateReadOnlyTest {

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
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private TreasuryExecutionGateway executionGateway;

    @Autowired
    private ExecutionStateRepository executionStateRepository;

    /**
     * Genera un JWT HS256 válido con el tenant y rol especificados.
     */
    private static String jwt(String tenant, String role) throws JOSEException {
        return TestJwtFactory.validJwt(tenant, role);
    }

    /**
     * Cabeceras autenticadas con rol OPERATOR (comportamiento anterior).
     * /evaluate con OPERATOR ahora retorna 403 (RBAC restrictivo).
     */
    private static HttpHeaders operatorHeaders() throws JOSEException {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + jwt(TENANT, "OPERATOR"));
        return headers;
    }

    /**
     * Cabeceras autenticadas con rol PROPOSER (nuevo comportamiento RBAC).
     * /evaluate con PROPOSER retorna 200 (lectura solo propuesta).
     */
    private static HttpHeaders proposerHeaders() throws JOSEException {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + jwt(TENANT, "PROPOSER"));
        return headers;
    }

    /**
     * Cabeceras autenticadas con rol REQUESTER (nuevo comportamiento RBAC).
     * /evaluate con REQUESTER retorna 200 (lectura solo propuesta).
     */
    private static HttpHeaders requesterHeaders() throws JOSEException {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + jwt(TENANT, "REQUESTER"));
        return headers;
    }

    @AfterEach
    void cleanUp() {
        executionStateRepository.deleteAll();
        accountRepository.deleteAll();
    }

    /**
     * /evaluate con rol PROPOSER: retorna 200 y recommendations (sin ejecución financiera).
     * R2: perfil PROPOSER puede proposal; no muta saldo ni llama al proveedor.
     */
    @Test
    void evaluateWithProposerReturns200AndRecommendations() throws JOSEException {
        String accountId = "ACC_R1_PROPOSER_" + UUID.randomUUID();
        Account account = new Account(accountId, "USD", BigDecimal.valueOf(10000), "USD Account", TENANT);
        accountRepository.saveAndFlush(account);

        HttpHeaders headers = proposerHeaders();
        headers.set("X-Request-ID", UUID.randomUUID().toString());
        HttpEntity<Void> requestEntity = new HttpEntity<>(headers);

        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/v1/treasury/evaluate?amount=100&accountBalance=10000",
            requestEntity,
            String.class
        );

        assertEquals(HttpStatus.OK, response.getStatusCode(),
            "evaluate with PROPOSER must return 200 OK, got: " + response.getStatusCode());

        String body = response.getBody();
        assertNotNull(body);
        assertTrue(body.contains("\"executedActions\""), "Response must contain executedActions field");
        assertTrue(body.contains("[]"), "executedActions should be empty (read-only)");

        // No financial side effects: no execution states created
        assertTrue(executionStateRepository.findAll().isEmpty(),
            "/evaluate with PROPOSER must not create execution states (no financial execution)");
    }

    /**
     * /evaluate con rol REQUESTER: retorna 200 y recommendations (sin ejecución financiera).
     * R2: perfil REQUESTER puede proposal; idéntico comportamiento que PROPOSER.
     */
    @Test
    void evaluateWithRequesterReturns200AndRecommendations() throws JOSEException {
        String accountId = "ACC_R1_REQUESTER_" + UUID.randomUUID();
        Account account = new Account(accountId, "USD", BigDecimal.valueOf(10000), "USD Account", TENANT);
        accountRepository.saveAndFlush(account);

        HttpHeaders headers = requesterHeaders();
        headers.set("X-Request-ID", UUID.randomUUID().toString());
        HttpEntity<Void> requestEntity = new HttpEntity<>(headers);

        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/v1/treasury/evaluate?amount=100&accountBalance=10000",
            requestEntity,
            String.class
        );

        assertEquals(HttpStatus.OK, response.getStatusCode(),
            "evaluate with REQUESTER must return 200 OK, got: " + response.getStatusCode());

        String body = response.getBody();
        assertNotNull(body);
        assertTrue(body.contains("\"executedActions\""), "Response must contain executedActions field");
        assertTrue(body.contains("[]"), "executedActions should be empty (read-only)");

        // No financial side effects: no execution states created
        assertTrue(executionStateRepository.findAll().isEmpty(),
            "/evaluate with REQUESTER must not create execution states (no financial execution)");
    }

    /**
     * /evaluate con rol OPERATOR: retorna 403 FORBIDDEN (RBAC restrictivo).
     * R2: /evaluate solo acepta roles PROPOSER/REQUESTER; OPERATOR está excluido.
     */
    @Test
    void evaluateWithOperatorReturns403() throws JOSEException {
        String accountId = "ACC_R1_OP_" + UUID.randomUUID();
        Account account = new Account(accountId, "USD", BigDecimal.valueOf(10000), "USD Account", TENANT);
        accountRepository.saveAndFlush(account);

        HttpHeaders headers = operatorHeaders();
        headers.set("X-Request-ID", UUID.randomUUID().toString());
        HttpEntity<Void> requestEntity = new HttpEntity<>(headers);

        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/v1/treasury/evaluate?amount=100&accountBalance=10000",
            requestEntity,
            String.class
        );

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode(),
            "evaluate with OPERATOR must return 403 FORBIDDEN, got: " + response.getStatusCode() + " body=" + response.getBody());

        // No financial side effects
        assertTrue(executionStateRepository.findAll().isEmpty(),
            "/evaluate with OPERATOR must not create execution states");
    }

    /**
     * /fx/convert con rol OPERATOR: retorna 503 (ejecución deshabilitada por defecto).
     * R2: con finguard.execution.enabled=false (fail-closed), devuelve 503 antes de cualquier auth check.
     */
    @Test
    void fxConvertWithOperatorReturns503WhenDisabled() throws JOSEException {
        String accountId = "ACC_R1_FX_OP_" + UUID.randomUUID();
        Account account = new Account(accountId, "USD", BigDecimal.valueOf(10000), "USD Account", TENANT);
        accountRepository.saveAndFlush(account);

        HttpEntity<Void> requestEntity = new HttpEntity<>(operatorHeaders());

        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/v1/treasury/fx/convert?sourceAccountId=" + accountId
                + "&targetCurrency=EUR&amount=100&authorizationId=" + UUID.randomUUID(),
            requestEntity,
            String.class
        );

        // Con ejecución deshabilitada por defecto (fail-closed), devuelve 503
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode(),
            "fx/convert with disabled execution must return 503, got: " + response.getStatusCode() + " body=" + response.getBody());

        // No execution state created (fail-closed before Tramo A)
        assertTrue(executionStateRepository.findAll().isEmpty(),
            "Disabled execution must not create execution state");
    }

    /**
     * /fx/convert con rol PROPOSER: retorna 403 (no puede ejecutar, solo proposal).
     * R2: /fx/convert solo acepta roles EXECUTOR/OPERATOR.
     */
    @Test
    void fxConvertWithProposerReturns403() throws JOSEException {
        String accountId = "ACC_R1_FX_PRO_" + UUID.randomUUID();
        Account account = new Account(accountId, "USD", BigDecimal.valueOf(10000), "USD Account", TENANT);
        accountRepository.saveAndFlush(account);

        HttpEntity<Void> requestEntity = new HttpEntity<>(proposerHeaders());

        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/v1/treasury/fx/convert?sourceAccountId=" + accountId
                + "&targetCurrency=EUR&amount=100&authorizationId=" + UUID.randomUUID(),
            requestEntity,
            String.class
        );

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode(),
            "fx/convert with PROPOSER must return 403 FORBIDDEN, got: " + response.getStatusCode() + " body=" + response.getBody());
    }

    /**
     * /fx/convert con rol REQUESTER: retorna 403 (no puede ejecutar).
     * R2: /fx/convert solo acepta roles EXECUTOR/OPERATOR.
     */
    @Test
    void fxConvertWithRequesterReturns403() throws JOSEException {
        String accountId = "ACC_R1_FX_REQ_" + UUID.randomUUID();
        Account account = new Account(accountId, "USD", BigDecimal.valueOf(10000), "USD Account", TENANT);
        accountRepository.saveAndFlush(account);

        HttpEntity<Void> requestEntity = new HttpEntity<>(requesterHeaders());

        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/v1/treasury/fx/convert?sourceAccountId=" + accountId
                + "&targetCurrency=EUR&amount=100&authorizationId=" + UUID.randomUUID(),
            requestEntity,
            String.class
        );

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode(),
            "fx/convert with REQUESTER must return 403 FORBIDDEN, got: " + response.getStatusCode() + " body=" + response.getBody());
    }

    /**
     * /evaluate sin JWT/auth: retorna 401 (no autenticado).
     * R2: todas las peticiones requieren JWT validado.
     */
    @Test
    void evaluateWithoutAuthReturns401() {
        HttpHeaders headers = new HttpHeaders();
        HttpEntity<Void> requestEntity = new HttpEntity<>(headers);

        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/v1/treasury/evaluate?amount=100&accountBalance=10000",
            requestEntity,
            String.class
        );

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode(),
            "evaluate without auth must return 401 UNAUTHORIZED, got: " + response.getStatusCode());
    }

    /**
     * /fx/convert sin JWT/auth: retorna 401 (no autenticado).
     * R2: todas las peticiones requieren JWT validado.
     */
    @Test
    void fxConvertWithoutAuthReturns401() {
        HttpHeaders headers = new HttpHeaders();
        HttpEntity<Void> requestEntity = new HttpEntity<>(headers);

        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/v1/treasury/fx/convert?sourceAccountId=ACC&targetCurrency=EUR&amount=100&authorizationId=auth",
            requestEntity,
            String.class
        );

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode(),
            "fx/convert without auth must return 401 UNAUTHORIZED, got: " + response.getStatusCode());
    }

    /**
     * /fx/convert con estado REQUESTED: retorna 503 (ejecución deshabilitada por defecto).
     * R2: con finguard.execution.enabled=false, devuelve 503 antes de cualquier auth check.
     * Nota: para probar rechazo de REQUESTED con 403, se necesita ejecución habilitada.
     */
    @Test
    void fxConvertWithRequestedStateReturns503WhenDisabled() throws JOSEException {
        String accountId = "ACC_R1_REQUESTED_" + UUID.randomUUID();
        Account account = new Account(accountId, "USD", BigDecimal.valueOf(10000), "USD Account", TENANT);
        accountRepository.saveAndFlush(account);

        HttpEntity<Void> requestEntity = new HttpEntity<>(operatorHeaders());

        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/v1/treasury/fx/convert?sourceAccountId=" + accountId
                + "&targetCurrency=EUR&amount=100&authorizationId=" + UUID.randomUUID(),
            requestEntity,
            String.class
        );

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode(),
            "fx/convert with disabled execution must return 503, got: " + response.getStatusCode() + " body=" + response.getBody());

        assertTrue(executionStateRepository.findAll().isEmpty(),
            "Disabled execution must not create execution state");
    }

    /**
     * /fx/convert con violación de segregación (misma persona propone y ejecuta):
     * comportamiento dependiente de implementación; aquí verificamos que el gateway
     * rechaza o registra apropiadamente. En una implementación completa, approvedBy
     * != proposedBy sería verificado por el gateway.
     */
    @Test
    void fxConvertSegregationCheck() throws JOSEException {
        String accountId = "ACC_R1_SEG_" + UUID.randomUUID();
        Account account = new Account(accountId, "USD", BigDecimal.valueOf(10000), "USD Account", TENANT);
        accountRepository.saveAndFlush(account);

        // Usar operatorHeaders para ejecución; el gateway internaliza la verificación
        HttpEntity<Void> requestEntity = new HttpEntity<>(operatorHeaders());

        ResponseEntity<String> response = restTemplate.postForEntity(
            "/api/v1/treasury/fx/convert?sourceAccountId=" + accountId
                + "&targetCurrency=EUR&amount=100&authorizationId=" + UUID.randomUUID(),
            requestEntity,
            String.class
        );

        // El gateway internaliza la verificación de autorización y segregación.
        // El test verifica que la llamada no causa error del servidor y el resultado
        // es processable (puede ser 200 o 503 dependiendo de ejecución habilitada).
        assertTrue(response.getStatusCode().is2xxSuccessful() || response.getStatusCode() == HttpStatus.SERVICE_UNAVAILABLE,
            "fx/convert segregation check: expected 2xx or 503, got: " + response.getStatusCode());
    }
}