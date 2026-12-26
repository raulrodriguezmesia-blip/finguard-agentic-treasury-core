package com.airwallex.finguard.authorization;

import com.airwallex.finguard.repository.AccountRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Servicio de verificación de autorización en tiempo de ejecución.
 * 
 * Cableado a persistencia JPA, firma criptográfica y revalidación autoritativa.
 * 
 * Protección TOCTOU: usa bloqueo pesimista (SELECT ... FOR UPDATE) sobre
 * AuthorizationEntity y Account para serializar el consumo.
 * 
 * Invariante: Authorized at T0 == Still Authorized at T1 (validez temporal).
 */
@Service
public class AuthorizationService {

    private final AuthorizationRepository authorizationRepository;
    private final AuthorizationProofRepository proofRepository;
    private final ProofCryptoService cryptoService;
    private final AccountRepository accountRepository;
    private final String keyId;

    public AuthorizationService(AuthorizationRepository authorizationRepository,
                                AuthorizationProofRepository proofRepository,
                                ProofCryptoService cryptoService,
                                AccountRepository accountRepository,
                                @Value("${finguard.crypto.ed25519.key-id:finguard-ed25519-key-1}") String keyId) {
        this.authorizationRepository = authorizationRepository;
        this.proofRepository = proofRepository;
        this.cryptoService = cryptoService;
        this.accountRepository = accountRepository;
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
        AuthorizationEntity entity = authorizationRepository.findByIdWithLock(UUID.fromString(authorizationId))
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
     * Invariantes en orden:
     * 1. Referencial: actionHash autorizado == actionHash ejecutado
     * 2. Temporal/lifecycle: no REVOKED, no EXPIRED, no CONSUMED
     * 3. Autoritativo: saldo real de BD >= amount, cuenta ACTIVE
     * 
     * Usa bloqueo pesimista (SELECT ... FOR UPDATE) para protección TOCTOU.
     * Persiste un AuthorizationProof firmado y encadenado en cada veredicto.
     */
    @Transactional
    public AuthorizationProof verify(String authorizationId, CanonicalAction actionToExecute) {
        // 1. Bloqueo pesimista sobre la autorización
        AuthorizationEntity auth = authorizationRepository.findByIdWithLock(UUID.fromString(authorizationId))
            .orElse(null);

        String policyVersion = "unknown";
        AuthorizationDecision decision;
        String reason;

        if (auth == null) {
            decision = AuthorizationDecision.DENY;
            reason = "Authorization not found: " + authorizationId;
        } else {
            policyVersion = auth.getPolicyVersion();

            // 2. Referencial: actionHash match
            if (!auth.getActionHash().equals(actionToExecute.getActionHash())) {
                decision = AuthorizationDecision.DENY;
                reason = "Action hash mismatch: authorized=" + auth.getActionHash() +
                         " but executing=" + actionToExecute.getActionHash();
            }
            // 3. Temporal: expiración
            else if (Instant.now().isAfter(auth.getExpiresAt())) {
                auth.setState(AuthorizationState.EXPIRED);
                authorizationRepository.save(auth);
                decision = AuthorizationDecision.DENY;
                reason = "Authorization expired at " + auth.getExpiresAt();
            }
            // 4. Lifecycle: revocación
            else if (auth.getState() == AuthorizationState.REVOKED) {
                decision = AuthorizationDecision.DENY;
                reason = "Authorization revoked: " + auth.getRevokedReason();
            }
            // 5. Lifecycle: consumo (uso único)
            else if (auth.getState() == AuthorizationState.CONSUMED) {
                decision = AuthorizationDecision.DENY;
                reason = "Authorization already consumed (single-use)";
            }
            // 6. Autoritativo: revalidación contra estado real de BD
            else {
                // Leer saldo real de la cuenta (no del llamante)
                var accountOpt = accountRepository.findByAccountId(actionToExecute.getSourceAccountId());
                if (accountOpt.isEmpty()) {
                    decision = AuthorizationDecision.DENY;
                    reason = "Account not found: " + actionToExecute.getSourceAccountId();
                } else {
                    var account = accountOpt.get();
                    if (account.isFrozen()) {
                        decision = AuthorizationDecision.DENY;
                        reason = "Account frozen: " + actionToExecute.getSourceAccountId();
                    } else if (account.getAvailableBalance().compareTo(actionToExecute.getAmount()) < 0) {
                        decision = AuthorizationDecision.DENY;
                        reason = "Insufficient balance: available=" + account.getAvailableBalance() +
                                 " required=" + actionToExecute.getAmount();
                    } else {
                        // Todo válido → ALLOW y consumir
                        auth.setState(AuthorizationState.CONSUMED);
                        auth.setConsumedAt(Instant.now());
                        authorizationRepository.save(auth);
                        decision = AuthorizationDecision.ALLOW;
                        reason = "Authorization valid at execution time";
                    }
                }
            }
        }

        // 7. Persistir proof firmado y encadenado (serializado)
        String previousProofHash = proofRepository.findTopByOrderByCreatedAtDescIdDesc()
            .map(AuthorizationProofEntity::getProofHash)
            .orElse(ProofCryptoService.GENESIS_HASH);

        // Truncar a microsegundos antes de firmar y persistir: Postgres TIMESTAMPTZ
        // almacena precisión de microsegundos, por lo que el Instant con nanosecond
        // no round-trip y el proofHash recalcular por el auditor no coincide.
        Instant evaluatedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        UUID proofId = UUID.randomUUID();
        UUID authUuid = (auth != null) ? auth.getId() : UUID.fromString(authorizationId);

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
