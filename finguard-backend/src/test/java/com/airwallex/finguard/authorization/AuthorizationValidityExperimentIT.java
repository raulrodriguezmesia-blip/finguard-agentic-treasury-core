package com.airwallex.finguard.authorization;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Experimento de validez de autorizaciÃƒÂ³n en tiempo de ejecuciÃƒÂ³n.
 * Cableado a persistencia real (Fase 1).
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("Authorization Validity at Execution Time â€” Experiment")
class AuthorizationValidityExperimentIT extends AbstractPostgresIntegrationIT {

    @Autowired
    private AuthorizationService authorizationService;

    @Autowired
    private AuthorizationRepository authorizationRepository;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Autowired
    private com.airwallex.finguard.repository.AccountRepository accountRepository;

    @org.junit.jupiter.api.BeforeEach
    void ensureAccountsSeeded() {
        if (!accountRepository.existsByAccountId("ACC_USD_001")) {
            accountRepository.save(new com.airwallex.finguard.model.Account(
                "ACC_USD_001", "USD", new BigDecimal("1000000"), "USD Account"
            ));
        }
        if (!accountRepository.existsByAccountId("ACC_EUR_002")) {
            accountRepository.save(new com.airwallex.finguard.model.Account(
                "ACC_EUR_002", "EUR", new BigDecimal("1000000"), "EUR Account"
            ));
        }
    }

    @Test
    @DisplayName("DENY: autorizaciÃƒÂ³n revocada antes de ejecutar Ã¢â€ â€™ DENY + proof persistido")
    void revokedAuthorizationBeforeExecutionShouldDeny() {
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(1, ChronoUnit.HOURS), "aHR0cHM6Ly9hdXRoLmZpbmd1YXJkLmxvY2Fs.bWFrZXItZXhwZXJpbWVudA.ZGVmYXVsdA"
        );
        assertThat(auth.getState()).isEqualTo(AuthorizationState.REQUESTED);

        // B06.3: Approve with a different identity (segregation of duties)
        auth = authorizationService.approveAuthorization(auth.getAuthorizationId(), "aHR0cHM6Ly9hdXRoLmZpbmd1YXJkLmxvY2Fs.Y2hlY2tlci1leHBlcmltZW50.ZGVmYXVsdA");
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
    @DisplayName("ALLOW: autorizaciÃƒÂ³n vigente Ã¢â€ â€™ ALLOW + consumida")
    void validAuthorizationAtExecutionShouldAllow() {
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(1, ChronoUnit.HOURS), "aHR0cHM6Ly9hdXRoLmZpbmd1YXJkLmxvY2Fs.bWFrZXItZXhwZXJpbWVudA.ZGVmYXVsdA"
        );
        assertThat(auth.getState()).isEqualTo(AuthorizationState.REQUESTED);

        // B06.3: Approve with a different identity
        auth = authorizationService.approveAuthorization(auth.getAuthorizationId(), "aHR0cHM6Ly9hdXRoLmZpbmd1YXJkLmxvY2Fs.Y2hlY2tlci1leHBlcmltZW50.ZGVmYXVsdA");
        assertThat(auth.getState()).isEqualTo(AuthorizationState.AUTHORIZED);

        AuthorizationProof proof = authorizationService.verify(auth.getAuthorizationId(), action);

