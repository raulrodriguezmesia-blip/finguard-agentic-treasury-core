package com.airwallex.finguard.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface ExecutionStateRepository extends JpaRepository<ExecutionState, UUID> {
    Optional<ExecutionState> findByAuthorizationId(UUID authorizationId);
    Optional<ExecutionState> findByIdempotencyKey(String idempotencyKey);
}
