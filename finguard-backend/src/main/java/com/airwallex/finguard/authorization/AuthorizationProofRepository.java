package com.airwallex.finguard.authorization;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Repositorio para persistencia de pruebas de autorización.
 * 
 * APPEND-ONLY: solo save(), nunca delete() ni update().
 * 
 * Soporta búsqueda por authorizationId, actionHash, y obtención del último proof
 * para encadenamiento de hashes.
 */
public interface AuthorizationProofRepository extends JpaRepository<AuthorizationProofEntity, UUID> {

    /**
     * Obtiene el último proof ordenado por createdAt desc, id desc.
     * Usado para encadenar previousProofHash.
     */
    Optional<AuthorizationProofEntity> findTopByOrderByCreatedAtDescIdDesc();

    /**
     * Busca pruebas por authorizationId, ordenadas por createdAt asc, id asc.
     */
    List<AuthorizationProofEntity> findByAuthorizationIdOrderByCreatedAtAscIdAsc(UUID authorizationId);

    /**
     * Busca pruebas por actionHash, ordenadas por createdAt asc, id asc.
     */
    List<AuthorizationProofEntity> findByActionHashOrderByCreatedAtAscIdAsc(String actionHash);
}
