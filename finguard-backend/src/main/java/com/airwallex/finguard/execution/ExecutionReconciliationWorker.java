package com.airwallex.finguard.execution;

import com.airwallex.finguard.authorization.AuditIncidentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Worker/relay de reconciliación de ejecuciones EXECUTING obsoletas (ADR-006).
 *
 * Ciclo: busca execution_state EXECUTING con updatedAt < threshold y, para cada
 * una, intenta reconciliar con el proveedor (providerLookup por authorizationId).
 * El reconciliation es idempotente (ya concluidos -> NOT_EXECUTING) y, sin
 * confirmación, deja EXECUTING y emite EXECUTING_UNRESOLVED (escalado), sin
 * debitar ni re-ejecutar.
 *
 * El schedule está deshabilitado por defecto (finguard.reconcile.enabled=false);
 * se puede invocar manualmente (tests/operación) o habilitarlo vía propiedad.
 * No asume un broker específico: es un bucle por lotes sobre la BD.
 */
@Service
public class ExecutionReconciliationWorker {

    private static final Logger log = LoggerFactory.getLogger(ExecutionReconciliationWorker.class);

    public enum SweepResult {
        EXECUTED,   // hubo al menos una reconciliación accionable
        NOTHING     // sin EXECUTING obsoletos o todos ya no procesables
    }

    public record SweepOutcome(int reconciled, int unresolved, int notExecuting) {}

    private final ExecutionStateRepository executionStateRepository;
    private final ExecutionReconciliationService reconciliationService;
    private final boolean enabled;
    private final Duration staleAfter;

    public ExecutionReconciliationWorker(ExecutionStateRepository executionStateRepository,
                                        ExecutionReconciliationService reconciliationService,
                                        @Value("${finguard.reconcile.enabled:false}") boolean enabled,
                                        @Value("${finguard.reconcile.stale-after:PT5M}") java.time.Duration staleAfter) {
        this.executionStateRepository = executionStateRepository;
        this.reconciliationService = reconciliationService;
        this.enabled = enabled;
        this.staleAfter = staleAfter;
    }

    /**
     * Barrido de reconciliación. Invocable desde un @Scheduled (si enabled) o
     * manualmente/tests. El providerLookup resuelve el resultado del proveedor para
     * una authorizationId (o empty si no hay confirmación).
     */
    @Transactional
    public SweepOutcome reconcileStaleExecuting(Instant threshold,
                                               Function<UUID, Optional<ExecutionReconciliationService.ProviderOutcome>> providerLookup) {
        List<ExecutionState> stale = executionStateRepository.findStaleExecuting(threshold);
        int reconciled = 0, unresolved = 0, notExecuting = 0;
        for (ExecutionState state : stale) {
            ExecutionReconciliationService.ReconcileResult r =
                reconciliationService.reconcileExecution(state.getAuthorizationId(), providerLookup);
            switch (r) {
                case RECONCILED_CONFIRMED, RECONCILED_FAILED, RECONCILED_UNKNOWN -> reconciled++;
                case UNRESOLVED -> unresolved++;
                case NOT_EXECUTING -> notExecuting++;
            }
        }
        log.info("Reconcile sweep: stale={} reconciled={} unresolved={} notExecuting={}",
            stale.size(), reconciled, unresolved, notExecuting);
        return new SweepOutcome(reconciled, unresolved, notExecuting);
    }

    /** Variante con threshold por defecto (staleAfter). */
    public SweepOutcome reconcileStaleExecuting(
        Function<UUID, Optional<ExecutionReconciliationService.ProviderOutcome>> providerLookup) {
        return reconcileStaleExecuting(Instant.now().minus(staleAfter), providerLookup);
    }
}