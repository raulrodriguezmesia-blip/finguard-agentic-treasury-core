package com.airwallex.finguard.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Clave de idempotencia durable (ADR-005 / B04).
 *
 * Mapea la tabla {@code idempotency_keys} creada en V1:
 *   - UNIQUE (tenant_id, idempotency_key)  -> unicidad por tenant y clave.
 *   - CHECK (status IN ('PROCESSING','COMPLETED','FAILED')).
 *
 * El flujo es:
 *   begin()      -> INSERT PROCESSING (atómico, ON CONFLICT DO NOTHING).
 *   complete()   -> UPDATE ... SET status='COMPLETED', response_body WHERE PROCESSING.
 *   fail/unknown-> UPDATE ... SET status='FAILED'/'UNKNOWN' WHERE PROCESSING.
 *
 * La clave de idempotencia de una ejecución financiera se relaciona con
 * {@code execution_state.idempotency_key} (NOT NULL, inmutable, trigger V5);
 * no se añade una columna de enlace aquí para no tocar el esquema V1–V8.
 */
@Entity
@Table(name = "idempotency_keys")
public class IdempotencyKey {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "idempotency_key", nullable = false, length = 255)
    private String idempotencyKey;

    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "response_body", columnDefinition = "TEXT")
    private String responseBody;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    public IdempotencyKey() {
    }

    public IdempotencyKey(String tenantId, String idempotencyKey, String requestHash,
                          Instant expiresAt) {
        this.tenantId = tenantId;
        this.idempotencyKey = idempotencyKey;
        this.requestHash = requestHash;
        this.status = "PROCESSING";
        this.createdAt = Instant.now();
        this.expiresAt = expiresAt;
    }

    public UUID getId() { return id; }
    public String getTenantId() { return tenantId; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getRequestHash() { return requestHash; }
    public String getStatus() { return status; }
    public String getResponseBody() { return responseBody; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }

    public void setResponseBody(String responseBody) { this.responseBody = responseBody; }
    public void setStatus(String status) { this.status = status; }
}