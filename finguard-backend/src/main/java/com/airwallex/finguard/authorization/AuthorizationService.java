package com.airwallex.finguard.authorization;

import com.airwallex.finguard.execution.ExecutionState;
import com.airwallex.finguard.execution.ExecutionStateRepository;
import com.airwallex.finguard.repository.AccountRepository;
import com.airwallex.finguard.security.CanonicalIdentity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PessimisticLockException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Servicio de verificación de autorización en tiempo de ejecución.
 *
 * Cableado a persistencia JPA, firma criptográfica y revalidación autoritativa.
 *
 * Orden de bloqueos (ADR-002): SIEMPRE cuenta primero (Account FOR UPDATE) y
 * autorización después (AuthorizationEntity FOR UPDATE). Lock timeout 3000 ms
 * (global). Al vencer se responde DENY LOCK_TIMEOUT con evidencia persistida.
 *
 * Modelo de fondos (ADR-001): Tramo A NO debita; la reserva es la fila
 * execution_state EXECUTING (con source_account_id + amount) que persiste el
 * GATEWAY en el mismo Tramo A. El saldo autoritativo es:
 *     disponible = current_balance − Σ amount(EXECUTING|UNKNOWN de la cuenta)
 * verify() nunca modifica current/availableBalance: solo consume la
 * autorización y persiste la prueba (la reserva la escribe el gateway).
 * El débito real ocurre solo en Tramo C (closeExecution, CONFIRMED).
 *
 * Cadena de proofs (ADR-003): append-only con UNIQUE(previous_proof_hash) en
 * la DB. En caso de conflicto de la cabeza, se reintenta acotado (max 3) en
 * transacción FRESCA recargando la cabeza. Falla cerrado al agotar reintentos.
 *
 * H7: autorización inexistente o ID inválido => DENY con authorization_id NULL
 * y se persiste la evidencia (FK nullable), sin lanzar antes de persistir.
 */
@Service
public class AuthorizationService {

    private static final Logger log = LoggerFactory.getLogger(AuthorizationService.class);

    /** Máximo de intentos de serialización de la cadena (ADR-003). */
    private static final int MAX_CHAIN_ATTEMPTS = 3;

    private final AuthorizationRepository authorizationRepository;
    private final AuthorizationProofRepository proofRepository;
    private final ProofCryptoService cryptoService;
    private final AccountRepository accountRepository;
    private final ExecutionStateRepository executionStateRepository;
    private final AuditIncidentRepository auditIncidentRepository;
    private final PlatformTransactionManager transactionManager;
    private final EntityManager entityManager;
    private final String keyId;

    public AuthorizationService(AuthorizationRepository authorizationRepository,
                                AuthorizationProofRepository proofRepository,
                                ProofCryptoService cryptoService,
                                AccountRepository accountRepository,
                                ExecutionStateRepository executionStateRepository,
                                AuditIncidentRepository auditIncidentRepository,
                                PlatformTransactionManager transactionManager,
                                EntityManager entityManager,
                                @Value("${finguard.crypto.ed25519.key-id:finguard-ed25519-key-1}") String keyId) {
        this.authorizationRepository = authorizationRepository;
        this.proofRepository = proofRepository;
        this.cryptoService = cryptoService;
        this.accountRepository = accountRepository;
        this.executionStateRepository = executionStateRepository;
        this.auditIncidentRepository = auditIncidentRepository;
        this.transactionManager = transactionManager;
        this.entityManager = entityManager;
        this.keyId = keyId;
    }

    /**
     * Aplica un lock_timeout LOCAL A LA TRANACCIÓN (PostgreSQL) antes de bloquear
     * filas, para que el timeout sea efectivo y no dependa de que Hibernate honre
     * la hint jakarta.persistence.lock.timeout (que no se aplica a las consultas
     * derived con @Lock en este despliegue). COMMIT/ROLLBACK restaura el valor.
     * ADR-002: 3000 ms.
     */
    private void applyTransactionLocalLockTimeout() {
        entityManager.createNativeQuery("SET LOCAL lock_timeout = '3000ms'").executeUpdate();
    }

