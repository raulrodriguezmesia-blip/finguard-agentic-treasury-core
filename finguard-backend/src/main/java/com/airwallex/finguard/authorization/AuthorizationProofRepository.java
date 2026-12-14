package com.airwallex.finguard.authorization;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * Repositorio para persistencia de pruebas de autorización.
 * 
 * APPEND-ONLY: solo save(), nunca delete() ni update().
 * 
 * Soporta búsqueda por authorizationId y por actionHash.
 */
@Repository
public interface AuthorizationProofRepository extends JpaRepository<AuthorizationProofEntity, String> {

    /**
     * Busca pruebas por authorizationId.
     */
    java.util.List<AuthorizationProofEntity> findByAuthorizationId(String authorizationId);

    /**
     * Busca pruebas por actionHash.
     */
    java.util.List<AuthorizationProofEntity> findByActionHash(String actionHash);
}
