-- V9__idempotency_allow_unknown_status.sql
-- Migración ADITIVA para B04 (ADR-005).
--
-- El estado AMBIGUO/UNKNOWN del proveedor necesita quedar registrado de forma
-- distinta de FAILED (fallo explícito) para la política de no re-ejecución a
-- ciegas. Se amplía el CHECK de idempotency_keys.status para admitir 'UNKNOWN'
-- junto a ('PROCESSING','COMPLETED','FAILED').
--
-- No modifica V1..V8 (checksum de Flyway). Aditivo y compatible con
-- ddl-auto=validate (la entidad IdempotencyKey usa String para status).

ALTER TABLE idempotency_keys
    DROP CONSTRAINT chk_idempotency_keys_status;

ALTER TABLE idempotency_keys
    ADD CONSTRAINT chk_idempotency_keys_status
    CHECK (status IN ('PROCESSING', 'COMPLETED', 'FAILED', 'UNKNOWN'));