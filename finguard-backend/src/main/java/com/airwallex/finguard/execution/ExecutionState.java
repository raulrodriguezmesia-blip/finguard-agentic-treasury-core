package com.airwallex.finguard.execution;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.math.BigDecimal;

/**
 * Entidad de estado de ejecución para el patrón outbox.
 * 
 * Estados: EXECUTING → CONFIRMED | FAILED | UNKNOWN
 * 
 * Timeout o respuesta ambigua → UNKNOWN (nunca FAILED).
 * Un fallo del proveedor nunca revierte el consumo ni borra EXECUTING.
 */
@Entity
@Table(name = "execution_state")
public class ExecutionState {

    public enum Status {
        EXECUTING, CONFIRMED, FAILED, UNKNOWN
    }

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "authorization_id", nullable = false, unique = true, updatable = false)
    private UUID authorizationId;

    @Column(name = "action_hash", length = 64, nullable = false, updatable = false)
    private String actionHash;

    @Column(name = "status", length = 20, nullable = false)
    @Enumerated(EnumType.STRING)
    private Status status;

    @Column(name = "idempotency_key", length = 255, nullable = false, updatable = false)
    private String idempotencyKey;

    /**
     * V7 (ADR-001): cuenta y importe asociados a la reserva. Permiten calcular
     * la reserva autoritativa por cuenta: disponible = current_balance −
     * Σ amount de execution_state EXECUTING/UNKNOWN de esa cuenta.
     * NULL implica "sin reserva vinculada" (filas históricas).
     */
    @Column(name = "source_account_id", length = 100)
    private String sourceAccountId;

    @Column(name = "amount", precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(name = "provider_response", columnDefinition = "TEXT")
    private String providerResponse;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected ExecutionState() {}

    public ExecutionState(UUID authorizationId, String actionHash, String idempotencyKey) {
        this(authorizationId, actionHash, idempotencyKey, null, null);
    }

    /**
     * Constructor con enlace de reserva (V7/ADR-001): la cuenta y el importe
     * permiten que el Tramo A reserve sin debitar y que el Tramo C débitar una vez.
     */
    public ExecutionState(UUID authorizationId, String actionHash, String idempotencyKey,
                          String sourceAccountId, BigDecimal amount) {
        this.id = UUID.randomUUID();
        this.authorizationId = authorizationId;
        this.actionHash = actionHash;
        this.status = Status.EXECUTING;
        this.idempotencyKey = idempotencyKey;
        this.sourceAccountId = sourceAccountId;
        this.amount = amount;
        this.createdAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public void confirm(String providerResponse) {
        this.status = Status.CONFIRMED;
        this.providerResponse = providerResponse;
        this.updatedAt = Instant.now();
    }

    public void fail(String errorMessage) {
        this.status = Status.FAILED;
        this.errorMessage = errorMessage;
        this.updatedAt = Instant.now();
    }

    public void markUnknown(String errorMessage) {
        this.status = Status.UNKNOWN;
        this.errorMessage = errorMessage;
        this.updatedAt = Instant.now();
    }

    // Getters
    public UUID getId() { return id; }
    public UUID getAuthorizationId() { return authorizationId; }
    public String getActionHash() { return actionHash; }
    public Status getStatus() { return status; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getSourceAccountId() { return sourceAccountId; }
    public BigDecimal getAmount() { return amount; }
    public String getProviderResponse() { return providerResponse; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
