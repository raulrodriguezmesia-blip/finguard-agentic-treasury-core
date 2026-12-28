package com.airwallex.finguard.execution;

/**
 * Outcomes for financial execution operations.
 * Used by ProviderResult to classify the result of provider calls.
 */
public enum ExecutionOutcome {
    DENIED,
    CONFIRMED,
    REJECTED,
    AMBIGUOUS,
    DISABLED
}