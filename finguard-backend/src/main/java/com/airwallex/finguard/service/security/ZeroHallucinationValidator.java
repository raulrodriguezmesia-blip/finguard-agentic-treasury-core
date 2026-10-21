package com.airwallex.finguard.service.security;

import com.airwallex.finguard.model.ToolCallRequest;
import com.airwallex.finguard.model.ValidationResult;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Component
public class ZeroHallucinationValidator {

    private static final BigDecimal MAX_ALLOWED_TX = new BigDecimal("50000.00");

    public ValidationResult validateToolCall(ToolCallRequest request) {
        List<String> passedChecks = new ArrayList<>();

        if (request.getRequestId() == null || !isValidUUID(request.getRequestId())) {
            return ValidationResult.rejected("REJECTED: Request ID inválido o ausente.", passedChecks);
        }
        passedChecks.add("UUID_CHECK");

        if (request.getAmount() != null && request.getAmount().compareTo(MAX_ALLOWED_TX) > 0) {
            return ValidationResult.rejected("REJECTED: El monto excede el límite de la política de tesorería.", passedChecks);
        }
        passedChecks.add("TX_LIMIT_CHECK");

        if ("CONVERT_FX".equals(request.getToolName())
            && request.getAccountBalance() != null
            && request.getAccountBalance().compareTo(request.getAmount()) < 0) {
            return ValidationResult.rejected("REJECTED: Balance insuficiente para conversión FX.", passedChecks);
        }
        passedChecks.add("SOLVENCY_CHECK");

        return ValidationResult.approved(passedChecks);
    }

    private boolean isValidUUID(String uuidStr) {
        try {
            UUID.fromString(uuidStr);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}