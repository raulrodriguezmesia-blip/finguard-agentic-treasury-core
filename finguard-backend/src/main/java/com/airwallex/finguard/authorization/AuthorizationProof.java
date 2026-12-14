package com.airwallex.finguard.authorization;

import java.time.Instant;

/**
 * Registro persistente del resultado de una verificación en tiempo de ejecución.
 * 
 * Se persiste tanto en ALLOW como en DENY/ESCALATE.
 * Contiene: decision, reason, actionHash, policyVersion, timestamp.
 */
public class AuthorizationProof {

    private final String proofId;
    private final AuthorizationDecision decision;
    private final String reason;
    private final String actionHash;
    private final String policyVersion;
    private final Instant timestamp;

    public AuthorizationProof(AuthorizationDecision decision, String reason,
                             String actionHash, String policyVersion) {
        this.proofId = java.util.UUID.randomUUID().toString();
        this.decision = decision;
        this.reason = reason;
        this.actionHash = actionHash;
        this.policyVersion = policyVersion;
        this.timestamp = Instant.now();
    }

    public String getProofId() { return proofId; }
    public AuthorizationDecision getDecision() { return decision; }
    public String getReason() { return reason; }
    public String getActionHash() { return actionHash; }
    public String getPolicyVersion() { return policyVersion; }
    public Instant getTimestamp() { return timestamp; }
}
