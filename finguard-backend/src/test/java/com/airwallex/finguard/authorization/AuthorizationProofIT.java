package com.airwallex.finguard.authorization;
import com.airwallex.finguard.security.CanonicalIdentity;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

import com.airwallex.finguard.authorization.AuthorizationDecision;
import com.airwallex.finguard.authorization.AuthorizationEntity;
import com.airwallex.finguard.authorization.AuthorizationProof;
import com.airwallex.finguard.authorization.AuthorizationProofEntity;
import com.airwallex.finguard.authorization.AuthorizationRepository;
import com.airwallex.finguard.authorization.AuthorizationService;
import com.airwallex.finguard.authorization.CanonicalAction;
import com.airwallex.finguard.authorization.ProofCryptoService;
import com.airwallex.finguard.execution.ExecutionState;
import com.airwallex.finguard.execution.ExecutionStateRepository;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.repository.AccountRepository;

import java.math.BigDecimal;
import java.security.KeyPair;
import java.security.PublicKey;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Prueba de integraciÃ³n con Testcontainers (PostgreSQL real).
 * 
 * Demuestra el flujo completo:
 * Create Action â†’ Authorize â†’ Queue â†’ Revoke â†’ Attempt Execution â†’ DENY â†’
 * Proof persistido â†’ Firma verificable.
 * 
 * TambiÃ©n verifica:
 * - Cadena de hashes (previousProofHash â†’ proofHash)
 * - Firma Ed25519 verificable por auditor externo
 * - DetecciÃ³n de manipulaciÃ³n
 */
@SpringBootTest
@ActiveProfiles("test")
class AuthorizationProofIT extends AbstractPostgresIntegrationIT {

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

    @Autowired
    private ExecutionStateRepository executionStateRepository;

    @Autowired
    private AccountRepository accountRepository;

    @BeforeEach
    void ensureSeedAccounts() {
        ensureAccount("ACC_USD_001", "USD", new BigDecimal("1000000"));
        ensureAccount("ACC_EUR_002", "EUR", new BigDecimal("1000000"));
        ensureAccount("ACC_USD_003", "USD", new BigDecimal("1000000"));
    }

    private void ensureAccount(String accountId, String currency, BigDecimal balance) {
        if (!accountRepository.existsByAccountId(accountId)) {
            accountRepository.save(new Account(accountId, currency, balance, currency + " Account"));
        }
    }

    /** 64 caracteres hex (SHA-256 size) a partir de dos UUIDs, para fixtures válidos. */
    private static String hex64() {
        return UUID.randomUUID().toString().replace("-", "")
            + UUID.randomUUID().toString().replace("-", "");
    }

    @Test
    void shouldDenyAfterRevocationAndPersistSignedChainedProof() {
        // 1. Create CanonicalAction
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        // 2. Create Authorization (vigencia 24h)
        Authorization auth = authorizationService.createAuthorization(action, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS), canonicalProposerIdentity());
        // B06.3: Approve with a different identity (segregation of duties)
        Authorization approvedAuth = authorizationService.approveAuthorization(auth.getAuthorizationId(), canonicalApproverIdentity());
        assertNotNull(auth);
        assertEquals(AuthorizationState.AUTHORIZED, approvedAuth.getState());
        auth = approvedAuth;

        // 3. Queue (simulado â€” la acciÃ³n queda en espera)
        // (no hay cola real; el estado AUTHORIZED representa "en cola")

        // 4. Revoke before execution
        authorizationService.revokeAuthorization(auth.getAuthorizationId(), "Approval revoked by risk team");

        // 5. Attempt Execution â†’ debe ser DENY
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
        // Necesitamos la clave pÃºblica. En producciÃ³n se obtiene del KMS.
        // Para el test, generamos un par y usamos la pÃºblica correspondiente.
        // Nota: el cryptoService usa una clave efÃ­mera generada en @Bean.
        // En un test real, inyectarÃ­amos la misma clave.
        // AquÃ­ verificamos que el proofHash se puede recalcular.
        String recomputedCanonical = saved.canonicalPayload();
        String recomputedHash = cryptoService.computeProofHash(recomputedCanonical);
        assertEquals(saved.getProofHash(), recomputedHash);

        // 10. Verificar que la autorizaciÃ³n fue revocada en BD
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

