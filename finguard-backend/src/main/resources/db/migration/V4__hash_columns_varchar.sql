-- V4__hash_columns_varchar.sql
-- Convierte columnas CHAR(64) (bpchar) a VARCHAR(64) para compatibilidad
-- con Hibernate ddl-auto=validate sobre PostgreSQL.

ALTER TABLE authorizations
    ALTER COLUMN action_hash TYPE VARCHAR(64);

ALTER TABLE authorization_proofs
    ALTER COLUMN action_hash TYPE VARCHAR(64),
    ALTER COLUMN previous_proof_hash TYPE VARCHAR(64),
    ALTER COLUMN proof_hash TYPE VARCHAR(64);

ALTER TABLE execution_state
    ALTER COLUMN action_hash TYPE VARCHAR(64);

ALTER TABLE idempotency_keys
    ALTER COLUMN request_hash TYPE VARCHAR(64);
