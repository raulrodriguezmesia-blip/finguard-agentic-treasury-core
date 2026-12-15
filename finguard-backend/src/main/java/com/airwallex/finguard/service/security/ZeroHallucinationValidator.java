package com.airwallex.finguard.service.security;

import com.airwallex.finguard.model.ToolCallRequest;
import com.airwallex.finguard.model.ValidationResult;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Validador determinista de cero alucinación.
 * 
 * FAIL-CLOSED: toda regla no evaluable, dato ausente o dependencia caída
 * produce DENY con evidencia. Nunca se registra PASS sin haber evaluado.
 * 
 * Reglas:
 * 1. UUID_CHECK: requestId no nulo, canónico (lowercase v4), parseable
 * 2. TX_LIMIT_CHECK: amount no nulo, > 0, ≤ 50000.00, escala ≤ 2
 * 3. SOLVENCY_CHECK: solo si toolName == CONVERT_FX y accountBalance != null:
 *    balance >= amount. Si falta accountBalance → SKIPPED (que implica DENY).
 * 
 * Cada check devuelve PASS, FAIL o SKIPPED con motivo.
 * SKIPPED por dato ausente implica DENY (I1).
 */
@Component
public class ZeroHallucinationValidator {

    private static final BigDecimal MAX_ALLOWED_TX = new BigDecimal("50000.00");
    private static final Pattern UUID_V4_PATTERN = Pattern.compile(
        "^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$"
    );

    public ValidationResult validateToolCall(ToolCallRequest request) {
        List<String> passedChecks = new ArrayList<>();
        List<String> failedChecks = new ArrayList<>();
        List<String> skippedChecks = new ArrayList<>();

        // 1. UUID_CHECK
        if (request.getRequestId() == null || request.getRequestId().trim().isEmpty()) {
            failedChecks.add("UUID_CHECK");
            return buildRejected("REJECTED: Request ID ausente.", passedChecks, failedChecks, skippedChecks);
        }
        String requestId = request.getRequestId().trim().toLowerCase();
        if (!UUID_V4_PATTERN.matcher(requestId).matches()) {
            failedChecks.add("UUID_CHECK");
            return buildRejected("REJECTED: Request ID inválido o no canónico (se espera UUID v4 lowercase).", passedChecks, failedChecks, skippedChecks);
        }
        try {
            UUID.fromString(requestId);
        } catch (IllegalArgumentException e) {
            failedChecks.add("UUID_CHECK");
            return buildRejected("REJECTED: Request ID inválido.", passedChecks, failedChecks, skippedChecks);
        }
        passedChecks.add("UUID_CHECK");

        // 2. TX_LIMIT_CHECK
        if (request.getAmount() == null) {
            skippedChecks.add("TX_LIMIT_CHECK");
            failedChecks.add("TX_LIMIT_CHECK");
            return buildRejected("REJECTED: Amount ausente (fail-closed).", passedChecks, failedChecks, skippedChecks);
        }
        BigDecimal amount = request.getAmount();
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            failedChecks.add("TX_LIMIT_CHECK");
            return buildRejected("REJECTED: El monto debe ser mayor que cero.", passedChecks, failedChecks, skippedChecks);
        }
        if (amount.scale() > 2) {
            failedChecks.add("TX_LIMIT_CHECK");
            return buildRejected("REJECTED: El monto tiene más de 2 decimales.", passedChecks, failedChecks, skippedChecks);
        }
        if (amount.compareTo(MAX_ALLOWED_TX) > 0) {
            failedChecks.add("TX_LIMIT_CHECK");
            return buildRejected("REJECTED: El monto excede el límite de la política de tesorería.", passedChecks, failedChecks, skippedChecks);
        }
        passedChecks.add("TX_LIMIT_CHECK");

        // 3. SOLVENCY_CHECK
        if ("CONVERT_FX".equals(request.getToolName())) {
            if (request.getAccountBalance() == null) {
                skippedChecks.add("SOLVENCY_CHECK");
                failedChecks.add("SOLVENCY_CHECK");
                return buildRejected("REJECTED: Balance de cuenta ausente (fail-closed).", passedChecks, failedChecks, skippedChecks);
            }
            BigDecimal balance = request.getAccountBalance();
            if (balance.compareTo(BigDecimal.ZERO) < 0) {
                failedChecks.add("SOLVENCY_CHECK");
                return buildRejected("REJECTED: Balance negativo (estado corrupto).", passedChecks, failedChecks, skippedChecks);
            }
            if (balance.compareTo(amount) < 0) {
                failedChecks.add("SOLVENCY_CHECK");
                return buildRejected("REJECTED: Balance insuficiente para conversión FX.", passedChecks, failedChecks, skippedChecks);
            }
            passedChecks.add("SOLVENCY_CHECK");
        } else {
            // SOLVENCY_CHECK solo aplica a CONVERT_FX; para otros toolName se omite
            // pero se registra como SKIPPED (no como PASS)
            skippedChecks.add("SOLVENCY_CHECK");
        }

        return ValidationResult.approved(passedChecks);
    }

    private ValidationResult buildRejected(String reason, List<String> passedChecks,
                                          List<String> failedChecks, List<String> skippedChecks) {
        List<String> allChecks = new ArrayList<>(passedChecks);
        allChecks.addAll(failedChecks);
        allChecks.addAll(skippedChecks);
        return ValidationResult.rejected(reason, passedChecks);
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
