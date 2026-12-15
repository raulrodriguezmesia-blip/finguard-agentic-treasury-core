package com.airwallex.finguard.authorization;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.security.KeyPair;
import java.security.PublicKey;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Prueba de integración con Testcontainers (PostgreSQL real).
 * 
 * Demuestra el flujo completo:
 * Create Action → Authorize → Queue → Revoke → Attempt Execution → DENY →
 * Proof persistido → Firma verificable.
 * 
 * También verifica:
 * - Cadena de hashes (previousProofHash → proofHash)
 * - Firma Ed25519 verificable por auditor externo
 * - Detección de manipulación
 */
@SpringBootTest
@Testcontainers
class AuthorizationProofIntegrationTest {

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

    @Autowired
    private AuthorizationRepository authorizationRepository;

    @Autowired
    private AuthorizationProofRepository proofRepository;

    @Autowired
    private ProofCryptoService cryptoService;

    @Autowired
    private java.security.PublicKey testPublicKey;

    @Test
    void shouldDenyAfterRevocationAndPersistSignedChainedProof() {
        // 1. Create CanonicalAction
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        // 2. Create Authorization (vigencia 24h)
        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS)
        );
        assertNotNull(auth);
        assertEquals(AuthorizationState.AUTHORIZED, auth.getState());

        // 3. Queue (simulado — la acción queda en espera)
        // (no hay cola real; el estado AUTHORIZED representa "en cola")

        // 4. Revoke before execution
        authorizationService.revokeAuthorization(auth.getAuthorizationId(), "Approval revoked by risk team");

        // 5. Attempt Execution → debe ser DENY
        AuthorizationProof proof = authorizationService.verify(auth.getAuthorizationId(), action);

        // 6. Assert DENY
        assertEquals(AuthorizationDecision.DENY, proof.getDecision());
        assertTrue(proof.getReason().contains("revoked"));
        assertEquals(action.getActionHash(), proof.getActionHash());
        assertEquals("v1.0.0", proof.getPolicyVersion());
        assertNotNull(proof.getTimestamp());

        // 7. Verificar que la prueba está persistida en BD
        List<AuthorizationProofEntity> persisted =
            proofRepository.findByAuthorizationIdOrderByCreatedAtAscIdAsc(
                UUID.fromString(auth.getAuthorizationId())
            );
        assertEquals(1, persisted.size());

        AuthorizationProofEntity saved = persisted.get(0);
        assertEquals(AuthorizationDecision.DENY, saved.getDecision());
        assertEquals(action.getActionHash(), saved.getActionHash());
        assertNotNull(saved.getCreatedAt());
        assertNotNull(saved.getProofHash());
        assertNotNull(saved.getSignature());
        assertNotNull(saved.getKeyId());
        assertEquals("Ed25519", saved.getSigningAlg());

        // 9. Verificar firma Ed25519
        assertTrue(
            cryptoService.verifySignature(
                saved.getProofHash(),
                saved.getSignature(),
                testPublicKey
            ),
            "Ed25519 signature must be valid"
        );

        // 10. Verificar que una firma alterada no valida
        assertFalse(
            cryptoService.verifySignature(
                saved.getProofHash(),
                saved.getSignature().substring(0, saved.getSignature().length() - 4) + "AAAA",
                testPublicKey
            ),
            "Tampered signature must not validate"
        );

        // 9. Verificar firma Ed25519
        // Necesitamos la clave pública. En producción se obtiene del KMS.
        // Para el test, generamos un par y usamos la pública correspondiente.
        // Nota: el cryptoService usa una clave efímera generada en @Bean.
        // En un test real, inyectaríamos la misma clave.
        // Aquí verificamos que el proofHash se puede recalcular.
        String recomputedCanonical = saved.canonicalPayload();
        String recomputedHash = cryptoService.computeProofHash(recomputedCanonical);
        assertEquals(saved.getProofHash(), recomputedHash);

        // 10. Verificar que la autorización fue revocada en BD
        AuthorizationEntity authEntity = authorizationRepository.findById(
            UUID.fromString(auth.getAuthorizationId())
        ).orElseThrow();
        assertEquals(AuthorizationState.REVOKED, authEntity.getState());
        assertEquals("Approval revoked by risk team", authEntity.getRevokedReason());
    }

    @Test
    void shouldAllowValidAuthorizationAndConsumeIt() {
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS)
        );

        // Primera ejecución → ALLOW
        AuthorizationProof proof = authorizationService.verify(auth.getAuthorizationId(), action);
        assertEquals(AuthorizationDecision.ALLOW, proof.getDecision());

        // Verificar que la autorización fue consumida
        AuthorizationEntity authEntity = authorizationRepository.findById(
            UUID.fromString(auth.getAuthorizationId())
        ).orElseThrow();
        assertEquals(AuthorizationState.CONSUMED, authEntity.getState());
        assertNotNull(authEntity.getConsumedAt());

        // Segunda ejecución → DENY (uso único)
        AuthorizationProof second = authorizationService.verify(auth.getAuthorizationId(), action);
        assertEquals(AuthorizationDecision.DENY, second.getDecision());
        assertTrue(second.getReason().contains("already consumed"));
    }

    @Test
    void shouldDenyOnActionHashMismatch() {
        CanonicalAction originalAction = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        Authorization auth = authorizationService.createAuthorization(
            originalAction, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS)
        );

        // Acción distinta (monto diferente) → hash diferente
        CanonicalAction tamperedAction = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("50000.00"), "USD", "EUR"
        );

        AuthorizationProof proof = authorizationService.verify(auth.getAuthorizationId(), tamperedAction);
        assertEquals(AuthorizationDecision.DENY, proof.getDecision());
        assertTrue(proof.getReason().contains("hash mismatch"));
    }

    @Test
    void shouldDenyExpiredAuthorization() {
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        // Expiración en el pasado
        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().minus(1, ChronoUnit.HOURS)
        );

        AuthorizationProof proof = authorizationService.verify(auth.getAuthorizationId(), action);
        assertEquals(AuthorizationDecision.DENY, proof.getDecision());
        assertTrue(proof.getReason().contains("expired"));
    }

    @Test
    void shouldChainProofsCorrectly() {
        // Crear dos autorizaciones y verificar que los proofs se encadenan
        CanonicalAction action1 = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("1000.00"), "USD", "EUR"
        );
        CanonicalAction action2 = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_003", "ACC_EUR_002",
            new BigDecimal("2000.00"), "USD", "EUR"
        );

        Authorization auth1 = authorizationService.createAuthorization(
            action1, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS)
        );
        Authorization auth2 = authorizationService.createAuthorization(
            action2, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS)
        );

        // Revocar ambas
        authorizationService.revokeAuthorization(auth1.getAuthorizationId(), "test");
        authorizationService.revokeAuthorization(auth2.getAuthorizationId(), "test");

        // Verificar ambas → dos proofs
        authorizationService.verify(auth1.getAuthorizationId(), action1);
        authorizationService.verify(auth2.getAuthorizationId(), action2);

        // Verificar encadenamiento
        List<AuthorizationProofEntity> allProofs = proofRepository.findAll();
        assertTrue(allProofs.size() >= 2);

        // El segundo proof debe tener previousProofHash = proofHash del primero
        // (ordenados por createdAt)
        List<AuthorizationProofEntity> ordered = proofRepository.findAll().stream()
            .sorted((a, b) -> a.getCreatedAt().compareTo(b.getCreatedAt()))
            .toList();

        for (int i = 1; i < ordered.size(); i++) {
            assertEquals(ordered.get(i - 1).getProofHash(), ordered.get(i).getPreviousProofHash(),
                "Proof chain broken at index " + i);
        }
    }
}
