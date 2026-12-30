package com.airwallex.finguard.authorization;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * Repositorio para persistencia de autorizaciones.
 * 
 * Soporta búsqueda por ID con bloqueo pesimista (SELECT ... FOR UPDATE)
 * para protección TOCTOU.
 */
@Repository
public interface AuthorizationRepository extends JpaRepository<AuthorizationEntity, UUID> {

    /**
     * Busca autorización por ID con bloqueo pesimista (SELECT ... FOR UPDATE).
     * Usado en verify() para protección contra TOCTOU.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM AuthorizationEntity a WHERE a.id = :id")
    Optional<AuthorizationEntity> findByIdWithLock(@Param("id") UUID id);

    /**
     * Busca autorizaciones por actionHash.
     */
    java.util.List<AuthorizationEntity> findByActionHash(String actionHash);
}