    /**
     * Crea y persiste una nueva autorización en estado REQUESTED.
     * Sobrecarga de compatibilidad: proposedBy = null (autorización histórica).
     * Para nuevas autorizaciones, usar la sobrecarga con proposedBy.
     */
    @Transactional
    public Authorization createAuthorization(CanonicalAction action, String policyVersion, Instant expiresAt) {
        return createAuthorization(action, policyVersion, expiresAt, null);
    }

    /**
     * Crea y persiste una nueva autorización en estado REQUESTED.
     * La autorización debe ser aprobada posteriormente por una identidad
     * distinta (segregación de funciones).
     *
     * @param action la acción canónica a autorizar
     * @param policyVersion versión de la política aplicada
     * @param expiresAt fecha de expiración
     * @param proposedBy identidad canónica del proponente (issuer+subject+tenant)
     */
    @Transactional
    public Authorization createAuthorization(CanonicalAction action, String policyVersion, Instant expiresAt, String proposedBy) {
        Authorization auth = new Authorization(action.getActionHash(), policyVersion, expiresAt);
        auth.setProposedBy(proposedBy);

        AuthorizationEntity entity = new AuthorizationEntity(
            UUID.fromString(auth.getAuthorizationId()),
            action.getActionHash(),
            policyVersion,
            auth.getState(),
            auth.getCreatedAt(),
            expiresAt,
            proposedBy,
            null,  // approvedBy - null hasta aprobación
            null   // approvedAt - null hasta aprobación
        );
        authorizationRepository.save(entity);

        return auth;
    }

    /**
     * Aprueba una autorización existente en estado REQUESTED.
     * Transición atómica: REQUESTED → AUTHORIZED con identidad del aprobador.
     *
     * Enforce:
     * - Solo autorizaciones en estado REQUESTED pueden ser aprobadas
     * - El aprobador debe ser distinto del proponente (segregación)
     * - La aprobación es atómica (transacción única)
     * - La identidad del aprobador se persiste en approved_by y approved_at
     *
     * @param authorizationId ID de la autorización a aprobar
     * @param approverIdentity identidad canónica del aprobador
     * @throws IllegalStateException si la autorización no está en estado REQUESTED
     * @throws IllegalStateException si el aprobador es el mismo que el proponente
     * @throws IllegalArgumentException si la autorización no existe
     */
    @Transactional
    public Authorization approveAuthorization(String authorizationId, String approverIdentity) {
        if (approverIdentity == null || approverIdentity.isBlank()) {
            throw new IllegalArgumentException("Approver identity must not be null or blank");
        }

        UUID authId = parseUuidOrNull(authorizationId);
        if (authId == null) {
            throw new IllegalArgumentException("Invalid authorization id: " + authorizationId);
        }

        AuthorizationEntity entity = authorizationRepository.findByIdWithLock(authId)
            .orElseThrow(() -> new IllegalArgumentException("Authorization not found: " + authorizationId));

        // Verificar estado REQUESTED
        if (entity.getState() != AuthorizationState.REQUESTED) {
            throw new IllegalStateException("Cannot approve from state: " + entity.getState());
        }

        // Verificar segregación: approvedBy != proposedBy
        // Si proposedBy es nulo o vacío, rechazar (fail-closed)
        if (entity.getProposedBy() == null || entity.getProposedBy().isBlank()) {
            throw new IllegalStateException("Cannot approve authorization without persisted proposer identity (fail-closed)");
        }
        // Rechazar si la autorización está expirada
        if (Instant.now().isAfter(entity.getExpiresAt())) {
            throw new IllegalStateException("Cannot approve expired authorization");
        }
        // Cross-tenant check: el aprobador debe pertenecer al mismo tenant que el proponente
        CanonicalIdentity proposerIdentity = CanonicalIdentity.fromCanonicalString(entity.getProposedBy());
        CanonicalIdentity approverIdentityObj = CanonicalIdentity.fromCanonicalString(approverIdentity);
        if (!proposerIdentity.tenant().equals(approverIdentityObj.tenant())) {
            throw new IllegalStateException("Cross-tenant approval not allowed: approver tenant must match proposer tenant");
        }
        if (entity.getProposedBy().equals(approverIdentity)) {
            throw new IllegalStateException("Self-approval not allowed: approver must differ from proposer");
        }

        // Transición atómica: REQUESTED → AUTHORIZED
        entity.setState(AuthorizationState.AUTHORIZED);
        entity.setApprovedBy(approverIdentity);
        entity.setApprovedAt(Instant.now());
        authorizationRepository.save(entity);

        // Reconstruir objeto de dominio con el ID persistido (rehidratación, no mutación)
        Authorization auth = Authorization.rehydrate(
            entity.getId().toString(),
            entity.getActionHash(),
            entity.getPolicyVersion(),
            entity.getCreatedAt(),
            entity.getExpiresAt(),
            entity.getState(),
            entity.getProposedBy(),
            entity.getApprovedBy(),
            entity.getApprovedAt()
        );
        return auth;
    }