        assertThat(proof.getDecision()).isEqualTo(AuthorizationDecision.ALLOW);
        assertThat(proof.getActionHash()).isEqualTo(action.getActionHash());
    }

    @Test
    @DisplayName("DENY: action hash mismatch Ã¢â€ â€™ DENY (referencial)")
    void actionHashMismatchShouldDeny() {
        CanonicalAction originalAction = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = authorizationService.createAuthorization(
            originalAction, "v1.0.0", Instant.now().plus(1, ChronoUnit.HOURS), "aHR0cHM6Ly9hdXRoLmZpbmd1YXJkLmxvY2Fs.bWFrZXItZXhwZXJpbWVudA.ZGVmYXVsdA"
        );
        assertThat(auth.getState()).isEqualTo(AuthorizationState.REQUESTED);

        // B06.3: Approve with a different identity
        auth = authorizationService.approveAuthorization(auth.getAuthorizationId(), "aHR0cHM6Ly9hdXRoLmZpbmd1YXJkLmxvY2Fs.Y2hlY2tlci1leHBlcmltZW50.ZGVmYXVsdA");
        assertThat(auth.getState()).isEqualTo(AuthorizationState.AUTHORIZED);

        CanonicalAction tamperedAction = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("50000.00"), "USD", "EUR"
        );

        AuthorizationProof proof = authorizationService.verify(auth.getAuthorizationId(), tamperedAction);

        assertThat(proof.getDecision()).isEqualTo(AuthorizationDecision.DENY);
        assertThat(proof.getReason()).contains("hash mismatch");
    }

    @Test
    @DisplayName("DENY: autorizaciÃƒÂ³n expirada Ã¢â€ â€™ DENY")
    void expiredAuthorizationShouldDeny() {
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(1, ChronoUnit.HOURS), "aHR0cHM6Ly9hdXRoLmZpbmd1YXJkLmxvY2Fs.bWFrZXItZXhwZXJpbWVudA.ZGVmYXVsdA"
        );
        assertThat(auth.getState()).isEqualTo(AuthorizationState.REQUESTED);

        // B06.3: Approve with a different identity
        auth = authorizationService.approveAuthorization(auth.getAuthorizationId(), "aHR0cHM6Ly9hdXRoLmZpbmd1YXJkLmxvY2Fs.Y2hlY2tlci1leHBlcmltZW50.ZGVmYXVsdA");
        assertThat(auth.getState()).isEqualTo(AuthorizationState.AUTHORIZED);

        // Vencer expires_at en la base de datos
        java.util.UUID authId = java.util.UUID.fromString(auth.getAuthorizationId());
        int rows = jdbcTemplate.update(
            "UPDATE authorizations SET expires_at = now() - interval '1 hour' WHERE id = ?", authId);
        assertThat(rows).isEqualTo(1);

        AuthorizationProof proof = authorizationService.verify(auth.getAuthorizationId(), action);

        assertThat(proof.getDecision()).isEqualTo(AuthorizationDecision.DENY);
        assertThat(proof.getReason()).contains("expired");
    }

    @Test
    @DisplayName("DENY: autorizaciÃƒÂ³n ya consumida (uso ÃƒÂºnico) Ã¢â€ â€™ DENY")
    void consumedAuthorizationShouldDenyOnSecondUse() {
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(1, ChronoUnit.HOURS), "aHR0cHM6Ly9hdXRoLmZpbmd1YXJkLmxvY2Fs.bWFrZXItZXhwZXJpbWVudA.ZGVmYXVsdA"
        );
        assertThat(auth.getState()).isEqualTo(AuthorizationState.REQUESTED);

        // B06.3: Approve with a different identity
        auth = authorizationService.approveAuthorization(auth.getAuthorizationId(), "aHR0cHM6Ly9hdXRoLmZpbmd1YXJkLmxvY2Fs.Y2hlY2tlci1leHBlcmltZW50.ZGVmYXVsdA");
        assertThat(auth.getState()).isEqualTo(AuthorizationState.AUTHORIZED);

        AuthorizationProof first = authorizationService.verify(auth.getAuthorizationId(), action);
        assertThat(first.getDecision()).isEqualTo(AuthorizationDecision.ALLOW);

        AuthorizationProof second = authorizationService.verify(auth.getAuthorizationId(), action);
        assertThat(second.getDecision()).isEqualTo(AuthorizationDecision.DENY);
        assertThat(second.getReason()).contains("already consumed");
    }
}

