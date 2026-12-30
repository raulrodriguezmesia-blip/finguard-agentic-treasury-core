package com.airwallex.finguard.authorization;

import com.airwallex.finguard.execution.ExecutionState;
import com.airwallex.finguard.execution.ExecutionStateRepository;
import com.airwallex.finguard.model.IdempotencyKey;
import com.airwallex.finguard.repository.IdempotencyKeyRepository;
import com.airwallex.finguard.service.IdempotencyService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * B04 — Idempotencia durable (ADR-005). Usa el contenedor PostgreSQL compartido
 * (AbstractPostgresIntegrationIT, Flyway V1..V9).
 *
 * Cobertura:
 *  T1  misma clave + mismo payload, secuencial -> 1 STARTED y luego REPLAY
 *      con el body almacenado (no re-ejecuta).
 *  T2  misma clave + payload distinto -> CONFLICT (0 efectos/nueva ejecución).
 *  T3  concurrente (misma instancia, N hilos) -> exactamente 1 STARTED,
 *      restos IN_PROGRESS/REPLAY; sin duplicados.
 *  T4  concurrente simulando dos instancias (dos services, misma BD) -> 1 STARTED.
 *  T5  reinicio: nuevo IdempotencyService (misma BD) ve el COMPLETED y hace REPLAY.
 *  T6  complete condicional: complete sobre fila ya COMPLETED no la reescribe a
 *      COMPLETED con body distinto (0 filas afectadas).
 *  T7  markUnknown/fail transiciones desde PROCESSING.
 */
@SpringBootTest
@ActiveProfiles("test")
class B04IdempotencyIT extends AbstractPostgresIntegrationIT {

    @Autowired private IdempotencyKeyRepository repository;
    @Autowired private IdempotencyService idempotencyService;
    @Autowired private ExecutionStateRepository executionStateRepository;
    @Autowired private com.airwallex.finguard.authorization.AuthorizationService authorizationService;
    @Autowired private JdbcTemplate jdbcTemplate;

    private static final String TENANT = "tenant-b04";
    private static final String KEY = "req-b04-001";

    @BeforeEach
    void clean() {
        jdbcTemplate.execute("TRUNCATE TABLE idempotency_keys RESTART IDENTITY");
    }

    private static String hash(String s) {
        return IdempotencyService.sha256Hex(s);
    }

    @Test
    void t1_sameKeySamePayload_secondIsReplayWithStoredBody() {
        var first = idempotencyService.begin(TENANT, KEY, hash("payload-A"));
        assertEquals(IdempotencyService.BeginResult.STARTED, first.result());
        assertTrue(idempotencyService.complete(first.id(), "RESPONSE-A"));

        var second = idempotencyService.begin(TENANT, KEY, hash("payload-A"));
        assertEquals(IdempotencyService.BeginResult.REPLAY, second.result());
        assertEquals("RESPONSE-A", second.responseBody(), "debe reembolsar la respuesta almacenada");

        // Solo un registro.
        assertEquals(1, repository.count());
    }

    @Test
    void t2_sameKeyDifferentPayload_isConflict() {
        var first = idempotencyService.begin(TENANT, KEY, hash("payload-A"));
        assertEquals(IdempotencyService.BeginResult.STARTED, first.result());
        assertTrue(idempotencyService.complete(first.id(), "RESPONSE-A"));

        var conflict = idempotencyService.begin(TENANT, KEY, hash("payload-B"));
        assertEquals(IdempotencyService.BeginResult.CONFLICT, conflict.result());
        assertEquals(hash("payload-A"), conflict.existingHash(), "debe exponer el hash existente");
        assertEquals(1, repository.count(), "no debe crear un segundo registro");
    }

