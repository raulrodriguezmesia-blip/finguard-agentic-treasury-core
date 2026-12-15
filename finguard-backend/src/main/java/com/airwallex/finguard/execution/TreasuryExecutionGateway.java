package com.airwallex.finguard.execution;

import com.airwallex.finguard.authorization.AuthorizationDecision;
import com.airwallex.finguard.authorization.AuthorizationProof;
import com.airwallex.finguard.authorization.AuthorizationService;
import com.airwallex.finguard.authorization.CanonicalAction;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Puerta de salida de ejecución: ningún movimiento de dinero puede ocurrir
 * sin una decisión ALLOW de AuthorizationService.verify().
 * 
 * Invariante: Authorized Action == Executed Action (actionHash match).
 */
@Service
public class TreasuryExecutionGateway {

    private final AuthorizationService authorizationService;

    public TreasuryExecutionGateway(AuthorizationService authorizationService) {
        this.authorizationService = authorizationService;
    }

    /**
     * Verifica la autorización antes de ejecutar.
     * 
     * @param authorizationId ID de la autorización (AUTHORIZED = en cola)
     * @param actionToExecute acción canónica que se intenta ejecutar
     * @return AuthorizationProof con decision ALLOW
     * @throws ResponseStatusException si la decisión no es ALLOW
     */
    public AuthorizationProof verifyBeforeExecution(String authorizationId, CanonicalAction actionToExecute) {
        AuthorizationProof proof = authorizationService.verify(authorizationId, actionToExecute);

        if (proof.getDecision() != AuthorizationDecision.ALLOW) {
            HttpStatus status = switch (proof.getDecision()) {
                case DENY -> {
                    if (proof.getReason().contains("revoked")) yield HttpStatus.FORBIDDEN;
                    if (proof.getReason().contains("consumed")) yield HttpStatus.CONFLICT;
                    if (proof.getReason().contains("expired")) yield HttpStatus.GONE;
                    if (proof.getReason().contains("hash mismatch")) yield HttpStatus.CONFLICT;
                    yield HttpStatus.FORBIDDEN;
                }
                case ESCALATE -> HttpStatus.ACCEPTED;
                default -> HttpStatus.FORBIDDEN;
            };
            throw new ResponseStatusException(status, proof.getReason());
        }

        return proof;
    }

    /**
     * Ejecuta una conversión FX solo si la autorización es válida.
     * 
     * @param authorizationId ID de la autorización en cola
     * @param sourceAccountId cuenta origen
     * @param targetCurrency moneda destino
     * @param amount monto a convertir
     * @return resultado de la ejecución
     */
    public ExecutionResult executeFxConversion(String authorizationId, String sourceAccountId,
                                              String targetCurrency, BigDecimal amount) {
        CanonicalAction action = new CanonicalAction(
            "CONVERT_FX", sourceAccountId, null, amount, null, targetCurrency
        );

        AuthorizationProof proof = verifyBeforeExecution(authorizationId, action);

        // Si llegamos aquí, la autorización es ALLOW → ejecutar
        // (En producción, esto llamaría a ProviderGateway con el proof)
        return new ExecutionResult(true, "Execution authorized and completed", proof.getProofId());
    }

    public record ExecutionResult(boolean success, String message, String proofId) {}
}