        Authorization auth = authorizationService.createAuthorization(action, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS), canonicalProposerIdentity());
        authorizationService.approveAuthorization(auth.getAuthorizationId(), canonicalApproverIdentity());

        // Primera ejecuciÃ³n â†’ ALLOW
        AuthorizationProof proof = authorizationService.verify(auth.getAuthorizationId(), action);
        assertEquals(AuthorizationDecision.ALLOW, proof.getDecision());

        // Verificar que la autorizaciÃ³n fue consumida
        AuthorizationEntity authEntity = authorizationRepository.findById(
            UUID.fromString(auth.getAuthorizationId())
        ).orElseThrow();
        assertEquals(AuthorizationState.CONSUMED, authEntity.getState());
        assertNotNull(authEntity.getConsumedAt());

        // Segunda ejecuciÃ³n â†’ DENY (uso Ãºnico)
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

        // AcciÃ³n distinta (monto diferente) â†’ hash diferente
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

        // ExpiraciÃ³n en el pasado
        Authorization auth = authorizationService.createAuthorization(action, "v1.0.0", Instant.now().minus(1, ChronoUnit.HOURS), canonicalProposerIdentity());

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

        // Verificar ambas â†’ dos proofs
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

    @Test
    void contextLoadsWithValidateAndFlyway() {
        // Si llegamos hasta aquí, el contexto Spring arrancó con ddl-auto=validate
        // y Flyway aplicó V1 → V5 sin errores de checksum ni de esquema.
        assertTrue(true, "Contexto Spring cargado con ddl-auto=validate sobre PostgreSQL");
    }

    @Test
void duplicatePreviousProofHashThrowsDataIntegrityViolation() {
        // Crear two proofs con el mismo previous_proof_hash -> segundo debe fallar.
        // Usar hashes hex válidos (64 chars) y un previous hash único para que la
        // única restricción en juego sea uk_authorization_proofs_previous_proof_hash.
        String previousHash = hex64();
        UUID firstId = UUID.randomUUID();
        AuthorizationProofEntity first = new AuthorizationProofEntity(
            firstId, null, "aaaa1111aaaa1111aaaa1111aaaa1111aaaa1111aaaa1111aaaa1111aaaa1111",
            AuthorizationDecision.DENY, "test", "v1.0.0", Instant.now(),
            previousHash, hex64(),
            "sig1", "key-1", "Ed25519"
        );
        proofRepository.save(first);

        UUID secondId = UUID.randomUUID();
        AuthorizationProofEntity second = new AuthorizationProofEntity(
            secondId, null, "bbbb2222bbbb2222bbbb2222bbbb2222bbbb2222bbbb2222bbbb2222bbbb2222",
            AuthorizationDecision.DENY, "test", "v1.0.0", Instant.now(),
            previousHash, hex64(),
            "sig2", "key-1", "Ed25519"
        );

        assertThrows(DataIntegrityViolationException.class, () -> proofRepository.save(second));
    }

    @Test
    void denyProofWithNullAuthorizationIdIsPersisted() {
        // Persistir un proof DENY con authorization_id = null (ADR-004)
        UUID proofId = UUID.randomUUID();
AuthorizationProofEntity proof = new AuthorizationProofEntity(
            proofId, null, "cccc3333cccc3333cccc3333cccc3333cccc3333cccc3333cccc3333cccc3333",
            AuthorizationDecision.DENY, "Authorization not found", "v1.0.0",
            Instant.now(), hex64(), hex64(),
            "sig3", "key-1", "Ed25519"
        );
        AuthorizationProofEntity saved = proofRepository.save(proof);
        assertNotNull(saved.getId());
        assertNull(saved.getAuthorizationId());
        assertEquals(AuthorizationDecision.DENY, saved.getDecision());
    }

    @Test
    void triggerBlocksImmutableFieldUpdatesAndTerminalStateTransitions() {
        // Crear un execution_state en EXECUTING, luego pasar a CONFIRMED
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );
        Authorization auth = authorizationService.createAuthorization(action, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS), canonicalProposerIdentity());

        // Crear execution_state con constructor de 3 parámetros (status = EXECUTING por defecto)
        ExecutionState exec = new ExecutionState(
            UUID.fromString(auth.getAuthorizationId()), "aaaa1111aaaa1111aaaa1111aaaa1111aaaa1111aaaa1111aaaa1111aaaa1111",
            "idem-key-1"
        );
        executionStateRepository.saveAndFlush(exec);

        // Pasar a CONFIRMED usando el método de dominio
        exec.confirm("provider-response-ok");
        executionStateRepository.saveAndFlush(exec);

        // Tratar de cambiar el estado de CONFIRMED a FAILED -> debe fallar por trigger
        exec.fail("intent-después-de-confirmado");
        assertThrows(Exception.class, () -> executionStateRepository.saveAndFlush(exec));
    }

    private String canonicalProposerIdentity() {
        return new CanonicalIdentity("https://auth.finguard.local", "proposer-it", "tenant-default").toCanonicalString();
    }

    private String canonicalApproverIdentity() {
        return new CanonicalIdentity("https://auth.finguard.local", "approver-it", "tenant-default").toCanonicalString();
    }
}
