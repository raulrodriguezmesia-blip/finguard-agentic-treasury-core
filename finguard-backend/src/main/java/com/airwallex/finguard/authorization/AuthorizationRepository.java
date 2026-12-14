package com.airwallex.finguard.authorization;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * Repositorio para persistencia de autorizaciones.
 * 
 * Soporta búsqueda por ID y por actionHash.
 */
@Repository
public interface AuthorizationRepository extends JpaRepository<AuthorizationEntity, String> {

    /**
     * Busca autorizaciones por actionHash.
     * Útil para verificar si ya existe una autorización para una acción dada.
     */
    java.util.List<AuthorizationEntity> findByActionHash(String actionHash);
}
