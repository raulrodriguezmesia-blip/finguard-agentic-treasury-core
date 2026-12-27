-- V10__audit_incidents_executing_reconciliation.sql
-- Migración V10 ADITIVA para B04 (ADR-006).
--
-- Amplía el CHECK de audit_incidents.incident_type para admitir los incidentes
-- de reconciliación de ejecuciones EXECUTING:
--   - EXECUTING_RECONCILED  (se resolvió CONFIRMED/FAILED/UNKNOWN)
--   - EXECUTING_UNRESOLVED (sin confirmación del proveedor; escalado/revisión)
--
-- No modifica V1..V9 (checksum de Flyway). Aditivo; compatible con
-- ddl-auto=validate (AuditIncidentEntity usa String para incidentType).

ALTER TABLE audit_incidents
    DROP CONSTRAINT chk_audit_incidents_type;

ALTER TABLE audit_incidents
    ADD CONSTRAINT chk_audit_incidents_type
    CHECK (incident_type IN ('CHAIN_SERIALIZATION_EXHAUSTED',
                            'AUDIT_PERSISTENCE_FAILURE',
                            'LOCK_TIMEOUT_NO_EVIDENCE',
                            'EXECUTING_RECONCILED',
                            'EXECUTING_UNRESOLVED'));