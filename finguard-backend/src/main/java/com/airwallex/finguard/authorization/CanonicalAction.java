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
        if (sourceAccountId == null || sourceAccountId.isBlank()) {
            throw new InvalidCanonicalActionException("ACCOUNT_NULL", "sourceAccountId cannot be null or blank");
        }
        this.sourceAccountId = sourceAccountId;
        this.targetAccountId = targetAccountId;
        if (amount == null) {
            throw new InvalidCanonicalActionException("AMOUNT_NULL", "amount cannot be null");
        }
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidCanonicalActionException("AMOUNT_INVALID", "amount must be positive");
        }
        // Cota de cordura contra desbordamiento (NO es una regla de política de negocio;
        // el límite real se aplica en la política por moneda en F1/F2).
        BigDecimal sanityCap = new BigDecimal("1000000000000.00");
        if (amount.compareTo(sanityCap) > 0) {
            throw new InvalidCanonicalActionException("AMOUNT_EXCEEDS_SANITY_CAP",
                    "amount exceeds sanity cap: " + sanityCap);
        }
        if (currency == null || currency.isBlank()) {
            throw new InvalidCanonicalActionException("CURRENCY_NULL", "currency cannot be null or blank");
        }
        java.util.Currency cur;
        try {
            cur = java.util.Currency.getInstance(currency);
        } catch (IllegalArgumentException e) {
            throw new InvalidCanonicalActionException("CURRENCY_UNKNOWN", "unknown currency: " + currency);
        }
        int scale = cur.getDefaultFractionDigits();
        if (amount.scale() > scale) {
            throw new InvalidCanonicalActionException("AMOUNT_SCALE_EXCEEDED",
                    "amount has more decimal places than currency " + currency + " allows (" + scale + ")");
        }
        this.amount = amount.setScale(scale, java.math.RoundingMode.UNNECESSARY);
        this.currency = currency;
        if (targetCurrency == null || targetCurrency.isBlank()) {
            throw new InvalidCanonicalActionException("TARGET_CURRENCY_NULL", "targetCurrency cannot be null or blank");
        }
        java.util.Currency targetCur;
        try {
            targetCur = java.util.Currency.getInstance(targetCurrency);
        } catch (IllegalArgumentException e) {
            throw new InvalidCanonicalActionException("TARGET_CURRENCY_UNKNOWN", "unknown target currency: " + targetCurrency);
        }
        if (currency.equals(targetCurrency)) {
            throw new InvalidCanonicalActionException("SAME_CURRENCY",
                    "source and target currency must differ: " + currency);
        }
        this.targetCurrency = targetCurrency;
        this.tenantId = tenantId == null ? "" : tenantId;
        this.agentId = agentId == null ? "" : agentId;
        this.actionHash = computeHash();
    }

    private String computeHash() {
        // amount is already normalized to currency scale
        StringBuilder sb = new StringBuilder();
        appendField(sb, actionType);
        appendField(sb, nullSafe(sourceAccountId));
        appendField(sb, nullSafe(targetAccountId));
        appendField(sb, amount.toPlainString());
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
