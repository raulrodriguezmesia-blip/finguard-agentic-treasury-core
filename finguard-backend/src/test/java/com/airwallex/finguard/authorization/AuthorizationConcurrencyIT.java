package com.airwallex.finguard.authorization;

import java.util.UUID;
import com.airwallex.finguard.security.CanonicalIdentity;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.repository.AccountRepository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Prueba de concurrencia: 50 hilos compitiendo por la misma autorización.
 * 
 * Demuestra: One authorization = One execution.
 * - Exactamente 1 hilo recibe ALLOW (CONSUMED)
 * - Exactamente 49 hilos reciben DENY (already consumed)
 * - 50 proofs persistidos, firmados, encadenados
 */
@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
class AuthorizationConcurrencyIT {

    /**
     * Contenedor dedicado por clase (no el compartido de AbstractPostgresIntegrationIT)
     * para aislar la cadena global de proofs: este test asume que su primera prueba
     * parte de GENESIS, y el contenedor compartido por JVM acumula proofs de otras
     * clases de IT (la cadena es global y uk_authorization_proofs_previous_proof_hash
     * es UNIQUE). Un contenedor propio con esquema vacío garantiza GENESIS inicial
     * sin necesidad de borrar tablas append-only (authorization_proofs/execution_state
     * están protegidas por triggers BEFORE DELETE en V1/V2, y authorizations es
     * referenciado por execution_state).
     */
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
    private AuthorizationService authorizationService;

    @Autowired
    private AuthorizationProofRepository proofRepository;

    @Autowired
    private ProofCryptoService cryptoService;

    @Autowired
    private AccountRepository accountRepository;

    @BeforeEach
    void ensureSeedAccounts() {
        if (!accountRepository.existsByAccountId("ACC_USD_001")) {
            accountRepository.save(new Account("ACC_USD_001", "USD", new BigDecimal("1000000"), "USD Account"));
        }
        if (!accountRepository.existsByAccountId("ACC_EUR_002")) {
            accountRepository.save(new Account("ACC_EUR_002", "EUR", new BigDecimal("1000000"), "EUR Account"));
        }
    }

    @Autowired
    private java.security.PublicKey testPublicKey;

    @Test
    void shouldAllowExactlyOneExecutionUnder50ThreadContention() throws Exception {
        int threadCount = 50;

        // 1. Create CanonicalAction
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", "ACC_USD_001", "ACC_EUR_002",
            new BigDecimal("10000.00"), "USD", "EUR"
        );

        // 2. Create Authorization (REQUESTED)
        String proposerIdentity = new CanonicalIdentity(
                "https://auth.finguard.local",
                "proposer-it",
                "tenant-default"
        ).toCanonicalString();
        String approverIdentity = new CanonicalIdentity(
                "https://auth.finguard.local",
                "approver-it",
                "tenant-default"
        ).toCanonicalString();

        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS), proposerIdentity
        );
        // B06.3: Approve with a different identity (segregation of duties)
        authorizationService.approveAuthorization(auth.getAuthorizationId(), approverIdentity);

        // 3. Preparar sincronización
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);

        AtomicInteger allowCount = new AtomicInteger(0);
        AtomicInteger denyCount = new AtomicInteger(0);
        List<AuthorizationProof> results = new ArrayList<>();

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);

        for (int i = 0; i < threadCount; i++) {
            executor.submit(() -> {
                try {
                    barrier.await(); // Todos esperan a estar listos
                    startLatch.await(); // Esperan señal de inicio

                    AuthorizationProof proof = authorizationService.verify(
                        auth.getAuthorizationId(), action
                    );

                    synchronized (results) {
                        results.add(proof);
                    }

                    if (proof.getDecision() == AuthorizationDecision.ALLOW) {
                        allowCount.incrementAndGet();
                    } else {
                        denyCount.incrementAndGet();
                    }
                } catch (Exception e) {
                    denyCount.incrementAndGet();
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        // 4. Lanzar todos simultáneamente
        startLatch.countDown();
        assertTrue(doneLatch.await(30, TimeUnit.SECONDS), "Threads did not finish in time");
        executor.shutdown();

        // 5. Verificar resultados
        assertEquals(1, allowCount.get(), "Exactly one thread should receive ALLOW");
        assertEquals(threadCount - 1, denyCount.get(), "All other threads should receive DENY");

        // 6. Verificar que hay exactamente 50 proofs persistidos
        List<AuthorizationProofEntity> proofs = proofRepository.findAll().stream()
            .filter(p -> UUID.fromString(auth.getAuthorizationId()).equals(p.getAuthorizationId()))
            .toList();
        assertEquals(threadCount, proofs.size(), "Exactly 50 proofs should be persisted");

        // 7. Verificar que todos los proofs están firmados y encadenados
        List<AuthorizationProofEntity> ordered = proofs.stream()
            .sorted((a, b) -> a.getCreatedAt().compareTo(b.getCreatedAt()))
            .toList();

        // Verificar encadenamiento
        for (int i = 1; i < ordered.size(); i++) {
            assertEquals(ordered.get(i - 1).getProofHash(), ordered.get(i).getPreviousProofHash(),
                "Proof chain broken at index " + i);
        }

        // Verificar que el primer proof usa GENESIS
        assertEquals(ProofCryptoService.GENESIS_HASH, ordered.get(0).getPreviousProofHash());

        // Verificar que todos los proofs tienen firma y keyId
        for (AuthorizationProofEntity proof : ordered) {
            assertNotNull(proof.getSignature(), "Signature must not be null");
            assertNotNull(proof.getKeyId(), "KeyId must not be null");
            assertEquals("Ed25519", proof.getSigningAlg());
            assertNotNull(proof.getProofHash());
            assertEquals(64, proof.getProofHash().length(), "SHA-256 hex must be 64 chars");

            // Verificar firma Ed25519
            assertTrue(
                cryptoService.verifySignature(
                    proof.getProofHash(),
                    proof.getSignature(),
                    testPublicKey
                ),
                "Ed25519 signature must be valid for " + proof.getId()
            );
        }

        // Verificar que cada proofHash se puede recalcular
        for (AuthorizationProofEntity proof : ordered) {
            String recomputed = cryptoService.computeProofHash(proof.canonicalPayload());
            assertEquals(proof.getProofHash(), recomputed,
                "Proof hash mismatch for " + proof.getId());
        }
    }
}