    /**
     * Verifica si una autorización tiene evidencia de aprobación válida.
     * Fail-closed: si no tiene approvedBy y approvedAt, no puede ejecutarse.
     */
    public boolean hasValidApproval(String authorizationId) {
        UUID authId = parseUuidOrNull(authorizationId);
        if (authId == null) return false;

        return authorizationRepository.findById(authId)
            .map(entity -> entity.getState() == AuthorizationState.AUTHORIZED
                    && entity.getApprovedBy() != null
                    && !entity.getApprovedBy().isBlank()
                    && entity.getApprovedAt() != null)
            .orElse(false);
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
     * Orquesta intentos acotados para la concurrencia de la cadena (H13):
     * cada intento corre en una transacción FRESCA; ante un conflicto de
     * unicidad de previous_proof_hash se recarga la cabeza y se reintenta.
     * Al agotar los intentos se falla cerrado (excepción; el llamador no ejecuta).
     */
    public AuthorizationProof verify(String authorizationId, CanonicalAction actionToExecute) {
        return verifyWithTenant(authorizationId, actionToExecute, null);
    }

    /**
     * Verificación acotada al tenant autenticado (ruta de producción /fx/convert).
     * La cuenta se bloquea y se autoriza con el scope (accountId, tenant), de modo
     * que una autorización de otro tenant no pueda ser ejecutada. Fail-closed.
     */
    public AuthorizationProof verifyForTenant(String authorizationId, CanonicalAction actionToExecute, String tenant) {
        return verifyWithTenant(authorizationId, actionToExecute, tenant);
    }

    private AuthorizationProof verifyWithTenant(String authorizationId, CanonicalAction actionToExecute, String tenant) {
        RuntimeException lastAttemptError = null;

        for (int attempt = 1; attempt <= MAX_CHAIN_ATTEMPTS; attempt++) {
            try {
                return attemptInFreshTransaction(authorizationId, actionToExecute, tenant);
            } catch (PessimisticLockingFailureException | QueryTimeoutException e) {
                log.warn("Lock timeout al bloquear cuenta/autorización; DENY LOCK_TIMEOUT", e);
                return denyWithLockTimeout(authorizationId, actionToExecute, parseUuidOrNull(authorizationId));
            } catch (DataIntegrityViolationException e) {
                if (isPreviousProofHashConflict(e)) {
                    lastAttemptError = e;
                    log.warn("Conflicto de cadena previous_proof_hash (intento {}/{}); reintentando con cabeza fresca",
                        attempt, MAX_CHAIN_ATTEMPTS);
                    continue;
                }
                // Fallo de persistencia de evidencia NO relacionado con la cabeza:
                // fallar-closed Y registrar incidente duradero (no fabricar proof).
                recordIncident("AUDIT_PERSISTENCE_FAILURE", parseUuidOrNull(authorizationId),
                    "Audit persistence failure: " + e.getMessage(), e.getClass().getName());
                throw e;
            }
        }

        // Agotamiento de reintentos de cadena: fail closed (sin proof) y
        // incidente duradero. El llamador no ejecuta.
        recordIncident("CHAIN_SERIALIZATION_EXHAUSTED", parseUuidOrNull(authorizationId),
            "Could not serialize proof chain after " + MAX_CHAIN_ATTEMPTS + " attempts; last: " + lastAttemptError,
            "IllegalStateException");
        throw new IllegalStateException(
            "No se pudo serializar la cadena de proofs tras " + MAX_CHAIN_ATTEMPTS +
            " intentos; última violación: " + lastAttemptError, lastAttemptError);
    }

    /**
     * Registra un incidente operativo de auditoría en una transacción NUEVA
     * (REQUIRES_NEW) para que sobreviva al rollback de la transacción de
     * verificación que falló. Es el mecanismo duradero "donde disponible"
     * para observar los fallos-closed sin fabricar pruebas criptográficas.
     * Si el propio registro falla, se loguea el error (observabilidad).
     */
    private void recordIncident(String incidentType, UUID authorizationId, String reason, String detail) {
        try {
            TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
            requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            requiresNew.execute(status -> {
                auditIncidentRepository.save(new AuditIncidentEntity(incidentType, authorizationId, reason, detail));
                return null;
            });
        } catch (RuntimeException e) {
            log.error("No se pudo registrar el incidente de auditoría {}: {}", incidentType, e.getMessage(), e);
        }
    }

    /**
     * Un intento de verificación en su propia transacción. Cada intento recarga
     * la cabeza de la cadena y re-evalúa el orden de bloqueos desde cero.
     */
    private AuthorizationProof attemptInFreshTransaction(String authorizationId, CanonicalAction action, String tenant) {
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return requiresNew.execute(status -> doVerify(authorizationId, action, tenant));
    }

    /**
     * Un único intento que se UNE a la transacción del llamador (PROPAGATION_REQUIRED),
     * con scope de tenant. Lo usa el GATEWAY en producción (Tramo A) para que el
     * lock de cuenta se mantenga hasta la inserción de EXECUTING en una sola unidad
     * atómica. El retry de cadena lo gestiona el GATEWAY re-ejecutando el tramo.
     */
    public AuthorizationProof verifyJoined(String authorizationId, CanonicalAction action) {
        return doVerify(authorizationId, action, null);
    }

    /** Variante acotada al tenant para la ruta de producción. */
    public AuthorizationProof verifyForTenantJoined(String authorizationId, CanonicalAction action, String tenant) {
        return doVerify(authorizationId, action, tenant);
    }

    private AuthorizationProof doVerify(String authorizationId, CanonicalAction actionToExecute) {
        return doVerify(authorizationId, actionToExecute, null);
    }

    /**
     * Núcleo de verificación dentro de una transacción. Orden de bloqueos
     * Account -> AuthorizationEntity (ADR-002). Maneja H7 (null/inválido).
     * Si `tenant` != null, la cuenta se bloquea y se autoriza con scope
     * (accountId, tenant) — aislamiento de tenant (fase 3). Si null, comportamiento
     * legado sin tenant.
     * En el ALLOW inserta la reserva EXECUTING con cuenta+importe (ADR-001) en la
     * MISMA transacción y bajo el mismo lock de cuenta: así la reserva queda
     * contabilizada para la siguiente verificación y se evita el sobre-gasto.
     * El GATEWAY no inserta la reserva aquí (la escribe esta ruta atómica).
     */
    private AuthorizationProof doVerify(String authorizationId, CanonicalAction actionToExecute, String tenant) {
        AuthorizationEntity auth = null;
        String policyVersion = "unknown";
        AuthorizationDecision decision;
        String reason;

        // H7: parseo defensivo. Un ID inválido NO lanza: se trata como
        // autorización inexistente y se persiste DENY con authorization_id NULL.
        UUID authId = parseUuidOrNull(authorizationId);

        // 1. Bloqueo de la CUENTA primero (ADR-002), acotado al tenant si aplica.
        //    Antes de bloquear, se fija lock_timeout LOCAL A LA TRANACCIÓN (PostgreSQL)
        //    para que el timeout sea efectivo. Si vence, se propaga y el llamador
        //    persiste DENY LOCK_TIMEOUT en una transacción separada (rollback-only).
        com.airwallex.finguard.model.Account account = null;
        if (authId != null) {
            applyTransactionLocalLockTimeout();
            if (tenant != null) {
                account = accountRepository.findByAccountIdAndTenantForUpdate(
                    actionToExecute.getSourceAccountId(), tenant).orElse(null);
            } else {
                account = accountRepository.findByAccountIdForUpdate(actionToExecute.getSourceAccountId())
                    .orElse(null);
            }
        }

        if (authId == null) {
            decision = AuthorizationDecision.DENY;
            reason = "Authorization not found (invalid authorization id): " + authorizationId;
        } else {
            auth = authorizationRepository.findByIdWithLock(authId).orElse(null);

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
                // 5b. Lifecycle: REQUESTED (no aprobada) -> DENY
                else if (auth.getState() == AuthorizationState.REQUESTED) {
                    decision = AuthorizationDecision.DENY;
                    reason = "Authorization not approved: state is REQUESTED, requires approval";
                }
                // 5c. Segregacion: AUTHORIZED sin evidencia de aprobacion valida -> DENY (fail-closed)
                // Cualquier AUTHORIZED sin approvedBy persistido (incluso legacy con proposedBy=null) falla closed
                // También falla closed si proposedBy es null o blank
                else if (auth.getState() == AuthorizationState.AUTHORIZED
                        && (auth.getProposedBy() == null || auth.getProposedBy().isBlank()
                            || auth.getApprovedBy() == null || auth.getApprovedBy().isBlank())) {
                    decision = AuthorizationDecision.DENY;
                    reason = "Authorization lacks valid approval evidence: proposedBy or approvedBy is null or blank";
                }
                // 5d. Segregacion: self-approval -> DENY (cuando proposedBy y approvedBy son no-null e iguales)
                else if (auth.getState() == AuthorizationState.AUTHORIZED
                        && auth.getProposedBy() != null
                        && auth.getApprovedBy() != null
                        && auth.getProposedBy().equals(auth.getApprovedBy())) {
                    decision = AuthorizationDecision.DENY;
                    reason = "Self-approval not allowed: approver must differ from proposer";
                }
                // 6. Autoritativo: saldo real con reserva (ADR-001) y cuenta ACTIVE
                else {
                    if (account == null) {
                        decision = AuthorizationDecision.DENY;
                        reason = "Account not found: " + actionToExecute.getSourceAccountId();
                    } else if (account.isFrozen()) {
                        decision = AuthorizationDecision.DENY;
                        reason = "Account frozen: " + actionToExecute.getSourceAccountId();
                    } else {
                        BigDecimal available = availableBalance(account);
                        if (available.compareTo(actionToExecute.getAmount()) < 0) {
                            decision = AuthorizationDecision.DENY;
                            reason = "Insufficient balance: available=" + available +
                                     " required=" + actionToExecute.getAmount();
                        } else {
                            // Todo válido -> ALLOW: consumir y RESERVAR (ADR-001).
                            // La reserva EXECUTING con cuenta+importe se escribe en la
                            // MISMA transacción y bajo el mismo lock de cuenta, por lo que
                            // queda contabilizada en el Σ para la siguiente verificación
                            // y se evita el sobre-gasto. El gateway no inserta aquí.
                            auth.setState(AuthorizationState.CONSUMED);
                            auth.setConsumedAt(Instant.now());
                            authorizationRepository.save(auth);
                            executionStateRepository.save(new ExecutionState(
                                auth.getId(),
                                actionToExecute.getActionHash(),
                                authorizationId,
                                actionToExecute.getSourceAccountId(),
                                actionToExecute.getAmount()
                            ));

                            decision = AuthorizationDecision.ALLOW;
                            reason = "Authorization valid at execution time";
                        }
                    }
                }
            }
        }

        // 7. Persistir proof firmado y encadenado (cabeza recargada en este intento).
        String previousProofHash = proofRepository.findTopByOrderByCreatedAtDescIdDesc()
            .map(AuthorizationProofEntity::getProofHash)
            .orElse(ProofCryptoService.GENESIS_HASH);

        // Truncar a microsegundos: Postgres TIMESTAMPTZ guarda micros; el Instant
        // con nanos no round-trip y el hash recalcular por el auditor no coincide.
        Instant evaluatedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        UUID proofId = UUID.randomUUID();
        // H7: authUuid NULL cuando no hay autorización (FK nullable, ADR-004).
        UUID authUuid = (auth != null) ? auth.getId() : null;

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
     * Reserva autoritativa de fondos (ADR-001):
     *   disponible = current_balance − Σ amount(EXECUTING|UNKNOWN de la cuenta)
     * No se modifica current/availableBalance aquí. La fila EXECUTING se crea
     * en el ALLOW del mismo intento, por lo que una transacción posterior
     * (bloqueada en el lock de cuenta) ya la contabiliza.
     */
    private BigDecimal availableBalance(com.airwallex.finguard.model.Account account) {
        BigDecimal reserved = executionStateRepository.sumPendingAmountByAccount(account.getAccountId());
        BigDecimal current = account.getCurrentBalance();
        BigDecimal available = current.subtract(reserved);
        // Nunca negativa por definición; el check lo compara con el importe.
        return available.compareTo(BigDecimal.ZERO) < 0 ? BigDecimal.ZERO : available;
    }

    private static UUID parseUuidOrNull(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Determina si una DataIntegrityViolationException proviene de la restricción
     * uk_authorization_proofs_previous_proof_hash (conflicto de cabeza H13).
     * Solo se reintenta ese conflicto identificado.
     */
    private static boolean isPreviousProofHashConflict(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String msg = t.getMessage();
            if (msg != null && msg.toLowerCase().contains("previous_proof_hash")) {
                return true;
            }
            if (t == t.getCause()) {
                break;
            }
        }
        return false;
    }

    /**
     * Persiste un DENY LOCK_TIMEOUT (ADR-002) en una transacción NUEVA porque la
     * transacción del intento está marcada rollback-only tras el fallo de lock.
     * Llamado por el gateway cuando verify() lanza PessimisticLockingFailureException.
     */
    public AuthorizationProof denyWithLockTimeout(String authorizationId, CanonicalAction actionToExecute) {
        return denyWithLockTimeout(authorizationId, actionToExecute, parseUuidOrNull(authorizationId));
    }

    /**
     * Persiste un DENY LOCK_TIMEOUT (ADR-002) en una transacción NUEVA porque la
     * transacción del intento está marcada rollback-only tras el fallo de lock.
     * @param authUuid UUID de la autorización cuando existe (para ligar la evidencia),
     *                 o null cuando la autorización no existe / el id es inválido.
     * Llamado por el gateway cuando verify() lanza PessimisticLockingFailureException.
     */
    public AuthorizationProof denyWithLockTimeout(String authorizationId, CanonicalAction actionToExecute, UUID authUuid) {
        try {
            TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
            requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            return requiresNew.execute(status -> {
                String previousProofHash = proofRepository.findTopByOrderByCreatedAtDescIdDesc()
                    .map(AuthorizationProofEntity::getProofHash)
                    .orElse(ProofCryptoService.GENESIS_HASH);
                Instant evaluatedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
                UUID proofId = UUID.randomUUID();
                ProofCryptoService.SignedProofMaterial signed = cryptoService.sign(
                    proofId, authUuid, actionToExecute.getActionHash(),
                    AuthorizationDecision.DENY, "LOCK_TIMEOUT: could not acquire account lock in 3000ms",
                    "unknown", evaluatedAt, previousProofHash);
                proofRepository.save(new AuthorizationProofEntity(
                    proofId, authUuid, actionToExecute.getActionHash(), AuthorizationDecision.DENY,
                    "LOCK_TIMEOUT: could not acquire account lock in 3000ms", "unknown", evaluatedAt,
                    previousProofHash, signed.proofHash(), signed.signature(), signed.keyId(),
                    signed.signingAlg()));
                return new AuthorizationProof(proofId.toString(), AuthorizationDecision.DENY,
                    "LOCK_TIMEOUT: could not acquire account lock in 3000ms",
                    actionToExecute.getActionHash(), "unknown", evaluatedAt);
            });
        } catch (RuntimeException e) {
            // No se pudo persistir la evidencia LOCK_TIMEOUT: incidente duradero y
            // fallar closed. No se fabrica ninguna prueba.
            recordIncident("LOCK_TIMEOUT_NO_EVIDENCE", parseUuidOrNull(authorizationId),
                "LOCK_TIMEOUT evidence could not be persisted: " + e.getMessage(),
                e.getClass().getName());
            throw e;
        }
    }

    /**
     * Obtiene una prueba persistida por su ID.
     */
    public AuthorizationProofEntity getProofEntity(UUID proofId) {
        return proofRepository.findById(proofId).orElse(null);
    }
}