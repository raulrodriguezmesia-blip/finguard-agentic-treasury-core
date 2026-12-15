package com.airwallex.finguard.authorization;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "authorizations")
public class AuthorizationEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "action_hash", length = 64, nullable = false)
    private String actionHash;

    @Column(name = "policy_version", length = 64, nullable = false)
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

    public AuthorizationEntity(UUID id, String actionHash, String policyVersion,
                              AuthorizationState state, Instant createdAt, Instant expiresAt) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.actionHash = Objects.requireNonNull(actionHash, "actionHash must not be null");
        this.policyVersion = Objects.requireNonNull(policyVersion, "policyVersion must not be null");
        this.state = Objects.requireNonNull(state, "state must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
    }

    public UUID getId() { return id; }
    public String getAuthorizationId() { return id.toString(); }
    public String getActionHash() { return actionHash; }
    public String getPolicyVersion() { return policyVersion; }
    public AuthorizationState getState() { return state; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public String getRevokedReason() { return revokedReason; }
    public Instant getConsumedAt() { return consumedAt; }

    public void setState(AuthorizationState state) { this.state = state; }
    public void setRevokedReason(String reason) { this.revokedReason = reason; }
    public void setConsumedAt(Instant consumedAt) { this.consumedAt = consumedAt; }
}
