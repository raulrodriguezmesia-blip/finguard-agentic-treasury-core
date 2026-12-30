package com.airwallex.finguard.repository;

import com.airwallex.finguard.model.IdempotencyKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, UUID> {

    Optional<IdempotencyKey> findByTenantIdAndIdempotencyKey(String tenantId, String idempotencyKey);

    /**
     * Adquisición atómica: inserta PROCESSING si la clave (tenant,key) no existe.
     * Devuelve 1 si se insertó, 0 si ya existía (ON CONFLICT DO NOTHING).
     * Esto evita el check-then-act (TOCTOU) y es la base de la unicidad a nivel BD.
     */
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO idempotency_keys
                (tenant_id, idempotency_key, request_hash, status, created_at, expires_at)
            VALUES (:tenantId, :key, :requestHash, 'PROCESSING', NOW(), :expiresAt)
            ON CONFLICT (tenant_id, idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int tryInsertProcessing(@Param("tenantId") String tenantId,
                            @Param("key") String key,
                            @Param("requestHash") String requestHash,
                            @Param("expiresAt") Instant expiresAt);

    @Modifying
    @Transactional
    @Query("UPDATE IdempotencyKey k SET k.status = 'COMPLETED', k.responseBody = :responseBody " +
           "WHERE k.id = :id AND k.status = 'PROCESSING'")
    int completeProcessing(@Param("id") UUID id, @Param("responseBody") String responseBody);

    @Modifying
    @Transactional
    @Query("UPDATE IdempotencyKey k SET k.status = 'FAILED' " +
           "WHERE k.id = :id AND k.status = 'PROCESSING'")
    int failProcessing(@Param("id") UUID id);

    @Modifying
    @Transactional
    @Query("UPDATE IdempotencyKey k SET k.status = 'UNKNOWN' " +
           "WHERE k.id = :id AND k.status = 'PROCESSING'")
    int markUnknownProcessing(@Param("id") UUID id);

    @Modifying
    @Transactional
    @Query("DELETE FROM IdempotencyKey k WHERE k.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);
}