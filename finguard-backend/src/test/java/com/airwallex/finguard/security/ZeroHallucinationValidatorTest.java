package com.airwallex.finguard.security;

import com.airwallex.finguard.model.ToolCallRequest;
import com.airwallex.finguard.model.ValidationResult;
import com.airwallex.finguard.service.security.ZeroHallucinationValidator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ZeroHallucinationValidatorTest {

    private final ZeroHallucinationValidator validator = new ZeroHallucinationValidator();

    @Test
    @DisplayName("Debe APROBAR cuando el UUID es válido, monto <= $50k y hay solvencia")
    void shouldApproveValidToolCall() {
        ToolCallRequest request = new ToolCallRequest(
                UUID.randomUUID().toString(),
                "CONVERT_FX",
                new BigDecimal("10000.00"),
                "ACC_USD_001",
                new BigDecimal("25000.00")
        );

        ValidationResult result = validator.validateToolCall(request);

        assertEquals("APPROVED", result.getStatus());
        assertFalse(result.getExecutionProof().isGuardrailTriggered());
        assertTrue(result.getExecutionProof().getValidationsPassed().contains("UUID_CHECK"));
        assertTrue(result.getExecutionProof().getValidationsPassed().contains("TX_LIMIT_CHECK"));
        assertTrue(result.getExecutionProof().getValidationsPassed().contains("SOLVENCY_CHECK"));
    }

    @Test
    @DisplayName("Debe RECHAZAR cuando el UUID es inválido o no tiene formato UUID")
    void shouldRejectInvalidUUID() {
        ToolCallRequest request = new ToolCallRequest(
                "NOT-A-VALID-UUID",
                "CONVERT_FX",
                new BigDecimal("1000.00"),
                "ACC_USD_001",
                new BigDecimal("5000.00")
        );

        ValidationResult result = validator.validateToolCall(request);

        assertEquals("REJECTED", result.getStatus());
        assertTrue(result.getExecutionProof().isGuardrailTriggered());
        assertTrue(result.getMessage().contains("Request ID inválido"));
    }

    @Test
    @DisplayName("Debe RECHAZAR cuando el monto excede el límite de política ($50,000.00)")
    void shouldRejectExceedingAmountLimit() {
        ToolCallRequest request = new ToolCallRequest(
                UUID.randomUUID().toString(),
                "TRANSFER",
                new BigDecimal("60000.00"),
                "ACC_USD_001",
                new BigDecimal("100000.00")
        );

        ValidationResult result = validator.validateToolCall(request);

        assertEquals("REJECTED", result.getStatus());
        assertTrue(result.getExecutionProof().isGuardrailTriggered());
        assertTrue(result.getMessage().contains("límite de la política"));
    }

    @Test
    @DisplayName("Debe RECHAZAR cuando el balance es insuficiente para conversión FX (Invariante de Solvencia)")
    void shouldRejectInsolventFXConversion() {
        ToolCallRequest request = new ToolCallRequest(
                UUID.randomUUID().toString(),
                "CONVERT_FX",
                new BigDecimal("15000.00"),
                "ACC_USD_001",
                new BigDecimal("5000.00") // Balance menor al monto
        );

        ValidationResult result = validator.validateToolCall(request);

        assertEquals("REJECTED", result.getStatus());
        assertTrue(result.getExecutionProof().isGuardrailTriggered());
        assertTrue(result.getMessage().contains("Balance insuficiente"));
    }
}