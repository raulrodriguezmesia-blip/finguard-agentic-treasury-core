package com.airwallex.finguard.execution;

import com.airwallex.finguard.authorization.AbstractPostgresIntegrationIT;
import com.airwallex.finguard.authorization.Authorization;
import com.airwallex.finguard.authorization.AuthorizationService;
import com.airwallex.finguard.authorization.AuditIncidentRepository;
import com.airwallex.finguard.authorization.CanonicalAction;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.repository.AccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * B04 — Worker/relay de reconciliación de EXECUTING obsoletas (ADR-006).
 * ITs sobre el sweep:
 *  W1: EXECUTING obsoleto + provider CONFIRMED -> reconciliado, 1 débito.
 *  W2: EXECUTING obsoleto + sin confirmación -> UNRESOLVED, sin débito, incidente.
 *  W3: segundo sweep (ya concluido) -> no re-debita / no reprocesa.
 *  W4: tras reconciliar, reservas coherentes (Σ EXECUTING/UNKNOWN -> 0 para esa cuenta).
 */
@SpringBootTest
@ActiveProfiles("test")
class B04ReconciliationWorkerIT extends AbstractPostgresIntegrationIT {

    @Autowired private ExecutionReconciliationWorker worker;
    @Autowired private ExecutionStateRepository executionStateRepository;
    @Autowired private AccountRepository accountRepository;
    @Autowired private AuthorizationService authorizationService;
    @Autowired private AuditIncidentRepository auditIncidentRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private static final String TENANT = "tenant-worker";
    private static final String ACCOUNT_ID = "ACC_WORKER";

    @BeforeEach
    void clean() {
        jdbcTemplate.execute("TRUNCATE TABLE execution_state, authorizations, accounts, audit_incidents RESTART IDENTITY CASCADE");
    }

    private ExecutionState seedExecuting(BigDecimal amount) throws Exception {
        accountRepository.save(new Account(ACCOUNT_ID, "USD", new BigDecimal("100000.00"), "USD Account", TENANT));
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", ACCOUNT_ID, null, amount, "USD", "EUR");
        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS));
        UUID authId = UUID.fromString(auth.getAuthorizationId());
        ExecutionState executing = new ExecutionState(authId, "a".repeat(64), authId.toString(),
            ACCOUNT_ID, amount);
        return executionStateRepository.saveAndFlush(executing);
    }

    // Umbral en el futuro -> cualquier EXECUTING cuenta como "obsoleto" para el test.
    private Instant futureThreshold() {
        return Instant.now().plus(java.time.Duration.ofDays(1));
    }

    private Function<UUID, Optional<ExecutionReconciliationService.ProviderOutcome>> confirmed() {
        return id -> Optional.of(ExecutionReconciliationService.ProviderOutcome.CONFIRMED);
    }
    private Function<UUID, Optional<ExecutionReconciliationService.ProviderOutcome>> none() {
        return id -> Optional.empty();
    }

    @Test
    void w1_workerReconcilesStaleConfirmed_singleDebit() throws Exception {
        ExecutionState s = seedExecuting(new BigDecimal("100.00"));

        var outcome = worker.reconcileStaleExecuting(futureThreshold(), confirmed());

        assertEquals(1, outcome.reconciled(), "debe reconciliar 1");
        BigDecimal balance = accountRepository.findByAccountIdAndTenant(ACCOUNT_ID, TENANT)
            .orElseThrow().getCurrentBalance();
        assertEquals(0, balance.compareTo(new BigDecimal("99900.00")), "debe debitar 100 una vez");
        assertEquals(ExecutionState.Status.CONFIRMED,
            executionStateRepository.findByAuthorizationId(s.getAuthorizationId()).orElseThrow().getStatus());
    }

    @Test
    void w2_workerNoConfirmation_leavesExecuting_noDebit_incident() throws Exception {
        ExecutionState s = seedExecuting(new BigDecimal("100.00"));
        BigDecimal before = accountRepository.findByAccountIdAndTenant(ACCOUNT_ID, TENANT)
            .orElseThrow().getCurrentBalance();

        var outcome = worker.reconcileStaleExecuting(futureThreshold(), none());

        assertEquals(1, outcome.unresolved(), "debe marcar 1 unresolved");
        assertEquals(ExecutionState.Status.EXECUTING,
            executionStateRepository.findByAuthorizationId(s.getAuthorizationId()).orElseThrow().getStatus(),
            "sigue EXECUTING");
        BigDecimal after = accountRepository.findByAccountIdAndTenant(ACCOUNT_ID, TENANT)
            .orElseThrow().getCurrentBalance();
        assertEquals(0, after.compareTo(before), "no debe debitar");
        assertTrue(auditIncidentRepository
            .countByIncidentTypeAndAuthorizationId("EXECUTING_UNRESOLVED", s.getAuthorizationId()) >= 1);
    }

    @Test
    void w3_secondSweep_noDoubleDebit() throws Exception {
        seedExecuting(new BigDecimal("100.00"));
        worker.reconcileStaleExecuting(futureThreshold(), confirmed());
        BigDecimal after1 = accountRepository.findByAccountIdAndTenant(ACCOUNT_ID, TENANT)
            .orElseThrow().getCurrentBalance();

        var second = worker.reconcileStaleExecuting(futureThreshold(), confirmed());
        assertEquals(0, second.reconciled(), "no debe reconciliar de nuevo");
        BigDecimal after2 = accountRepository.findByAccountIdAndTenant(ACCOUNT_ID, TENANT)
            .orElseThrow().getCurrentBalance();
        assertEquals(0, after2.compareTo(after1), "no debe debitar de nuevo");
    }

    @Test
    void w4_workerReservationsCoherent() throws Exception {
        seedExecuting(new BigDecimal("100.00"));
        BigDecimal pendingBefore = executionStateRepository.sumPendingAmountByAccount(ACCOUNT_ID);
        assertEquals(0, pendingBefore.compareTo(new BigDecimal("100.00")));

        worker.reconcileStaleExecuting(futureThreshold(), confirmed());

        BigDecimal pendingAfter = executionStateRepository.sumPendingAmountByAccount(ACCOUNT_ID);
        assertEquals(0, pendingAfter.compareTo(BigDecimal.ZERO),
            "tras reconciliar CONFIRMED la reserva no debe contar");
    }
}