package com.airwallex.finguard.service;

import com.airwallex.finguard.execution.ExecutionState;
import com.airwallex.finguard.execution.ExecutionStateRepository;
import com.airwallex.finguard.model.IdempotencyKey;
import com.airwallex.finguard.repository.IdempotencyKeyRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Idempotencia durable (ADR-005 / B04), coherente con R3.
 *
 * API por operación:
 *   begin(tenant, key, requestHash) -> BEGIN / REPLAY(body) / IN_PROGRESS / CONFLICT
 *   complete(id, responseBody)      -> PROCESSING -> COMPLETED (condicional)
 *   fail(id)                       -> PROCESSING -> FAILED
 *   markUnknown(id)                -> PROCESSING -> UNKNOWN (V9 permite el status)
 *
 * La adquisición es atómica (INSERT ... ON CONFLICT DO NOTHING) dentro de una
 * transacción, evitando check-then-act. No se modifica la lógica financiera de
 * R3; esta capa solo decide/replay/estado y se coordina con el efecto.
 *
 * El vínculo con la ejecución financiera es execution_state.idempotency_key
 * (NOT NULL, inmutable, trigger V5); no se añaden columnas a idempotency_keys.
 */
@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);
    private static final long IDEMPOTENCY_TTL_HOURS = 24;

    public enum BeginResult {
        STARTED,       // se creó PROCESSING; el llamador debe ejecutar y luego complete()
        REPLAY,        // ya COMPLETED con el mismo hash; usar responseBody
        IN_PROGRESS,   // PROCESSING con el mismo hash; otro en curso
        CONFLICT       // misma clave con request_hash distinto
    }

    public record BeginOutcome(BeginResult result, UUID id, String responseBody, String existingHash) {}

    private final IdempotencyKeyRepository repository;
    private final ExecutionStateRepository executionStateRepository;

    public IdempotencyService(IdempotencyKeyRepository repository,
                              ExecutionStateRepository executionStateRepository) {
        this.repository = repository;
        this.executionStateRepository = executionStateRepository;
    }

    /**
     * Adquiere la clave de forma atómica. Debe invocarse dentro de la
     * transacción de negocio (o coordinar con outbox si el efecto no es
     * transaccional). STARTED implica que el llamador debe ejecutar y llamar
     * complete()/fail()/markUnknown().
     */
    @Transactional
    public BeginOutcome begin(String tenant, String key, String requestHash) {
        if (tenant == null || tenant.isBlank()) {
            throw new IllegalArgumentException("tenant is required");
        }
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("idempotency key is required");
        }
        if (requestHash == null || requestHash.isBlank()) {
            throw new IllegalArgumentException("requestHash is required");
        }
        cleanupExpired();

        Instant expiresAt = Instant.now().plusSeconds(IDEMPOTENCY_TTL_HOURS * 3600);
        int inserted = repository.tryInsertProcessing(tenant, key, requestHash, expiresAt);
        if (inserted == 1) {
            // Devolver el id del registro recién creado para que complete()/fail()
            // puedan transicionarlo (condicional sobre PROCESSING).
            IdempotencyKey created = repository.findByTenantIdAndIdempotencyKey(tenant, key)
                .orElseThrow(() -> new IllegalStateException("idempotency insert not visible"));
            return new BeginOutcome(BeginResult.STARTED, created.getId(), null, null);
        }

        // Ya existía: decidir por estado/hash.
        Optional<IdempotencyKey> existing =
            repository.findByTenantIdAndIdempotencyKey(tenant, key);
        if (existing.isEmpty()) {
            // Carrera: otra transacción lo borró por expiración entre el INSERT y el SELECT.
            throw new IllegalStateException("idempotency record vanished: " + key);
        }
        IdempotencyKey rec = existing.get();
        if (!rec.getRequestHash().equals(requestHash)) {
            log.warn("Idempotency conflict (same key, different hash) tenant={} key={}", tenant, key);
            return new BeginOutcome(BeginResult.CONFLICT, rec.getId(), null, rec.getRequestHash());
        }
        if ("COMPLETED".equals(rec.getStatus())) {
            return new BeginOutcome(BeginResult.REPLAY, rec.getId(), rec.getResponseBody(), rec.getRequestHash());
        }
        if ("PROCESSING".equals(rec.getStatus())) {
            return new BeginOutcome(BeginResult.IN_PROGRESS, rec.getId(), null, rec.getRequestHash());
        }
        // FAILED/UNKNOWN: no se re-ejecuta automáticamente; el llamador decide
        // (reintento controlado) o devuelve el estado previo.
        return new BeginOutcome(BeginResult.IN_PROGRESS, rec.getId(), null, rec.getRequestHash());
    }

    @Transactional
    public boolean complete(UUID id, String responseBody) {
        if (id == null) {
            return false;
        }
        int updated = repository.completeProcessing(id, responseBody);
        return updated == 1;
    }

    @Transactional
    public boolean fail(UUID id) {
        if (id == null) {
            return false;
        }
        int updated = repository.failProcessing(id);
        return updated == 1;
    }

    /** Marca PROCESSING -> UNKNOWN (proveedor ambiguo); no re-ejecutar a ciegas. */
    @Transactional
    public boolean markUnknown(UUID id) {
        if (id == null) {
            return false;
        }
        int updated = repository.markUnknownProcessing(id);
        return updated == 1;
    }

    /**
     * Reconciliación para reintentos tras reinicio/proceso caído (ADR-005/B04):
     * si la clave sigue PROCESSING y la autorización ya tiene un execution_state
     * concluido (CONFIRMED/FAILED/UNKNOWN), se completa la clave de forma
     * coherente (COMPLETED con body derivado, o FAILED/UNKNOWN) y devuelve el
     * cuerpo para REPLAY. Si no hay execution_state o sigue EXECUTING, devuelve
     * null (sigue en curso; NO re-ejecutar a ciegas).
     *
     * El vínculo es execution_state.idempotency_key == authorizationId (R3) y/o
     * la autorización consumida; no requiere columna nueva en idempotency_keys.
     */
    @Transactional
    public String reconcileProcessing(String tenant, String key, UUID authorizationId) {
        if (tenant == null || key == null || authorizationId == null) {
            return null;
        }
        IdempotencyKey rec = repository.findByTenantIdAndIdempotencyKey(tenant, key).orElse(null);
        if (rec == null || !"PROCESSING".equals(rec.getStatus())) {
            // Ya no es PROCESSING: nada que reconciliar (COMPLETED/FAILED/UNKNOWN).
            return null;
        }
        Optional<ExecutionState> stateOpt = executionStateRepository.findByAuthorizationId(authorizationId);
        if (stateOpt.isEmpty()) {
            return null; // aún sin ejecutar o en curso
        }
        ExecutionState state = stateOpt.get();
        String derived;
        String newStatus;
        switch (state.getStatus()) {
            case CONFIRMED -> {
                derived = "GATEWAY_EXECUTED|" + authorizationId + "|" + state.getProviderResponse();
                newStatus = "COMPLETED";
            }
            case FAILED -> {
                derived = "FAILED|" + authorizationId + "|" + state.getErrorMessage();
                newStatus = "FAILED";
            }
            case UNKNOWN -> {
                derived = "UNKNOWN|" + authorizationId + "|" + state.getErrorMessage();
                newStatus = "UNKNOWN";
            }
            default -> {
                return null; // EXECUTING: aún en curso
            }
        }
        // Transición condicional: solo si sigue PROCESSING (evitar sobrescritura).
        int updated = switch (newStatus) {
            case "COMPLETED" -> repository.completeProcessing(rec.getId(), derived);
            case "FAILED" -> repository.failProcessing(rec.getId());
            default -> repository.markUnknownProcessing(rec.getId());
        };
        return updated == 1 ? derived : null;
    }

    public int getRegisteredCount() {
        cleanupExpired();
        return (int) repository.count();
    }

    public void clearAll() {
        repository.deleteAll();
    }

    // ------------------------------------------------------------------
    // Compatibilidad (API anterior) para el camino /evaluate (read-only en R1).
    // Estos métodos resuelven el tenant desde el contexto de seguridad
    // (fail-closed, sin default) y usan la clave tal cual como requestHash
    // derivado. El flujo CORRECTO para efectos es begin()/complete()/fail()
    // con el hash canónico del payload (ver ADR-005).
    // ------------------------------------------------------------------

    /** Compatibilidad: ¿esta clave ya está COMPLETED para el tenant del contexto? */
    @Transactional
    public boolean isDuplicate(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return false;
        }
        String tenant = com.airwallex.finguard.security.TenantResolver.requireCurrentTenant();
        String hash = sha256Hex(requestId);
        BeginOutcome outcome = begin(tenant, requestId, hash);
        // Tratamos como duplicado si ya estaba completado (replay) o en curso.
        return outcome.result() == BeginResult.REPLAY || outcome.result() == BeginResult.IN_PROGRESS;
    }

    /**
     * Compatibilidad: registra la clave como PROCESSING (no ejecuta efecto).
     * El llamador debe ejecutar el efecto y luego llamar complete(id,...) con el
     * id devuelto en begin(); este overload solo marca INTENCIÓN (PROCESSING)
     * para preservar la compilación del flujo histórico.
     */
    @Transactional
    public void registerRequest(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return;
        }
        String tenant = com.airwallex.finguard.security.TenantResolver.requireCurrentTenant();
        begin(tenant, requestId, sha256Hex(requestId));
    }

    private void cleanupExpired() {
        repository.deleteExpired(Instant.now());
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}