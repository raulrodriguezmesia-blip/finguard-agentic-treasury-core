package com.airwallex.finguard.authorization;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Servicio de verificación de autorización en tiempo de ejecución.
 * 
 * Verifica si una autorización sigue siendo válida en el instante exacto
 * en que se intenta ejecutar la acción.
 * 
 * Invariante: Authorized at T0 == Still Authorized at T1 (validez temporal).
 */
public class AuthorizationService {

    // Almacén en memoria de autorizaciones (en producción: base de datos)
    private final Map<String, Authorization> authorizations = new ConcurrentHashMap<>();
    // Almacén de pruebas persistidas (en producción: tabla append-only)
    private final Map<String, AuthorizationProof> proofs = new ConcurrentHashMap<>();

    /**
     * Crea y autoriza una nueva autorización para una acción.
     */
    public Authorization createAuthorization(CanonicalAction action, String policyVersion, Instant expiresAt) {
        Authorization auth = new Authorization(action.getActionHash(), policyVersion, expiresAt);
        auth.authorize();
        authorizations.put(auth.getAuthorizationId(), auth);
        return auth;
    }

    /**
     * Revoca una autorización antes de la ejecución.
     */
    public void revokeAuthorization(String authorizationId, String reason) {
        Authorization auth = authorizations.get(authorizationId);
        if (auth == null) {
            throw new IllegalArgumentException("Authorization not found: " + authorizationId);
        }
        auth.revoke(reason);
    }

    /**
     * Verifica si la autorización sigue vigente en el instante de ejecución.
     * 
     * Comprueba:
     * 1. Que la autorización existe
     * 2. Que no ha sido revocada
     * 3. Que no ha expirado
     * 4. Que no ha sido consumida (uso único)
     * 5. Que el actionHash de la acción a ejecutar coincide con el autorizado
     * 
     * Persiste un AuthorizationProof con el resultado (ALLOW/DENY/ESCALATE).
     */
    public AuthorizationProof verify(String authorizationId, CanonicalAction actionToExecute) {
        Authorization auth = authorizations.get(authorizationId);

        if (auth == null) {
            AuthorizationProof proof = new AuthorizationProof(
                AuthorizationDecision.DENY,
                "Authorization not found: " + authorizationId,
                actionToExecute.getActionHash(),
                "unknown"
            );
            proofs.put(proof.getProofId(), proof);
            return proof;
        }

        // Verificar que la autorización no ha expirado
        if (auth.isExpired()) {
            auth.expire();
            AuthorizationProof proof = new AuthorizationProof(
                AuthorizationDecision.DENY,
                "Authorization expired at " + auth.getExpiresAt(),
                actionToExecute.getActionHash(),
                auth.getPolicyVersion()
            );
            proofs.put(proof.getProofId(), proof);
            return proof;
        }

        // Verificar que no ha sido revocada
        if (auth.getState() == AuthorizationState.REVOKED) {
            AuthorizationProof proof = new AuthorizationProof(
                AuthorizationDecision.DENY,
                "Authorization revoked: " + auth.getRevokedReason(),
                actionToExecute.getActionHash(),
                auth.getPolicyVersion()
            );
            proofs.put(proof.getProofId(), proof);
            return proof;
        }

        // Verificar que no ha sido consumida (uso único)
        if (auth.getState() == AuthorizationState.CONSUMED) {
            AuthorizationProof proof = new AuthorizationProof(
                AuthorizationDecision.DENY,
                "Authorization already consumed (single-use)",
                actionToExecute.getActionHash(),
                auth.getPolicyVersion()
            );
            proofs.put(proof.getProofId(), proof);
            return proof;
        }

        // Verificar que el actionHash coincide (referencial)
        if (!auth.getActionHash().equals(actionToExecute.getActionHash())) {
            AuthorizationProof proof = new AuthorizationProof(
                AuthorizationDecision.DENY,
                "Action hash mismatch: authorized=" + auth.getActionHash() +
                " but executing=" + actionToExecute.getActionHash(),
                actionToExecute.getActionHash(),
                auth.getPolicyVersion()
            );
            proofs.put(proof.getProofId(), proof);
            return proof;
        }

        // Todo válido → ALLOW y consumir
        auth.consume();
        AuthorizationProof proof = new AuthorizationProof(
            AuthorizationDecision.ALLOW,
            "Authorization valid at execution time",
            actionToExecute.getActionHash(),
            auth.getPolicyVersion()
        );
        proofs.put(proof.getProofId(), proof);
        return proof;
    }

    /**
     * Obtiene una prueba persistida por su ID.
     */
    public AuthorizationProof getProof(String proofId) {
        return proofs.get(proofId);
    }

    /**
     * Limpia todo el estado (útil para testing).
     */
    public void clearAll() {
        authorizations.clear();
        proofs.clear();
    }
}
