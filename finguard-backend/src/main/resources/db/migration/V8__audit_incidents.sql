-- V8__audit_incidents.sql
-- Migración V8: registro durablede incidentes operativos de auditoría.
--
-- Cubre los casos en los que NO se puede emitir una prueba criptográfica válida
-- (p. ej. agotamiento de reintentos de serialización de la cadena) o fallos de
-- persistencia de evidencia, para que la operación sea observable y fallar-closed
-- quede registrado de forma duradera, sin fabricar pruebas.
--
-- Aditiva; no modifica V1..V7 (checksum de Flyway).

CREATE TABLE audit_incidents (
    id              BIGSERIAL PRIMARY KEY,
    incident_type   VARCHAR(64) NOT NULL,
    authorization_id UUID,
    reason          TEXT NOT NULL,
    detail          TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_audit_incidents_type
        CHECK (incident_type IN ('CHAIN_SERIALIZATION_EXHAUSTED',
                                'AUDIT_PERSISTENCE_FAILURE',
                                'LOCK_TIMEOUT_NO_EVIDENCE'))
);

CREATE INDEX idx_audit_incidents_type_created ON audit_incidents (incident_type, created_at);