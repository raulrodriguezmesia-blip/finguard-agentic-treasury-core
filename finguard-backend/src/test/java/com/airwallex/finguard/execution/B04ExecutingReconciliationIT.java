package com.airwallex.finguard.execution;

import com.airwallex.finguard.authorization.AbstractPostgresIntegrationIT;
import com.airwallex.finguard.authorization.AuditIncidentRepository;
import com.airwallex.finguard.authorization.Authorization;
import com.airwallex.finguard.authorization.AuthorizationService;
import com.airwallex.finguard.authorization.CanonicalAction;
import com.airwallex.finguard.execution.ExecutionState;
import com.airwallex.finguard.execution.ExecutionStateRepository;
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
 * B04 — Reconciliación de ejecuciones EXECUTING (ADR-006, ITs R1-R5).
 * Usa el contenedor PostgreSQL compartido (AbstractPostgresIntegrationIT).
 *
 * R1: EXECUTING + provider CONFIRMED -> RECONCILED_CONFIRMED + 1 débito.
 * R2: EXECUTING + sin confirmación -> UNRESOLVED, sigue EXECUTING, sin débito,
 *     incidente EXECUTING_UNRESOLVED.
 * R3: EXECUTING + provider FAILED -> RECONCILED_FAILED, sin débito.
 * R4: ya CONFIRMED -> NOT_EXECUTING, sin segundo débito (idempotente).
 * R5: tras reconciliar CONFIRMED, la reserva deja de contar (Σ EXECUTING/UNKNOWN
 *     baja) y el débito se aplica una sola vez.
 */
@SpringBootTest
@ActiveProfiles("test")
class B04ExecutingReconciliationIT extends AbstractPostgresIntegrationIT {

    @Autowired private ExecutionReconciliationService reconciliationService;
    @Autowired private ExecutionStateRepository executionStateRepository;
    @Autowired private AccountRepository accountRepository;
    @Autowired private AuthorizationService authorizationService;
    @Autowired private AuditIncidentRepository auditIncidentRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private static final String TENANT = "tenant-recon";
    private static final String ACCOUNT_ID = "ACC_RECON";

    @BeforeEach
    void clean() {
        jdbcTemplate.execute("TRUNCATE TABLE execution_state, authorizations, accounts, audit_incidents RESTART IDENTITY CASCADE");
    }

    /** Sede cuenta + autorización real + execution_state EXECUTING con reserva. */
    private Seeded seedExecuting(BigDecimal amount) throws Exception {
        Account account = accountRepository.save(new Account(ACCOUNT_ID, "USD", new BigDecimal("100000.00"), "USD Account", TENANT));
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", ACCOUNT_ID, null, amount, "USD", "EUR");
        Authorization auth = authorizationService.createAuthorization(
            action, "v1.0.0", Instant.now().plus(24, ChronoUnit.HOURS));
        // la autorización se deja AUTHORIZED (no consumida) para el escenario de reconciliación
        UUID authId = UUID.fromString(auth.getAuthorizationId());
        ExecutionState executing = new ExecutionState(authId, "a".repeat(64), authId.toString(),
            ACCOUNT_ID, amount);
        executionStateRepository.saveAndFlush(executing);
        return new Seeded(authId, executing, account);
    }

    private record Seeded(UUID authId, ExecutionState state, Account account) {}

    private Function<UUID, Optional<ExecutionReconciliationService.ProviderOutcome>> confirmed() {
        return id -> Optional.of(ExecutionReconciliationService.ProviderOutcome.CONFIRMED);
    }
    private Function<UUID, Optional<ExecutionReconciliationService.ProviderOutcome>> failed() {
        return id -> Optional.of(ExecutionReconciliationService.ProviderOutcome.FAILED);
    }
    private Function<UUID, Optional<ExecutionReconciliationService.ProviderOutcome>> noConfirmation() {
        return id -> Optional.empty();
    }

