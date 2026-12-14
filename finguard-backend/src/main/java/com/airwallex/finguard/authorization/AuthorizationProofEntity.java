package com.airwallex.finguard.authorization;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Entidad JPA para persistencia de pruebas de autorización.
 * 
 * Tabla: authorization_proofs
 * APPEND-ONLY: solo INSERT, nunca UPDATE ni DELETE.
 * Cada verificación genera un registro inmutable.
 * 
 * Para integridad completa, cada proof debería incluir:
 * - hash del proof anterior (cadena)
 * - firma Ed25519 (Fase 1.2, no implementada aquí)
 */
@Entity
@Table(name = "authorization_proofs")
public class AuthorizationProofEntity {

    @Id
    @Column(name = "proof_id", length = 36, nullable = false)
    private String proofId;

    @Column(name = "decision", length = 20, nullable = false)
    @Enumerated(EnumType.STRING)
    private AuthorizationDecision decision;

    @Column(name = "reason", length = 1000, nullable = false)
    private String reason;

    @Column(name = "action_hash", length = 64, nullable = false)
    private String actionHash;

    @Column(name = "policy_version", length = 50, nullable = false)
    private String policyVersion;

    @Column(name = "timestamp", nullable = false)
    private Instant timestamp;

    @Column(name = "authorization_id", length = 36)
    private String authorizationId;

    protected AuthorizationProofEntity() {}

    public AuthorizationProofEntity(String proofId, AuthorizationDecision decision,
                                   String reason, String actionHash,
                                   String policyVersion, Instant timestamp,
                                   String authorizationId) {
        this.proofId = proofId;
        this.decision = decision;
        this.reason = reason;
        this.actionHash = actionHash;
        this.policyVersion = policyVersion;
        this.timestamp = timestamp;
        this.authorizationId = authorizationId;
    }

    public String getProofId() { return proofId; }
    public AuthorizationDecision getDecision() { return decision; }
    public String getReason() { return reason; }
    public String getActionHash() { return actionHash; }
    public String getPolicyVersion() { return policyVersion; }
    public Instant getTimestamp() { return timestamp; }
    public String getAuthorizationId() { return authorizationId; }
}
