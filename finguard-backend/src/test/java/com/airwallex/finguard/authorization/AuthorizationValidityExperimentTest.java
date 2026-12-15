package com.airwallex.finguard.authorization;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Experimento de validez de autorización en tiempo de ejecución.
 * Cableado a persistencia real (Fase 1).
 */
@SpringBootTest
@Testcontainers
@DisplayName("Authorization Validity at Execution Time — Experiment")
class AuthorizationValidityExperimentTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("finguard_test")
            .withUsername("finguard")
            .withPassword("finguard");

    @DynamicPropertySource
    static void configureDatasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create-drop");
    }

    @Autowired
    private AuthorizationService authorizationService;

    @Test
    @DisplayName("DENY: autorización revocada antes de ejecutar → DENY + proof persistido")
    void revokedAuthorizationBeforeExecutionShouldDeny() {
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(1, ChronoUnit.HOURS)
        );
        assertThat(auth.getState()).isEqualTo(AuthorizationState.AUTHORIZED);

        authorizationService.revokeAuthorization(auth.getAuthorizationId(), "Approval revoked by risk team");

        AuthorizationProof proof = authorizationService.verify(auth.getAuthorizationId(), action);

        assertThat(proof.getDecision()).isEqualTo(AuthorizationDecision.DENY);
        assertThat(proof.getReason()).contains("revoked");
        assertThat(proof.getActionHash()).isEqualTo(action.getActionHash());
        assertThat(proof.getPolicyVersion()).isEqualTo("v1.0.0");
        assertThat(proof.getTimestamp()).isNotNull();
    }

    @Test
    @DisplayName("ALLOW: autorización vigente → ALLOW + consumida")
    void validAuthorizationAtExecutionShouldAllow() {
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(1, ChronoUnit.HOURS)
        );

        AuthorizationProof proof = authorizationService.verify(auth.getAuthorizationId(), action);

        assertThat(proof.getDecision()).isEqualTo(AuthorizationDecision.ALLOW);
        assertThat(proof.getActionHash()).isEqualTo(action.getActionHash());
    }

    @Test
    @DisplayName("DENY: action hash mismatch → DENY (referencial)")
    void actionHashMismatchShouldDeny() {
        CanonicalAction originalAction = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = authorizationService.createAuthorization(
            originalAction, "v1.0.0", Instant.now().plus(1, ChronoUnit.HOURS)
        );

        CanonicalAction tamperedAction = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("50000.00"), "USD", "EUR"
        );

        AuthorizationProof proof = authorizationService.verify(auth.getAuthorizationId(), tamperedAction);

        assertThat(proof.getDecision()).isEqualTo(AuthorizationDecision.DENY);
        assertThat(proof.getReason()).contains("hash mismatch");
    }

    @Test
    @DisplayName("DENY: autorización expirada → DENY")
    void expiredAuthorizationShouldDeny() {
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().minus(1, ChronoUnit.HOURS)
        );

        AuthorizationProof proof = authorizationService.verify(auth.getAuthorizationId(), action);

        assertThat(proof.getDecision()).isEqualTo(AuthorizationDecision.DENY);
        assertThat(proof.getReason()).contains("expired");
    }

    @Test
    @DisplayName("DENY: autorización ya consumida (uso único) → DENY")
    void consumedAuthorizationShouldDenyOnSecondUse() {
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(1, ChronoUnit.HOURS)
        );

        AuthorizationProof first = authorizationService.verify(auth.getAuthorizationId(), action);
        assertThat(first.getDecision()).isEqualTo(AuthorizationDecision.ALLOW);

        AuthorizationProof second = authorizationService.verify(auth.getAuthorizationId(), action);
        assertThat(second.getDecision()).isEqualTo(AuthorizationDecision.DENY);
        assertThat(second.getReason()).contains("already consumed");
    }
}
