-- V7__execution_state_reservation_linkage.sql
-- Migración V7: vincular execution_state a la cuenta y al importe para poder
-- calcular la reserva autoritativa del ADR-001:
--   disponible = current_balance − Σ amount de execution_state EXECUTING/UNKNOWN
-- de esa cuenta.
--
-- Aditiva y compatible con ddl-auto=validate: las columnas son NULLables.
-- Filas históricas NULL/0 no generan reserva (backwards compatible).
-- No se modifica V1..V6 (checksum de Flyway).

ALTER TABLE execution_state
    ADD COLUMN source_account_id VARCHAR(100),
    ADD COLUMN amount NUMERIC(19, 2);

CREATE INDEX idx_execution_state_source_account_status
    ON execution_state (source_account_id, status);