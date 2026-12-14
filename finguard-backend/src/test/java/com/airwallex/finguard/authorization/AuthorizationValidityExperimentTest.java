package com.airwallex.finguard.authorization;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Experimento principal: Authorization Validity at Execution Time.
 * 
 * Secuencia: Create Action → Authorize → Queue → Revoke → Attempt Execution → DENY → Persist Proof.
 * 
 * Condición de éxito: la revocación previa al intento de ejecución produce DENY
 * y guarda la prueba de forma verificable.
 */
@DisplayName("Authorization Validity at Execution Time — Experiment")
class AuthorizationValidityExperimentTest {

    @Test
    @DisplayName("DENY: autorización revocada antes de ejecutar → DENY + proof persistido")
    void revokedAuthorizationBeforeExecutionShouldDeny() {
        AuthorizationService service = new AuthorizationService();

        // 1. Create Action
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        // 2. Authorize (vigencia de 1 hora)
        Authorization auth = service.createAuthorization(
            action, "v1.0.0", Instant.now().plus(1, ChronoUnit.HOURS)
        );
        assertThat(auth.getState()).isEqualTo(AuthorizationState.AUTHORIZED);

        // 3. Queue (simulado — la acción queda en espera)
        // (no hay cola real en este experimento; solo el estado)

        // 4. Revoke
        service.revokeAuthorization(auth.getAuthorizationId(), "Approval revoked by risk team");

        // 5. Attempt Execution → debe ser DENY
        AuthorizationProof proof = service.verify(auth.getAuthorizationId(), action);

        // 6. Assert DENY
        assertThat(proof.getDecision()).isEqualTo(AuthorizationDecision.DENY);
        assertThat(proof.getReason()).contains("revoked");
        assertThat(proof.getActionHash()).isEqualTo(action.getActionHash());
        assertThat(proof.getPolicyVersion()).isEqualTo("v1.0.0");
        assertThat(proof.getTimestamp()).isNotNull();

        // 7. Verificar que la prueba está persistida
        AuthorizationProof persisted = service.getProof(proof.getProofId());
        assertThat(persisted).isNotNull();
        assertThat(persisted.getDecision()).isEqualTo(AuthorizationDecision.DENY);
    }

    @Test
    @DisplayName("ALLOW: autorización vigente → ALLOW + proof persistido + consumida")
    void validAuthorizationAtExecutionShouldAllow() {
        AuthorizationService service = new AuthorizationService();

        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = service.createAuthorization(
            action, "v1.0.0", Instant.now().plus(1, ChronoUnit.HOURS)
        );

        AuthorizationProof proof = service.verify(auth.getAuthorizationId(), action);

        assertThat(proof.getDecision()).isEqualTo(AuthorizationDecision.ALLOW);
        assertThat(proof.getActionHash()).isEqualTo(action.getActionHash());
        assertThat(auth.getState()).isEqualTo(AuthorizationState.CONSUMED);
    }

    @Test
    @DisplayName("DENY: action hash mismatch → DENY (referencial)")
    void actionHashMismatchShouldDeny() {
        AuthorizationService service = new AuthorizationService();

        CanonicalAction originalAction = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = service.createAuthorization(
            originalAction, "v1.0.0", Instant.now().plus(1, ChronoUnit.HOURS)
        );

        // Acción distinta (monto diferente) → hash diferente
        CanonicalAction tamperedAction = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("50000.00"), "USD", "EUR"
        );

        AuthorizationProof proof = service.verify(auth.getAuthorizationId(), tamperedAction);

        assertThat(proof.getDecision()).isEqualTo(AuthorizationDecision.DENY);
        assertThat(proof.getReason()).contains("hash mismatch");
    }

    @Test
    @DisplayName("DENY: autorización expirada → DENY")
    void expiredAuthorizationShouldDeny() {
        AuthorizationService service = new AuthorizationService();

        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        // Expiración en el pasado
        Authorization auth = service.createAuthorization(
            action, "v1.0.0", Instant.now().minus(1, ChronoUnit.HOURS)
        );

        AuthorizationProof proof = service.verify(auth.getAuthorizationId(), action);

        assertThat(proof.getDecision()).isEqualTo(AuthorizationDecision.DENY);
        assertThat(proof.getReason()).contains("expired");
    }

    @Test
    @DisplayName("DENY: autorización ya consumida (uso único) → DENY")
    void consumedAuthorizationShouldDenyOnSecondUse() {
        AuthorizationService service = new AuthorizationService();

        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = service.createAuthorization(
            action, "v1.0.0", Instant.now().plus(1, ChronoUnit.HOURS)
        );

        // Primera ejecución → ALLOW + CONSUMED
        AuthorizationProof first = service.verify(auth.getAuthorizationId(), action);
        assertThat(first.getDecision()).isEqualTo(AuthorizationDecision.ALLOW);

        // Segunda ejecución → DENY (uso único)
        AuthorizationProof second = service.verify(auth.getAuthorizationId(), action);
        assertThat(second.getDecision()).isEqualTo(AuthorizationDecision.DENY);
        assertThat(second.getReason()).contains("already consumed");
    }
}
