package com.airwallex.finguard.authorization;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Objeto de autorización ligado a una acción canónica.
 * 
 * Contiene: actionHash, policyVersion, vigencia/expiración, estado.
 * 
 * Ciclo de vida: REQUESTED → AUTHORIZED → CONSUMED / EXPIRED / REVOKED / REJECTED
 */
public class Authorization {

    private final String authorizationId;
    private final String actionHash;
    private final String policyVersion;
    private final Instant createdAt;
    private final Instant expiresAt;
    private AuthorizationState state;
    private String revokedReason;
    private String proposedBy;
    private String approvedBy;
    private Instant approvedAt;

    public Authorization(String actionHash, String policyVersion, Instant expiresAt) {
        this(UUID.randomUUID().toString(), actionHash, policyVersion, expiresAt, Instant.now(), AuthorizationState.REQUESTED);
    }

    /**
     * Constructor para reconstruir un agregado desde persistencia sin mutar
     * el invariante de inmutabilidad del flujo normal.
     * El authorizationId se proporciona explícitamente (validado no-null/blank).
     */
    public Authorization(String authorizationId, String actionHash, String policyVersion, Instant expiresAt) {
        this(authorizationId, actionHash, policyVersion, expiresAt, Instant.now(), AuthorizationState.REQUESTED);
    }

    /**
     * Constructor completo para reconstruir desde persistencia con createdAt y state.
     */
    public Authorization(String authorizationId, String actionHash, String policyVersion, Instant expiresAt,
                         Instant createdAt, AuthorizationState state) {
        this.authorizationId = Objects.requireNonNull(authorizationId, "authorizationId must not be null");
        if (authorizationId.isBlank()) {
            throw new IllegalArgumentException("authorizationId must not be blank");
        }
        this.actionHash = Objects.requireNonNull(actionHash, "actionHash must not be null");
        this.policyVersion = Objects.requireNonNull(policyVersion, "policyVersion must not be null");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        this.createdAt = createdAt != null ? createdAt : Instant.now();
        this.state = state != null ? state : AuthorizationState.REQUESTED;
    }

    /**
     * Reconstruye un agregado Authorization desde persistencia.
     * Solo para lectura/rehidratación; no muta el invariante de inmutabilidad
     * del flujo normal. El estado, proposedBy, approvedBy y approvedAt se
     * preservan tal como están en la base de datos.
     */
    public static Authorization rehydrate(String authorizationId, String actionHash, String policyVersion,
                                          Instant createdAt, Instant expiresAt, AuthorizationState state,
                                          String proposedBy, String approvedBy, Instant approvedAt) {
        Authorization auth = new Authorization(authorizationId, actionHash, policyVersion, expiresAt, createdAt, state);
        auth.proposedBy = proposedBy;
        auth.approvedBy = approvedBy;
        auth.approvedAt = approvedAt;
        return auth;
    }
    public String getAuthorizationId() { return authorizationId; }
    public String getActionHash() { return actionHash; }
    public String getPolicyVersion() { return policyVersion; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public AuthorizationState getState() { return state; }
    public String getRevokedReason() { return revokedReason; }
    public String getProposedBy() { return proposedBy; }
    public String getApprovedBy() { return approvedBy; }
    public Instant getApprovedAt() { return approvedAt; }

    public void setProposedBy(String proposedBy) { this.proposedBy = proposedBy; }
    public void setApprovedBy(String approvedBy) { this.approvedBy = approvedBy; }
    public void setApprovedAt(Instant approvedAt) { this.approvedAt = approvedAt; }

    public void authorize() {
        if (state != AuthorizationState.REQUESTED) {
            throw new IllegalStateException("Cannot authorize from state: " + state);
        }
        this.state = AuthorizationState.AUTHORIZED;
    }

    /**
     * Approve an authorization with a stable canonical identity.
     * Enforces:
     * - Only REQUESTED authorizations can be approved
     * - approvedBy must be different from proposedBy (separation of duties)
     * - approvedBy must not be null or blank
     */
    public void approve(String approverIdentity) {
        if (state != AuthorizationState.REQUESTED) {
            throw new IllegalStateException("Cannot approve from state: " + state);
        }
        if (approverIdentity == null || approverIdentity.isBlank()) {
            throw new IllegalArgumentException("Approver identity must not be null or blank");
        }
        if (approverIdentity.equals(proposedBy)) {
            throw new IllegalStateException("Self-approval not allowed: approver must differ from proposer");
        }
        this.state = AuthorizationState.AUTHORIZED;
        this.approvedBy = approverIdentity;
        this.approvedAt = Instant.now();
    }

    public void revoke(String reason) {
        if (state == AuthorizationState.CONSUMED) {
            throw new IllegalStateException("Cannot revoke a consumed authorization");
        }
        this.state = AuthorizationState.REVOKED;
        this.revokedReason = reason;
    }

    public void expire() {
        if (state == AuthorizationState.AUTHORIZED) {
            this.state = AuthorizationState.EXPIRED;
        }
    }

    public void consume() {
        if (state != AuthorizationState.AUTHORIZED) {
            throw new IllegalStateException("Cannot consume from state: " + state);
        }
        this.state = AuthorizationState.CONSUMED;
    }

    public boolean isExpired() {
        return Instant.now().isAfter(expiresAt);
    }

    public boolean isValid() {
        return state == AuthorizationState.AUTHORIZED && !isExpired();
    }
}