    @Test
    void t3_concurrentSameInstance_exactlyOneStarted() throws Exception {
        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger started = new AtomicInteger();
        List<IdempotencyService.BeginResult> results = java.util.Collections.synchronizedList(new ArrayList<>());

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    var outcome = idempotencyService.begin(TENANT, KEY + "-conc", hash("payload-conc"));
                    results.add(outcome.result());
                    if (outcome.result() == IdempotencyService.BeginResult.STARTED) {
                        started.incrementAndGet();
                    }
                } catch (Throwable t) {
                    results.add(IdempotencyService.BeginResult.CONFLICT);
                }
                return null;
            });
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS), "pool no terminó");

        assertEquals(1, started.get(), "exactamente un STARTED");
        // Todos los demás deben ser IN_PROGRESS o REPLAY (no CONFLICT por mismo hash).
        for (var r : results) {
            assertTrue(r == IdempotencyService.BeginResult.STARTED
                    || r == IdempotencyService.BeginResult.IN_PROGRESS
                    || r == IdempotencyService.BeginResult.REPLAY,
                "resultado inesperado: " + r);
        }
        // Completar el STARTED para dejar la tabla consistente.
        var first = repository.findByTenantIdAndIdempotencyKey(TENANT, KEY + "-conc").orElseThrow();
        assertTrue(idempotencyService.complete(first.getId(), "RESPONSE-conc"));
        assertEquals(1, repository.count(), "una sola fila de idempotencia");
    }

    @Test
    void t4_concurrentTwoInstances_exactlyOneStarted() throws Exception {
        // Dos "instancias" = dos servicios (misma BD, mismos datos).
        IdempotencyService instance2 = new IdempotencyService(repository, executionStateRepository);

        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger started = new AtomicInteger();

        for (int i = 0; i < threads; i++) {
            final int n = i;
            pool.submit(() -> {
                try {
                    start.await();
                    var svc = (n % 2 == 0) ? idempotencyService : instance2;
                    var outcome = svc.begin(TENANT, KEY + "-multi", hash("payload-multi"));
                    if (outcome.result() == IdempotencyService.BeginResult.STARTED) {
                        started.incrementAndGet();
                    }
                } catch (Throwable t) {
                    // se ignora; se verifica el conteo al final
                }
                return null;
            });
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS));

        assertEquals(1, started.get(), "exactamente un STARTED entre instancias");
        assertEquals(1, repository.count(), "una sola fila de idempotencia");
    }

    @Test
    void t5_reboot_newService_seesCompletedAndReplays() {
        var first = idempotencyService.begin(TENANT, KEY, hash("payload-A"));
        assertEquals(IdempotencyService.BeginResult.STARTED, first.result());
        assertTrue(idempotencyService.complete(first.id(), "RESPONSE-A"));

        // Simula reinicio: un NUEVO servicio sobre la misma BD.
        IdempotencyService afterRestart = new IdempotencyService(repository, executionStateRepository);
        var replay = afterRestart.begin(TENANT, KEY, hash("payload-A"));
        assertEquals(IdempotencyService.BeginResult.REPLAY, replay.result());
        assertEquals("RESPONSE-A", replay.responseBody());
    }

    @Test
    void t6_completeIsConditional_doesNotRewriteCompleted() {
        var first = idempotencyService.begin(TENANT, KEY, hash("payload-A"));
        assertEquals(IdempotencyService.BeginResult.STARTED, first.result());
        assertTrue(idempotencyService.complete(first.id(), "RESPONSE-A"));

        // Re-completar con otro body no debe sobrescribir (0 filas afectadas).
        boolean rewritten = idempotencyService.complete(first.id(), "RESPONSE-B");
        assertFalse(rewritten, "complete sobre COMPLETED no debe aplicarse");

        var replay = idempotencyService.begin(TENANT, KEY, hash("payload-A"));
        assertEquals("RESPONSE-A", replay.responseBody(), "el body original se conserva");
    }

    @Test
    void t7_failAndMarkUnknown_transitionsFromProcessing() {
        var f = idempotencyService.begin(TENANT, "req-fail", hash("p"));
        assertEquals(IdempotencyService.BeginResult.STARTED, f.result());
        assertTrue(idempotencyService.fail(f.id()));
        // FAILED no se re-ejecuta como COMPLETED; un re-begin es IN_PROGRESS (no REPLAY).
        var again = idempotencyService.begin(TENANT, "req-fail", hash("p"));
        assertNotEquals(IdempotencyService.BeginResult.REPLAY, again.result());

        var u = idempotencyService.begin(TENANT, "req-unknown", hash("p"));
        assertEquals(IdempotencyService.BeginResult.STARTED, u.result());
        assertTrue(idempotencyService.markUnknown(u.id()));
        // UNKNOWN permitido por V9; no es COMPLETED.
        var row = repository.findByTenantIdAndIdempotencyKey(TENANT, "req-unknown").orElseThrow();
        assertEquals("UNKNOWN", row.getStatus());
    }

    @Test
    void t8_reconcileProcessing_completedExecution_marksKeyCompleted() {
        // Clave en PROCESSING (simula caída antes de completar) con execution_state
        // CONFIRMED ligado por authorizationId -> reconcile debe COMPLETAR la clave.
        // Necesitamos una autorización real (FK execution_state -> authorizations).
        com.airwallex.finguard.authorization.Authorization auth =
            authorizationService.createAuthorization(
                new com.airwallex.finguard.authorization.CanonicalAction(
                    "CONVERT_FX", "acc-x", null, new java.math.BigDecimal("1.00"), "USD", "EUR"),
                "v1", java.time.Instant.now().plus(24, java.time.temporal.ChronoUnit.HOURS));
        UUID authId = UUID.fromString(auth.getAuthorizationId());

        ExecutionState confirmed = new ExecutionState(authId, "a".repeat(64), authId.toString());
        confirmed.confirm("provider-ref-xyz");
        executionStateRepository.save(confirmed);

        var begin = idempotencyService.begin(TENANT, "req-recon-1", hash("p"));
        assertEquals(IdempotencyService.BeginResult.STARTED, begin.result());

        String reconciled = idempotencyService.reconcileProcessing(
            TENANT, "req-recon-1", authId);
        assertNotNull(reconciled, "debe reconciliar y devolver el body derivado");
        assertTrue(reconciled.contains("GATEWAY_EXECUTED"), reconciled);

        var row = repository.findByTenantIdAndIdempotencyKey(TENANT, "req-recon-1").orElseThrow();
        assertEquals("COMPLETED", row.getStatus(), "la clave debe pasar a COMPLETED");
    }

    @Test
    void t9_reconcileProcessing_noExecution_returnsNull_noReexecute() {
        // Clave PROCESSING sin execution_state -> reconcile devuelve null (sigue en
        // curso); NO debe re-ejecutar ni completar la clave.
        var begin = idempotencyService.begin(TENANT, "req-recon-2", hash("p"));
        assertEquals(IdempotencyService.BeginResult.STARTED, begin.result());

        String reconciled = idempotencyService.reconcileProcessing(
            TENANT, "req-recon-2", UUID.randomUUID());
        assertNull(reconciled, "sin execution_state no debe reconciliar");

        var row = repository.findByTenantIdAndIdempotencyKey(TENANT, "req-recon-2").orElseThrow();
        assertEquals("PROCESSING", row.getStatus(), "la clave sigue PROCESSING (no re-ejecutada)");
    }
}