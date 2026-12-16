package com.airwallex.finguard.execution;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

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
        this.id = UUID.randomUUID();
        this.authorizationId = authorizationId;
        this.actionHash = actionHash;
        this.status = Status.EXECUTING;
        this.idempotencyKey = idempotencyKey;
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
    public String getProviderResponse() { return providerResponse; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
