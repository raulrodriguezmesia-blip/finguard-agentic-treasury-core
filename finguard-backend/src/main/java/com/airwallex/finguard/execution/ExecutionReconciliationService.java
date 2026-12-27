package com.airwallex.finguard.execution;

import com.airwallex.finguard.authorization.AuditIncidentRepository;
import com.airwallex.finguard.model.Account;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Reconciliación de ejecuciones EXECUTING huérfanas (ADR-006 / B04 cierre).
 *
 * Problema: si el proceso muere entre Tramo A (EXECUTING, reserva contada) y
 * Tramo C (cierre), queda un EXECUTING sin resultado del proveedor y la clave de
 * idempotencia en PROCESSING. Reconciliar NO debe re-ejecutar el efecto a ciegas:
 * debe consultar al proveedor (con la clave de idempotencia) y, solo con
 * confirmación, cerrar; si no hay confirmación, dejar EXECUTING y escalar/incidente.
 *
 * ProviderOutcome: resultado consultado al proveedor para esta ejecución.
 */
@Service
public class ExecutionReconciliationService {

    public enum ProviderOutcome { CONFIRMED, FAILED, UNKNOWN, NO_CONFIRMATION }

    public enum ReconcileResult {
        NOT_EXECUTING,      // ya estaba concluido; nada que hacer
        RECONCILED_CONFIRMED,
        RECONCILED_FAILED,
        RECONCILED_UNKNOWN,
        UNRESOLVED          // EXECUTING sin confirmación del proveedor; dejado para revisión
    }

    private static final Logger log = LoggerFactory.getLogger(ExecutionReconciliationService.class);

    private final ExecutionStateRepository executionStateRepository;
    private final ExecutionClosureService executionClosureService;
    private final AuditIncidentRepository auditIncidentRepository;

    public ExecutionReconciliationService(ExecutionStateRepository executionStateRepository,
                                         ExecutionClosureService executionClosureService,
                                         AuditIncidentRepository auditIncidentRepository) {
        this.executionStateRepository = executionStateRepository;
        this.executionClosureService = executionClosureService;
        this.auditIncidentRepository = auditIncidentRepository;
    }

    /**
     * Reconciliación atómica de una ejecución EXECUTING.
     *
     * @param authorizationId autorización (vínculo del execution_state)
     * @param providerLookup  consulta al proveedor con la clave de idempotencia;
     *                       devuelve el outcome confirmado o empty si no hay
     *                       confirmación (proceso caído/provider no disponible).
     * @return resultado de la reconciliación
     */
    @Transactional
    public ReconcileResult reconcileExecution(UUID authorizationId,
                                             Function<UUID, Optional<ProviderOutcome>> providerLookup) {
        if (authorizationId == null) {
            return ReconcileResult.NOT_EXECUTING;
        }
        var stateOpt = executionStateRepository.findByAuthorizationId(authorizationId);
        if (stateOpt.isEmpty()) {
            return ReconcileResult.NOT_EXECUTING;
        }
        ExecutionState state = stateOpt.get();
        if (state.getStatus() != ExecutionState.Status.EXECUTING) {
            // Ya concluido: no se toca (evita doble débito/re-ejecución).
            return ReconcileResult.NOT_EXECUTING;
        }

        Optional<ProviderOutcome> outcome = providerLookup != null
            ? providerLookup.apply(authorizationId)
            : Optional.empty();

        if (outcome.isEmpty() || outcome.get() == ProviderOutcome.NO_CONFIRMATION) {
            // Sin confirmación: NO re-ejecutar, NO debitar. Dejar EXECUTING y
            // escalar para revisión (conservador; la reserva sigue contando).
            auditIncidentRepository.save(new com.airwallex.finguard.authorization.AuditIncidentEntity(
                "EXECUTING_UNRESOLVED", authorizationId,
                "Execution EXECUTING without provider confirmation; left for reconciliation",
                "stateId=" + state.getId() + " amount=" + state.getAmount()
                    + " account=" + state.getSourceAccountId()));
            log.warn("EXECUTING sin confirmación para auth {} (state {}); dejado para revisión",
                authorizationId, state.getId());
            return ReconcileResult.UNRESOLVED;
        }

        switch (outcome.get()) {
            case CONFIRMED -> {
                // Cerrar como CONFIRMED (Tramo C): débito condicional real.
                executionClosureService.closeExecution(authorizationId.toString(),
                    new TreasuryExecutionGateway.ExecutionResult(true, "provider-recon-" + authorizationId,
                        null, TreasuryExecutionGateway.ExecutionOutcome.CONFIRMED));
                auditIncidentRepository.save(new com.airwallex.finguard.authorization.AuditIncidentEntity(
                    "EXECUTING_RECONCILED", authorizationId,
                    "Reconciled EXECUTING -> CONFIRMED via provider",
                    "providerRef=provider-recon-" + authorizationId));
                log.info("Reconciled EXECUTING -> CONFIRMED for auth {}", authorizationId);
                return ReconcileResult.RECONCILED_CONFIRMED;
            }
            case FAILED -> {
                executionClosureService.closeExecution(authorizationId.toString(),
                    new TreasuryExecutionGateway.ExecutionResult(false, null, "reconciled FAILED",
                        TreasuryExecutionGateway.ExecutionOutcome.REJECTED));
                auditIncidentRepository.save(new com.airwallex.finguard.authorization.AuditIncidentEntity(
                    "EXECUTING_RECONCILED", authorizationId,
                    "Reconciled EXECUTING -> FAILED (no debit)",
                    "outcome=FAILED"));
                log.info("Reconciled EXECUTING -> FAILED for auth {}", authorizationId);
                return ReconcileResult.RECONCILED_FAILED;
            }
            case UNKNOWN -> {
                executionClosureService.closeExecution(authorizationId.toString(),
                    new TreasuryExecutionGateway.ExecutionResult(false, null, "reconciled UNKNOWN",
                        TreasuryExecutionGateway.ExecutionOutcome.AMBIGUOUS));
                auditIncidentRepository.save(new com.airwallex.finguard.authorization.AuditIncidentEntity(
                    "EXECUTING_RECONCILED", authorizationId,
                    "Reconciled EXECUTING -> UNKNOWN (no debit)",
                    "outcome=UNKNOWN"));
                log.info("Reconciled EXECUTING -> UNKNOWN for auth {}", authorizationId);
                return ReconcileResult.RECONCILED_UNKNOWN;
            }
            default -> {
                return ReconcileResult.UNRESOLVED;
            }
        }
    }
}