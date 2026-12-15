package com.airwallex.finguard.authorization;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.KeyPair;
import java.time.Instant;
import java.util.UUID;

/**
 * Servicio de verificación de autorización en tiempo de ejecución.
 * 
 * Cableado a persistencia JPA y firma criptográfica (Fase 1).
 * 
 * Verifica si una autorización sigue siendo válida en el instante exacto
 * en que se intenta ejecutar la acción.
 * 
 * Invariante: Authorized at T0 == Still Authorized at T1 (validez temporal).
 */
@Service
public class AuthorizationService {

    private final AuthorizationRepository authorizationRepository;
    private final AuthorizationProofRepository proofRepository;
    private final ProofCryptoService cryptoService;
    private final String keyId;

    public AuthorizationService(AuthorizationRepository authorizationRepository,
                                AuthorizationProofRepository proofRepository,
                                ProofCryptoService cryptoService,
                                String keyId) {
        this.authorizationRepository = authorizationRepository;
        this.proofRepository = proofRepository;
        this.cryptoService = cryptoService;
        this.keyId = keyId;
    }

    /**
     * Crea y autoriza una nueva autorización para una acción.
     * Persiste en la base de datos.
     */
    @Transactional
    public Authorization createAuthorization(CanonicalAction action, String policyVersion, Instant expiresAt) {
        Authorization auth = new Authorization(action.getActionHash(), policyVersion, expiresAt);
        auth.authorize();

        AuthorizationEntity entity = new AuthorizationEntity(
            UUID.fromString(auth.getAuthorizationId()),
            action.getActionHash(),
            policyVersion,
            auth.getState(),
            auth.getCreatedAt(),
            expiresAt
        );
        authorizationRepository.save(entity);

        return auth;
    }

    /**
     * Revoca una autorización antes de la ejecución.
     * Persiste el cambio de estado.
     */
    @Transactional
    public void revokeAuthorization(String authorizationId, String reason) {
        AuthorizationEntity entity = authorizationRepository.findById(UUID.fromString(authorizationId))
            .orElseThrow(() -> new IllegalArgumentException("Authorization not found: " + authorizationId));

        if (entity.getState() == AuthorizationState.CONSUMED) {
            throw new IllegalStateException("Cannot revoke a consumed authorization");
        }
        entity.setState(AuthorizationState.REVOKED);
        entity.setRevokedReason(reason);
        authorizationRepository.save(entity);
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
     * Persiste un AuthorizationProof firmado y encadenado en cada veredicto.
     */
    @Transactional
    public AuthorizationProof verify(String authorizationId, CanonicalAction actionToExecute) {
        AuthorizationEntity auth = authorizationRepository.findById(UUID.fromString(authorizationId))
            .orElse(null);

        String policyVersion = "unknown";
        AuthorizationDecision decision;
        String reason;

        if (auth == null) {
            decision = AuthorizationDecision.DENY;
            reason = "Authorization not found: " + authorizationId;
        } else {
            policyVersion = auth.getPolicyVersion();

            // Verificar expiración
            if (Instant.now().isAfter(auth.getExpiresAt())) {
                auth.setState(AuthorizationState.EXPIRED);
                authorizationRepository.save(auth);
                decision = AuthorizationDecision.DENY;
                reason = "Authorization expired at " + auth.getExpiresAt();
            }
            // Verificar revocación
            else if (auth.getState() == AuthorizationState.REVOKED) {
                decision = AuthorizationDecision.DENY;
                reason = "Authorization revoked: " + auth.getRevokedReason();
            }
            // Verificar consumo (uso único)
            else if (auth.getState() == AuthorizationState.CONSUMED) {
                decision = AuthorizationDecision.DENY;
                reason = "Authorization already consumed (single-use)";
            }
            // Verificar hash referencial
            else if (!auth.getActionHash().equals(actionToExecute.getActionHash())) {
                decision = AuthorizationDecision.DENY;
                reason = "Action hash mismatch: authorized=" + auth.getActionHash() +
                         " but executing=" + actionToExecute.getActionHash();
            }
            // Todo válido → ALLOW y consumir
            else {
                auth.setState(AuthorizationState.CONSUMED);
                auth.setConsumedAt(Instant.now());
                authorizationRepository.save(auth);
                decision = AuthorizationDecision.ALLOW;
                reason = "Authorization valid at execution time";
            }
        }

        // Persistir proof firmado y encadenado
        String previousProofHash = proofRepository.findTopByOrderByCreatedAtDescIdDesc()
            .map(AuthorizationProofEntity::getProofHash)
            .orElse(ProofCryptoService.GENESIS_HASH);

        Instant evaluatedAt = Instant.now();
        UUID proofId = UUID.randomUUID();
        UUID authUuid = auth != null ? auth.getAuthorizationId() : UUID.fromString(authorizationId);

        ProofCryptoService.SignedProofMaterial signed = cryptoService.sign(
            proofId,
            authUuid,
            actionToExecute.getActionHash(),
            decision,
            reason,
            policyVersion,
            evaluatedAt,
            previousProofHash
        );

        AuthorizationProofEntity proofEntity = new AuthorizationProofEntity(
            proofId,
            authUuid,
            actionToExecute.getActionHash(),
            decision,
            reason,
            policyVersion,
            evaluatedAt,
            previousProofHash,
            signed.proofHash(),
            signed.signature(),
            signed.keyId(),
            signed.signingAlg()
        );
        proofRepository.save(proofEntity);

        // Construir el objeto de dominio para retornar
        return new AuthorizationProof(proofId.toString(), decision, reason,
                                     actionToExecute.getActionHash(), policyVersion, evaluatedAt);
    }

    /**
     * Obtiene una prueba persistida por su ID.
     */
    public AuthorizationProofEntity getProofEntity(UUID proofId) {
        return proofRepository.findById(proofId).orElse(null);
    }
}
