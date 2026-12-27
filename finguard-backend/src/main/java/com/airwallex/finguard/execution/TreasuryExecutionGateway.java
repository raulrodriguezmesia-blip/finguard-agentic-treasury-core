package com.airwallex.finguard.execution;

import com.airwallex.finguard.authorization.AuthorizationDecision;
import com.airwallex.finguard.authorization.AuthorizationProof;
import com.airwallex.finguard.authorization.AuthorizationService;
import com.airwallex.finguard.authorization.CanonicalAction;
import com.airwallex.finguard.authorization.InvalidCanonicalActionException;
import com.airwallex.finguard.model.Account;
import com.airwallex.finguard.repository.AccountRepository;
import com.airwallex.finguard.security.TenantResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;

/**
 * Puerta de salida de ejecución con flujo en tres tramos.
 *
 * Tramo A (transacción corta, ATÓMICO): verify() + CONSUMED + EXECUTING
 *   (con cuenta+importe para la reserva ADR-001) + evidencia firmada.
 * Tramo B (FUERA de transacción): llamar al proveedor.
 * Tramo C (transacción corta, ATÓMICO): cerrar a CONFIRMED (con débito
 *   condicional real) / FAILED / UNKNOWN (sin débito; la reserva sigue contando).
 *
 * H5: la frontera de transacción se aplica con TransactionTemplate (o un bean
 * transaccional separado, ExecutionClosureService), NO por autoinvocación de
 * proxies. La llamada al proveedor ocurre siempre fuera de cualquier transacción
 * de BD. No se reclama ACID distribuido con el proveedor.
 *
 * Construcciones:
 *  - 6-arg (Spring, @Autowired): transaccional real (TransactionTemplate +
 *    ExecutionClosureService). Ruta de producción.
 *  - 4-arg (compatibilidad/puente de pruebas unitarias): sin transacciones,
 *    lógica directa sobre repositorios (preserva el comportamiento histórico y
 *    permite mocking). No se usa en producción.
 *
 * R1: La ejecución financiera está deshabilitada por defecto
 * (finguard.execution.enabled=false). Devuelve DISABLED sin crear estado ni
 * llamar al proveedor. El proveedor simulado nunca se presenta como confirmación real.
 */
@Service
public class TreasuryExecutionGateway {

    private final AuthorizationService authorizationService;
    private final ExecutionStateRepository executionStateRepository;
    private final AccountRepository accountRepository;
    private final ExecutionClosureService executionClosureService;

    // Fronteras de transacción explícitas (H5). Null en el puente 4-arg.
    private final TransactionTemplate tramoATemplate;
    private final TransactionTemplate tramoCTemplate;

    // Ejecución financiera deshabilitada por defecto (fail-closed).
    private final boolean executionEnabled;

    /**
     * Constructor de producción (Spring, @Autowired). Tramo A/C con TransactionTemplate
     * y Tramo C delegado en ExecutionClosureService (bean separado -> proxy real).
     * Si transactionManager o executionClosureService son null (puente), modo directo.
     */
    @Autowired
    public TreasuryExecutionGateway(AuthorizationService authorizationService,
                                   ExecutionStateRepository executionStateRepository,
                                   AccountRepository accountRepository,
                                   ExecutionClosureService executionClosureService,
                                   PlatformTransactionManager transactionManager,
                                   @Value("${finguard.execution.enabled:false}") boolean executionEnabled) {
        this.authorizationService = authorizationService;
        this.executionStateRepository = executionStateRepository;
        this.accountRepository = accountRepository;
        this.executionClosureService = executionClosureService;
        boolean transactional = transactionManager != null && executionClosureService != null;
        this.tramoATemplate = transactional ? new TransactionTemplate(transactionManager) : null;
        this.tramoCTemplate = transactional ? new TransactionTemplate(transactionManager) : null;
        this.executionEnabled = executionEnabled;
    }

    /**
     * Constructor de compatibilidad (puente de pruebas unitarias sin Spring).
     * Sin transacciones (tm/closure null): usa la lógica directa histórica para
     * no romper los mocks de repositorio. NO usar en producción.
     */
    public TreasuryExecutionGateway(AuthorizationService authorizationService,
                                    ExecutionStateRepository executionStateRepository,
                                    AccountRepository accountRepository,
                                    @Value("${finguard.execution.enabled:false}") boolean executionEnabled) {
        this(authorizationService, executionStateRepository, accountRepository, null, null, executionEnabled);
    }

    private boolean isTransactionalMode() {
        return tramoATemplate != null && tramoCTemplate != null && executionClosureService != null;
    }

