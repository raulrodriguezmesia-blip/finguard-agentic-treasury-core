package com.airwallex.finguard.authorization;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.UUID;

/**
 * Representación canónica de una acción propuesta.
 * 
 * El actionHash es un hash determinista (SHA-256) de los campos normalizados
 * de la acción. Garantiza que lo que se autoriza == lo que se ejecuta.
 * 
 * Invariante: Authorized Action == Executed Action (igualdad referencial).
 */
public class CanonicalAction {

    private final String actionId;
    private final String actionType;       // e.g. "CONVERT_FX", "FUND_RESERVE"
    private final String sourceAccountId;
    private final String targetAccountId;
    private final BigDecimal amount;
    private final String currency;
    private final String targetCurrency;
    private final String actionHash;

    private final String tenantId;
    private final String agentId;

    public CanonicalAction(String actionType, String sourceAccountId, String targetAccountId,
                           BigDecimal amount, String currency, String targetCurrency) {
        this(actionType, sourceAccountId, targetAccountId, amount, currency, targetCurrency, "", "");
    }

    public CanonicalAction(String actionType, String sourceAccountId, String targetAccountId,
                           BigDecimal amount, String currency, String targetCurrency,
                           String tenantId, String agentId) {
        this.actionId = UUID.randomUUID().toString();
        this.actionType = Objects.requireNonNull(actionType, "actionType cannot be null");
        this.sourceAccountId = sourceAccountId;
        this.targetAccountId = targetAccountId;
        this.amount = Objects.requireNonNull(amount, "amount cannot be null");
        this.currency = Objects.requireNonNull(currency, "currency cannot be null");
        this.targetCurrency = targetCurrency;
        this.tenantId = tenantId == null ? "" : tenantId;
        this.agentId = agentId == null ? "" : agentId;
        this.actionHash = computeHash();
    }

    private String computeHash() {
        // Normalize amount to fixed scale (currency scale, typically 2 for fiat)
        BigDecimal normalizedAmount = amount.setScale(2, java.math.RoundingMode.UNNECESSARY);
        // Length-prefixed canonical serialization to prevent field injection via separator
        StringBuilder sb = new StringBuilder();
        appendField(sb, actionType);
        appendField(sb, nullSafe(sourceAccountId));
        appendField(sb, nullSafe(targetAccountId));
        appendField(sb, normalizedAmount.toPlainString());
        appendField(sb, currency);
        appendField(sb, nullSafe(targetCurrency));
        appendField(sb, tenantId);
        appendField(sb, agentId);
        String canonical = sb.toString();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hashBytes) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 not available", e);
        }
    }

    private static void appendField(StringBuilder sb, String value) {
        sb.append(value.length()).append(':').append(value);
    }

    private String nullSafe(String s) {
        return s == null ? "" : s;
    }

    public String getActionId() { return actionId; }
    public String getActionType() { return actionType; }
    public String getSourceAccountId() { return sourceAccountId; }
    public String getTargetAccountId() { return targetAccountId; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public String getTargetCurrency() { return targetCurrency; }
    public String getActionHash() { return actionHash; }
    public String getTenantId() { return tenantId; }
    public String getAgentId() { return agentId; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        CanonicalAction that = (CanonicalAction) o;
        return Objects.equals(actionHash, that.actionHash);
    }

    @Override
    public int hashCode() {
        return Objects.hash(actionHash);
    }
}
