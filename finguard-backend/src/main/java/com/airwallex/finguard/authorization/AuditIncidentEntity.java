package com.airwallex.finguard.authorization;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/**
 * Incidente operativo de auditoría (V8). Se registra cuando NO se puede emitir
 * una prueba criptográfica válida o falla la persistencia de evidencia, para
 * que el fallo-closed sea observable y duradero. No sustituye al proof: anota
 * que el proof no existió.
 */
@Entity
@Table(name = "audit_incidents")
public class AuditIncidentEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "incident_type", length = 64, nullable = false)
    private String incidentType;

    @Column(name = "authorization_id")
    private UUID authorizationId;

    @Column(name = "reason", nullable = false)
    private String reason;

    @Column(name = "detail", columnDefinition = "TEXT")
    private String detail;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AuditIncidentEntity() {}

    public AuditIncidentEntity(String incidentType, UUID authorizationId, String reason, String detail) {
        this.incidentType = incidentType;
        this.authorizationId = authorizationId;
        this.reason = reason;
        this.detail = detail;
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public String getIncidentType() { return incidentType; }
    public UUID getAuthorizationId() { return authorizationId; }
    public String getReason() { return reason; }
    public String getDetail() { return detail; }
    public Instant getCreatedAt() { return createdAt; }
}