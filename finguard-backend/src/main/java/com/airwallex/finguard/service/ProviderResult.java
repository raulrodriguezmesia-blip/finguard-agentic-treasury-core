package com.airwallex.finguard.service;

import java.math.BigDecimal;
import org.springframework.http.HttpStatus;

import com.airwallex.finguard.execution.ExecutionOutcome;

/**
 * Resultado estricto de conversión FX desde Airwallex.
 * Clasificación clara: 2xx / SUCCESS → CONFIRMED, 4xx → REJECTED,
 * error de servidor / timeout → AMBIGUOUS.
 */
public record ProviderResult(
        ExecutionOutcome outcome,
        boolean success,
        String referenceId,
        BigDecimal rate,
        String errorMessage
) {
    public static ProviderResult confirmed(String referenceId, BigDecimal rate) {
        return new ProviderResult(ExecutionOutcome.CONFIRMED, true, referenceId, rate, null);
    }

    public static ProviderResult rejected(String errorMessage) {
        return new ProviderResult(ExecutionOutcome.REJECTED, false, null, null, errorMessage);
    }

    public static ProviderResult ambiguous(String errorMessage) {
        return new ProviderResult(ExecutionOutcome.AMBIGUOUS, false, null, null, errorMessage);
    }

    public static ProviderResult denied(String errorMessage) {
        return new ProviderResult(ExecutionOutcome.DENIED, false, null, null, errorMessage);
    }
}