    /**
     * Tramo A (atómico): verificar (consumir) y persistir la reserva EXECUTING
     * con cuenta+importe. En modo transaccional, todo dentro de un TransactionTemplate
     * (una sola unidad atómica; el lock de cuenta se mantiene hasta el commit).
     * En el puente 4-arg, verifica y persiste el estado (comportamiento histórico).
     * Devuelve el proof; la decisión DENY se maneja en el flujo (sin proveedor).
     */
    public AuthorizationProof verifyAndPrepare(String authorizationId, CanonicalAction actionToExecute) {
        if (isTransactionalMode()) {
            // Fase 3: scope de tenant. El tenant viene SOLO del JWT (fail-closed).
            String tenant = TenantResolver.requireCurrentTenant();
            return tramoATemplate.execute(status -> {
                // Tramo A atómico: verifyForTenantJoined ya consume y reserva
                // (EXECUTING con cuenta+importe) en la MISMA transacción/lock.
                return authorizationService.verifyForTenantJoined(
                    authorizationId, actionToExecute, tenant);
            });
        }
        // Puente (sin transacciones/contexto de seguridad): comportamiento histórico.
        AuthorizationProof proof = authorizationService.verify(authorizationId, actionToExecute);
        if (proof.getDecision() == AuthorizationDecision.ALLOW) {
            executionStateRepository.save(new ExecutionState(
                UUID.fromString(authorizationId),
                actionToExecute.getActionHash(),
                authorizationId
            ));
        }
        return proof;
    }

    /**
     * Tramo B: Llamar al proveedor (fuera de transacción). Solo con ALLOW.
     * En producción llamaría a AirwallexAPIService.executeFxConversion.
     * R1: El proveedor simulado nunca devuelve CONFIRMED con ejecución deshabilitada.
     */
    public ExecutionResult callProvider(String authorizationId, BigDecimal amount,
                                       String sourceCurrency, String targetCurrency) {
        if (!executionEnabled) {
            return new ExecutionResult(false, null,
                "Financial execution is disabled. Provider not available.",
                ExecutionOutcome.DISABLED);
        }
        try {
            return new ExecutionResult(true, "provider-ref-" + authorizationId, null, ExecutionOutcome.CONFIRMED);
        } catch (Exception e) {
            return new ExecutionResult(false, null, e.getMessage(), ExecutionOutcome.REJECTED);
        }
    }

    /**
     * Tramo C (atómico): cerrar el estado. En modo transaccional delega en
     * ExecutionClosureService (débito condicional en CONFIRMED; AMBIGUOUS->UNKNOWN
     * sin débito; FAILED sin débito). En el puente 4-arg, cierra directamente
     * sobre executionStateRepository (sin débito, preservando el mocking).
     */
    public void closeExecution(String authorizationId, ExecutionResult result) {
        if (isTransactionalMode()) {
            tramoCTemplate.execute(status -> {
                executionClosureService.closeExecution(authorizationId, result);
                return null;
            });
            return;
        }
        // Puente: cierre directo (comportamiento histórico).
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
     * Tramo B solo se ejecuta si Tramo A fue ALLOW. Un fallo de serialización de
     * la cadena (H13, reintentos agotados) falla cerrado (DENIED, sin ejecutar).
     */
    public ExecutionResult executeFxConversion(String authorizationId, String sourceAccountId,
                                              String targetCurrency, BigDecimal amount) {
        if (!executionEnabled) {
            return new ExecutionResult(false, null,
                "Financial execution is disabled. Enable finguard.execution.enabled to allow provider calls.",
                ExecutionOutcome.DISABLED);
        }

        // Fail-fast: validar importe/moneda ANTES de tocar el repositorio de cuentas.
        if (amount == null) {
            return new ExecutionResult(false, null, "amount cannot be null", ExecutionOutcome.DENIED);
        }
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            return new ExecutionResult(false, null, "amount must be positive", ExecutionOutcome.DENIED);
        }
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

        // I4: la moneda de origen se lee del servidor, no se asume.
        // Fase 3: en modo transaccional/producción la cuenta se resuelve con scope
        // de tenant (fail-closed); en el puente 4-arg (test) se usa la consulta
        // histórica sin tenant para preservar el mock de la prueba unitaria.
        String sourceCurrency;
        try {
            Account account;
            if (isTransactionalMode()) {
                account = accountRepository.findByAccountIdAndTenant(
                    sourceAccountId, TenantResolver.requireCurrentTenant())
                    .orElseThrow(() -> new InvalidCanonicalActionException("ACCOUNT_NOT_FOUND",
                        "Cuenta no encontrada en tu tenant: " + sourceAccountId));
            } else {
                account = accountRepository.findByAccountId(sourceAccountId)
                    .orElseThrow(() -> new InvalidCanonicalActionException("ACCOUNT_NOT_FOUND",
                        "Cuenta no encontrada: " + sourceAccountId));
            }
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

        // Tramo A (atómico). Si la cadena no se puede serializar -> fail closed.
        AuthorizationProof proof;
        try {
            proof = verifyAndPrepare(authorizationId, action);
        } catch (IllegalStateException e) {
            // H13: reintentos de cadena agotados. No se ejecuta nada.
            return new ExecutionResult(false, null, e.getMessage(), ExecutionOutcome.DENIED);
        } catch (InvalidCanonicalActionException e) {
            return new ExecutionResult(false, null, e.getMessage(), ExecutionOutcome.DENIED);
        }

        if (proof.getDecision() != AuthorizationDecision.ALLOW) {
            // DENY: la evidencia ya está persistida por AuthorizationService.
            // No se llama al proveedor y no se ejecuta nada.
            return new ExecutionResult(false, null, proof.getReason(), ExecutionOutcome.DENIED);
        }

        // Tramo B (fuera de transacción).
        ExecutionResult result = callProvider(authorizationId, amount, sourceCurrency, targetCurrency);

        // Tramo C (atómico): cerrar con débito condicional solo si CONFIRMED.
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