package com.airwallex.finguard.authorization;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Entidad JPA para persistencia de pruebas de autorización.
 * 
 * Tabla: authorization_proofs
 * APPEND-ONLY: solo INSERT, nunca UPDATE ni DELETE.
 * 
 * Incluye cadena de hashes (previousProofHash → proofHash) y firma Ed25519
 * para que un auditor externo pueda verificar la evidencia sin confiar en FinGuard.
 */
@Entity
@Table(name = "authorization_proofs")
public class AuthorizationProofEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "authorization_id", nullable = false, updatable = false)
    private UUID authorizationId;

    @Column(name = "action_hash", length = 64, nullable = false, updatable = false)
    private String actionHash;

    @Column(name = "decision", length = 16, nullable = false, updatable = false)
    @Enumerated(EnumType.STRING)
    private AuthorizationDecision decision;

    @Column(name = "reason", length = 255, nullable = false, updatable = false)
    private String reason;

    @Column(name = "policy_version", length = 64, nullable = false, updatable = false)
    private String policyVersion;

    @Column(name = "evaluated_at", nullable = false, updatable = false)
    private Instant evaluatedAt;

    @Column(name = "previous_proof_hash", length = 64, nullable = false, updatable = false)
    private String previousProofHash;

    @Column(name = "proof_hash", length = 64, nullable = false, unique = true, updatable = false)
    private String proofHash;

    @Column(name = "signature", columnDefinition = "TEXT", nullable = false, updatable = false)
    private String signature;

    @Column(name = "key_id", length = 128, nullable = false, updatable = false)
    private String keyId;

    @Column(name = "signing_alg", length = 32, nullable = false, updatable = false)
    private String signingAlg;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AuthorizationProofEntity() {}

    public AuthorizationProofEntity(UUID id, UUID authorizationId, String actionHash,
                                   AuthorizationDecision decision, String reason,
                                   String policyVersion, Instant evaluatedAt,
                                   String previousProofHash, String proofHash,
                                   String signature, String keyId, String signingAlg) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.authorizationId = Objects.requireNonNull(authorizationId, "authorizationId must not be null");
        this.actionHash = Objects.requireNonNull(actionHash, "actionHash must not be null");
        this.decision = Objects.requireNonNull(decision, "decision must not be null");
        this.reason = Objects.requireNonNull(reason, "reason must not be null");
        this.policyVersion = Objects.requireNonNull(policyVersion, "policyVersion must not be null");
        this.evaluatedAt = Objects.requireNonNull(evaluatedAt, "evaluatedAt must not be null");
        this.previousProofHash = Objects.requireNonNull(previousProofHash, "previousProofHash must not be null");
        this.proofHash = Objects.requireNonNull(proofHash, "proofHash must not be null");
        this.signature = Objects.requireNonNull(signature, "signature must not be null");
        this.keyId = Objects.requireNonNull(keyId, "keyId must not be null");
        this.signingAlg = Objects.requireNonNull(signingAlg, "signingAlg must not be null");
    }

    @PrePersist
    void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    /**
     * Payload canónico determinista para recalcular el proofHash.
     * Debe coincidir exactamente con lo que el auditor usa para verificar.
     */
    public String canonicalPayload() {
        return String.join("|",
            "v1",
            id.toString(),
            authorizationId.toString(),
            actionHash.toLowerCase(),
            decision.name(),
            escapeField(reason),
            escapeField(policyVersion),
            evaluatedAt.toString(),
            previousProofHash
        );
    }

    private static String escapeField(String value) {
        return value
            .replace("\\", "\\\\")
            .replace("|", "\\|")
            .replace("\n", "\\n")
            .replace("\r", "\\r");
    }

    // Getters
    public UUID getId() { return id; }
    public UUID getAuthorizationId() { return authorizationId; }
    public String getActionHash() { return actionHash; }
    public AuthorizationDecision getDecision() { return decision; }
    public String getReason() { return reason; }
    public String getPolicyVersion() { return policyVersion; }
    public Instant getEvaluatedAt() { return evaluatedAt; }
    public String getPreviousProofHash() { return previousProofHash; }
    public String getProofHash() { return proofHash; }
    public String getSignature() { return signature; }
    public String getKeyId() { return keyId; }
    public String getSigningAlg() { return signingAlg; }
    public Instant getCreatedAt() { return createdAt; }
}
