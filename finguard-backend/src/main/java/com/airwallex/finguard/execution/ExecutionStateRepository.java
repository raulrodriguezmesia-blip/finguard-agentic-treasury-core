package com.airwallex.finguard.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ExecutionStateRepository extends JpaRepository<ExecutionState, UUID> {
    Optional<ExecutionState> findByAuthorizationId(UUID authorizationId);
    Optional<ExecutionState> findByIdempotencyKey(String idempotencyKey);

    /**
     * Ejecuciones EXECUTING obsoletas (proceso caído / sin cierre), para la
     * reconciliación del worker (ADR-006). Actualiza updated_at en el cierre.
     */
    @Query("SELECT e FROM ExecutionState e WHERE e.status = " +
           "com.airwallex.finguard.execution.ExecutionState.Status.EXECUTING " +
           "AND e.updatedAt < :threshold")
    List<ExecutionState> findStaleExecuting(@Param("threshold") Instant threshold);

    /**
     * Reserva autoritativa del ADR-001: suma de importes de execution_state
     * EXECUTING/UNKNOWN vinculados a una cuenta. Filas NULL/0 o CONFIRMED/FAILED
     * no cuentan. Sin doble conteo: la reserva se libera al pasar a CONFIRMED
     * (se debita) y se mantiene en FAILED/UNKNOWN (sin débito).
     */
    @Query("SELECT COALESCE(SUM(e.amount), 0) FROM ExecutionState e " +
           "WHERE e.sourceAccountId = :accountId " +
           "AND e.status IN (com.airwallex.finguard.execution.ExecutionState.Status.EXECUTING, " +
           "                 com.airwallex.finguard.execution.ExecutionState.Status.UNKNOWN) " +
           "AND e.amount IS NOT NULL")
    BigDecimal sumPendingAmountByAccount(@Param("accountId") String accountId);
}
