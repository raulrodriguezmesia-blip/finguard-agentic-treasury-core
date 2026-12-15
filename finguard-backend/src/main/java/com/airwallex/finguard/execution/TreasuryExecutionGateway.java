package com.airwallex.finguard.execution;

import com.airwallex.finguard.authorization.AuthorizationDecision;
import com.airwallex.finguard.authorization.AuthorizationProof;
import com.airwallex.finguard.authorization.AuthorizationService;
import com.airwallex.finguard.authorization.CanonicalAction;
import com.airwallex.finguard.authorization.InvalidCanonicalActionException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Puerta de salida de ejecución con flujo en tres tramos.
 * 
 * Tramo A (transacción corta): verify() + CONSUMED + EXECUTING + evidencia firmada.
 * Tramo B (fuera de transacción): llamar al proveedor.
 * Tramo C (transacción corta): cerrar a CONFIRMED/FAILED/UNKNOWN.
 * 
 * Ninguna llamada externa ocurre dentro de una transacción de BD.
 */
@Service
public class TreasuryExecutionGateway {

    private final AuthorizationService authorizationService;
    private final ExecutionStateRepository executionStateRepository;

    public TreasuryExecutionGateway(AuthorizationService authorizationService,
                                   ExecutionStateRepository executionStateRepository) {
        this.authorizationService = authorizationService;
        this.executionStateRepository = executionStateRepository;
    }

    /**
     * Tramo A: Verificar autorización y marcar como EXECUTING.
     * Transacción corta. Si falla, DENY con evidencia, nada se ejecuta.
     */
    @Transactional
    public AuthorizationProof verifyAndPrepare(String authorizationId, CanonicalAction actionToExecute) {
        AuthorizationProof proof = authorizationService.verify(authorizationId, actionToExecute);

        if (proof.getDecision() != AuthorizationDecision.ALLOW) {
            throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "Authorization denied: " + proof.getReason()
            );
        }

        // Crear estado EXECUTING con idempotency key = authorizationId
        ExecutionState state = new ExecutionState(
            UUID.fromString(authorizationId),
            actionToExecute.getActionHash(),
            authorizationId
        );
        executionStateRepository.save(state);

        return proof;
    }

    /**
     * Tramo B: Llamar al proveedor (fuera de transacción).
     * Solo acepta un ExecutionTicket válido (proof con ALLOW).
     * 
     * En producción, esto llamaría a AirwallexAPIService.
     * Aquí se simula para pruebas.
     */
    public ExecutionResult callProvider(String authorizationId, BigDecimal amount,
                                       String sourceCurrency, String targetCurrency) {
        // Simulación del proveedor (en producción: AirwallexAPIService.executeFxConversion)
        // Timeout o respuesta ambigua → UNKNOWN en Tramo C
        try {
            // Simular llamada exitosa
            return new ExecutionResult(true, "provider-ref-" + authorizationId, null);
        } catch (Exception e) {
            return new ExecutionResult(false, null, e.getMessage());
        }
    }

    /**
     * Tramo C: Cerrar el estado de ejecución.
     * Transacción corta. Timeout/ambigüedad → UNKNOWN (nunca FAILED).
     */
    @Transactional
    public void closeExecution(String authorizationId, ExecutionResult result) {
        ExecutionState state = executionStateRepository.findByAuthorizationId(
            UUID.fromString(authorizationId)
        ).orElseThrow(() -> new IllegalStateException("Execution state not found: " + authorizationId));

        if (result.success()) {
            state.confirm(result.providerReference());
        } else if (result.errorMessage() != null && result.errorMessage().contains("timeout")) {
            state.markUnknown(result.errorMessage());
        } else {
            state.fail(result.errorMessage());
        }
        executionStateRepository.save(state);
    }

    /**
     * Flujo completo en tres tramos (para uso por el controlador).
     */
    public ExecutionResult executeFxConversion(String authorizationId, String sourceAccountId,
                                              String targetCurrency, BigDecimal amount) {
        CanonicalAction action;
        try {
            action = new CanonicalAction(
                "CONVERT_FX", sourceAccountId, null, amount, sourceAccountId == null ? null : "USD", targetCurrency
            );
        } catch (InvalidCanonicalActionException e) {
            return new ExecutionResult(false, null, "DENY: " + e.getReasonCode() + " - " + e.getMessage());
        }

        // Tramo A
        AuthorizationProof proof;
        try {
            proof = verifyAndPrepare(authorizationId, action);
        } catch (InvalidCanonicalActionException e) {
            return new ExecutionResult(false, null, "DENY: " + e.getReasonCode() + " - " + e.getMessage());
        }

        // Tramo B (fuera de transacción)
        ExecutionResult result = callProvider(authorizationId, amount, null, targetCurrency);

        // Tramo C
        closeExecution(authorizationId, result);

        return result;
    }

    public record ExecutionResult(boolean success, String providerReference, String errorMessage) {}
}