    @Test
    void r1_reconcileConfirmed_debitsOnce() throws Exception {
        var s = seedExecuting(new BigDecimal("100.00"));
        BigDecimal before = s.account().getCurrentBalance();

        var r = reconciliationService.reconcileExecution(s.authId(), confirmed());

        assertEquals(ExecutionReconciliationService.ReconcileResult.RECONCILED_CONFIRMED, r);
        // 1 solo débito de 100
        assertEquals(0, accountRepository.findById(s.account().getId()).orElseThrow()
            .getCurrentBalance().compareTo(new BigDecimal("99900.00")),
            "debe debitar una sola vez");
        // estado CONFIRMED
        assertEquals(ExecutionState.Status.CONFIRMED,
            executionStateRepository.findByAuthorizationId(s.authId()).orElseThrow().getStatus());
        // incidente de reconciliación
        assertTrue(auditIncidentRepository
            .countByIncidentTypeAndAuthorizationId("EXECUTING_RECONCILED", s.authId()) >= 1);
    }

    @Test
    void r2_noConfirmation_leavesExecuting_noDebit_escalates() throws Exception {
        var s = seedExecuting(new BigDecimal("100.00"));
        BigDecimal before = s.account().getCurrentBalance();

        var r = reconciliationService.reconcileExecution(s.authId(), noConfirmation());

        assertEquals(ExecutionReconciliationService.ReconcileResult.UNRESOLVED, r);
        // sigue EXECUTING y NO debita
        assertEquals(ExecutionState.Status.EXECUTING,
            executionStateRepository.findByAuthorizationId(s.authId()).orElseThrow().getStatus());
        assertEquals(0, accountRepository.findById(s.account().getId()).orElseThrow()
            .getCurrentBalance().compareTo(before), "no debe debitar");
        // incidente de no resolución
        assertTrue(auditIncidentRepository
            .countByIncidentTypeAndAuthorizationId("EXECUTING_UNRESOLVED", s.authId()) >= 1);
    }

    @Test
    void r3_reconcileFailed_noDebit() throws Exception {
        var s = seedExecuting(new BigDecimal("100.00"));
        BigDecimal before = s.account().getCurrentBalance();

        var r = reconciliationService.reconcileExecution(s.authId(), failed());

        assertEquals(ExecutionReconciliationService.ReconcileResult.RECONCILED_FAILED, r);
        assertEquals(ExecutionState.Status.FAILED,
            executionStateRepository.findByAuthorizationId(s.authId()).orElseThrow().getStatus());
        assertEquals(0, accountRepository.findById(s.account().getId()).orElseThrow()
            .getCurrentBalance().compareTo(before), "FAILED no debe debitar");
    }

    @Test
    void r4_alreadyConfirmed_notReenqueued_noSecondDebit() throws Exception {
        var s = seedExecuting(new BigDecimal("100.00"));
        // cerrar primero como CONFIRMED (simula ejecución ya concluida)
        reconciliationService.reconcileExecution(s.authId(), confirmed());
        BigDecimal after1 = accountRepository.findById(s.account().getId()).orElseThrow()
            .getCurrentBalance();

        // segunda reconciliación sobre el mismo auth: NOT_EXECUTING, sin 2º débito
        var r2 = reconciliationService.reconcileExecution(s.authId(), confirmed());
        assertEquals(ExecutionReconciliationService.ReconcileResult.NOT_EXECUTING, r2);
        BigDecimal after2 = accountRepository.findById(s.account().getId()).orElseThrow()
            .getCurrentBalance();
        assertEquals(0, after2.compareTo(after1), "no debe debitar de nuevo");
    }

    @Test
    void r5_reservationsCoherentAfterReconcile() throws Exception {
        var s = seedExecuting(new BigDecimal("100.00"));
        // antes: 100 EXECUTING -> Σ=100
        BigDecimal pendingBefore = executionStateRepository.sumPendingAmountByAccount(ACCOUNT_ID);
        assertEquals(0, pendingBefore.compareTo(new BigDecimal("100.00")),
            "reserva inicial debería ser 100");

        reconciliationService.reconcileExecution(s.authId(), confirmed());

        // después: CONFIRMED -> la reserva ya no cuenta (Σ=0) y se debetió 100
        BigDecimal pendingAfter = executionStateRepository.sumPendingAmountByAccount(ACCOUNT_ID);
        assertEquals(0, pendingAfter.compareTo(BigDecimal.ZERO),
            "tras CONFIRMED la reserva no debe contar");
        assertEquals(0, accountRepository.findById(s.account().getId()).orElseThrow()
            .getCurrentBalance().compareTo(new BigDecimal("99900.00")));
    }
}