package com.airwallex.finguard.execution;

import com.airwallex.finguard.repository.AccountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Tramo C: cierre del estado de ejecución (transaccional, servicio dedicado).
 *
 * ADR-001:
 *  - CONFIRMED -> débito REAL atómico y condicionado (current_balance >= amount)
 *    sobre la cuenta de source_account_id, usando el importe y la cuenta ligados
 *    en la reserva (V7). Si el débito condicional no afecta fila (sin fondos),
 *    NO se confirma: se marca UNKNOWN y se deja la reserva contada (fail-closed,
 *    nunca un débito parcial).
 *  - FAILED / AMBIGUOUS -> UNKNOWN (nunca FAILED por ambigüedad); sin débito y
 *    la reserva sigue contando en el Σ (ADR-001: no se libera automáticamente).
 *
 * Este bean es separado del gateway para que la llamada vaya por proxy (no
 * autoinvocación) y la transacción sea real.
 */
@Service
public class ExecutionClosureService {

    private static final Logger log = LoggerFactory.getLogger(ExecutionClosureService.class);

    private final ExecutionStateRepository executionStateRepository;
    private final AccountRepository accountRepository;

    public ExecutionClosureService(ExecutionStateRepository executionStateRepository,
                                  AccountRepository accountRepository) {
        this.executionStateRepository = executionStateRepository;
        this.accountRepository = accountRepository;
    }

    @Transactional
    public void closeExecution(String authorizationId, TreasuryExecutionGateway.ExecutionResult result) {
        UUID authId = UUID.fromString(authorizationId);
        ExecutionState state = executionStateRepository.findByAuthorizationId(authId)
            .orElseThrow(() -> new IllegalStateException("Execution state not found: " + authorizationId));

        if (result.success()) {
            // Tramo C CONFIRMED: débito real atómico y condicionado (ADR-001).
            String accountId = state.getSourceAccountId();
            BigDecimal amount = state.getAmount();

            if (accountId == null || amount == null) {
                // Reserva sin enlace (histórica): no se puede débitar de forma
                // trazable -> fail-closed a UNKNOWN, no CONFIRMED.
                state.markUnknown("CONFIRMED without reservation linkage; debit skipped (fail-closed)");
                executionStateRepository.save(state);
                log.warn("Cierre CONFIRMED sin enlace de reserva para {}", authorizationId);
                return;
            }

            int affected = accountRepository.debitCurrentBalanceConditional(accountId, amount);
            if (affected == 0) {
                // Sin fondos para el débito: no confirmer a medias; UNKNOWN y
                // mantener la reserva contada.
                state.markUnknown("Debit failed: insufficient current balance for " + amount);
                executionStateRepository.save(state);
                log.error("Débito condicional falló (sin fondos) para {}", authorizationId);
                return;
            }

            state.confirm(result.providerReference());
            executionStateRepository.save(state);
        } else if (result.outcome() == TreasuryExecutionGateway.ExecutionOutcome.AMBIGUOUS) {
            // Timeout/ambigüedad -> UNKNOWN (nunca FAILED). Sin débito.
            state.markUnknown(result.errorMessage());
            executionStateRepository.save(state);
        } else {
            // Rechazo explícito del proveedor -> FAILED. Sin débito (no se ejecutó).
            state.fail(result.errorMessage());
            executionStateRepository.save(state);
        }
    }
}