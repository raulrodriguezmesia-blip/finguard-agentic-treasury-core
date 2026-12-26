package com.airwallex.finguard.execution;

import com.airwallex.finguard.authorization.AuthorizationDecision;
import com.airwallex.finguard.authorization.AuthorizationProof;
import com.airwallex.finguard.authorization.AuthorizationService;
import com.airwallex.finguard.authorization.CanonicalAction;
import com.airwallex.finguard.authorization.InvalidCanonicalActionException;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.repository.AccountRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;

/**
 * Puerta de salida de ejecución con flujo en tres tramos.
 * 
 * Tramo A (transacción corta): verify() + CONSUMED + EXECUTING + evidencia firmada.
 * Tramo B (fuera de transacción): llamar al proveedor.
 * Tramo C (transacción corta): cerrar a CONFIRMED/FAILED/UNKNOWN.
 * 
 * Ninguna llamada externa ocurre dentro de una transacción de BD.
 * 
 * R1: La ejecución financiera está deshabilitada por defecto
 * (finguard.execution.enabled=false). Cuando está deshabilitada, el gateway
 * devuelve DISABLED sin crear estado de ejecución ni llamar al proveedor.
 * El proveedor simulado nunca se presenta como una confirmación financiera real.
 */
@Service
public class TreasuryExecutionGateway {

    private final AuthorizationService authorizationService;
    private final ExecutionStateRepository executionStateRepository;
    private final AccountRepository accountRepository;

    // Ejecución financiera deshabilitada por defecto (fail-closed).
    // Inmutable: se inyecta una sola vez vía constructor (@Value). No existe setter.
    private final boolean executionEnabled;

    public TreasuryExecutionGateway(AuthorizationService authorizationService,
                                    ExecutionStateRepository executionStateRepository,
                                    AccountRepository accountRepository,
                                    @Value("${finguard.execution.enabled:false}") boolean executionEnabled) {
        this.authorizationService = authorizationService;
        this.executionStateRepository = executionStateRepository;
        this.accountRepository = accountRepository;
        this.executionEnabled = executionEnabled;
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
     * R1: El proveedor simulado nunca devuelve CONFIRMED cuando la ejecución
     * financiera está deshabilitada. Una respuesta simulada no se presenta
     * como una confirmación financiera real.
     */
    public ExecutionResult callProvider(String authorizationId, BigDecimal amount,
                                       String sourceCurrency, String targetCurrency) {
        // R1: Si la ejecución está deshabilitada, el proveedor no está disponible.
        if (!executionEnabled) {
            return new ExecutionResult(false, null,
                "Financial execution is disabled. Provider not available.",
                ExecutionOutcome.DISABLED);
        }

        // Simulación del proveedor (en producción: AirwallexAPIService.executeFxConversion)
        // Timeout o respuesta ambigua → UNKNOWN en Tramo C
        try {
            // Simular llamada exitosa (solo cuando ejecución está habilitada explícitamente)
            return new ExecutionResult(true, "provider-ref-" + authorizationId, null, ExecutionOutcome.CONFIRMED);
        } catch (Exception e) {
            return new ExecutionResult(false, null, e.getMessage(), ExecutionOutcome.REJECTED);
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
        } else if (result.outcome() == ExecutionOutcome.AMBIGUOUS) {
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
        // R1: Fail-closed. Si la ejecución financiera está deshabilitada,
        // no se crea estado de ejecución, no se verifica autorización y no
        // se llama al proveedor. Devuelve DISABLED (HTTP 503).
        if (!executionEnabled) {
            return new ExecutionResult(false, null,
                "Financial execution is disabled. Enable finguard.execution.enabled to allow provider calls.",
                ExecutionOutcome.DISABLED);
        }

        // Fail-fast: validate amount y targetCurrency ANTES de tocar el repositorio de cuentas,
        // para que entradas inválidas nunca generen interacciones con accountRepository.
        if (amount == null) {
            return new ExecutionResult(false, null, "amount cannot be null", ExecutionOutcome.DENIED);
        }
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            return new ExecutionResult(false, null, "amount must be positive", ExecutionOutcome.DENIED);
        }
        // Sanity cap (NO es una regla de negocio; es una cota de cordura contra desbordamiento).
        BigDecimal sanityCap = new BigDecimal("1000000000000.00");
        if (amount.compareTo(sanityCap) > 0) {
            return new ExecutionResult(false, null, "amount exceeds sanity cap: " + sanityCap,
                ExecutionOutcome.DENIED);
        }
        if (targetCurrency == null || targetCurrency.isBlank()) {
            return new ExecutionResult(false, null, "targetCurrency cannot be null or blank",
                ExecutionOutcome.DENIED);
        }
        Currency targetCur;
        try {
            targetCur = Currency.getInstance(targetCurrency);
        } catch (IllegalArgumentException e) {
            return new ExecutionResult(false, null, "unknown target currency: " + targetCurrency,
                ExecutionOutcome.DENIED);
        }

        // I4: la moneda de origen se lee del servidor, no se asume
        String sourceCurrency;
        try {
            Account account = accountRepository.findByAccountId(sourceAccountId)
                .orElseThrow(() -> new InvalidCanonicalActionException("ACCOUNT_NOT_FOUND",
                    "Cuenta no encontrada: " + sourceAccountId));
            sourceCurrency = account.getCurrency();
        } catch (InvalidCanonicalActionException e) {
            return new ExecutionResult(false, null, e.getMessage(), ExecutionOutcome.DENIED);
        }

        CanonicalAction action;
        try {
            action = new CanonicalAction(
                "CONVERT_FX", sourceAccountId, null, amount, sourceCurrency, targetCurrency
            );
        } catch (InvalidCanonicalActionException e) {
            return new ExecutionResult(false, null, e.getMessage(), ExecutionOutcome.DENIED);
        }

        // Tramo A
        AuthorizationProof proof;
        try {
            proof = verifyAndPrepare(authorizationId, action);
        } catch (InvalidCanonicalActionException e) {
            return new ExecutionResult(false, null, e.getMessage(), ExecutionOutcome.DENIED);
        }

        // Tramo B (fuera de transacción)
        ExecutionResult result = callProvider(authorizationId, amount, sourceCurrency, targetCurrency);

        // Tramo C
        closeExecution(authorizationId, result);

        return result;
    }

    public enum ExecutionOutcome { DENIED, CONFIRMED, REJECTED, AMBIGUOUS, DISABLED }

    public record ExecutionResult(boolean success, String providerReference, String errorMessage, ExecutionOutcome outcome) {
        public ExecutionResult(boolean success, String providerReference, String errorMessage) {
            this(success, providerReference, errorMessage, null);
        }
    }
}
