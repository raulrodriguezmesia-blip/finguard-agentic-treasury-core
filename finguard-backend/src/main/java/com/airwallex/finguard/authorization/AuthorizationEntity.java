package com.airwallex.finguard.authorization;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Entidad JPA para persistencia de autorizaciones.
 * 
 * Tabla: authorizations
 * Append-only en el sentido de que el estado cambia pero el registro se conserva.
 * Para auditoría completa, cada cambio de estado debería generar un evento.
 */
@Entity
@Table(name = "authorizations")
public class AuthorizationEntity {

    @Id
    @Column(name = "authorization_id", length = 36, nullable = false)
    private String authorizationId;

    @Column(name = "action_hash", length = 64, nullable = false)
    private String actionHash;

    @Column(name = "policy_version", length = 50, nullable = false)
    private String policyVersion;

    @Column(name = "state", length = 20, nullable = false)
    @Enumerated(EnumType.STRING)
    private AuthorizationState state;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "revoked_reason", length = 500)
    private String revokedReason;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    protected AuthorizationEntity() {}

    public AuthorizationEntity(String authorizationId, String actionHash,
                              String policyVersion, AuthorizationState state,
                              Instant createdAt, Instant expiresAt) {
        this.authorizationId = authorizationId;
        this.actionHash = actionHash;
        this.policyVersion = policyVersion;
        this.state = state;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    // Getters
    public String getAuthorizationId() { return authorizationId; }
    public String getActionHash() { return actionHash; }
    public String getPolicyVersion() { return policyVersion; }
    public AuthorizationState getState() { return state; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public String getRevokedReason() { return revokedReason; }
    public Instant getConsumedAt() { return consumedAt; }

    // State transitions (mutables solo para JPA, la lógica vive en Authorization)
    public void setState(AuthorizationState state) { this.state = state; }
    public void setRevokedReason(String reason) { this.revokedReason = reason; }
    public void setConsumedAt(Instant consumedAt) { this.consumedAt = consumedAt; }
}
