-- V11__authorization_approval_identity.sql
-- Migración B06.3: identidad canónica de aprobación y constraints de segregación.
--
-- Aditiva: no modifica V1..V10 (checksum de Flyway).
-- Añade columnas proposed_by y approved_by a authorizations para persistir
-- la identidad del proponente y del aprobador (derivada de issuer+subject+tenant).
-- Las columnas son nullable para compatibilidad con registros históricos.
-- No se fabrica evidencia para registros históricos (fail-closed).
--
-- Estrategia de datos históricos:
-- 1. Marcar como EXPIRED cualquier autorización AUTHORIZED sin approved_by
--    (fail-closed: no inventar aprobadores).
-- 2. Las restricciones se aplican después de la migración de datos.
--
-- Constraints:
-- 1. CHECK: si state = 'AUTHORIZED' entonces proposed_by, approved_by y approved_at
--    son NOT NULL (no se puede estar AUTHORIZED sin propuesta y aprobación).
-- 2. CHECK: approved_by IS NULL OR approved_by <> proposed_by (segregación).
-- 3. CHECK: si state = 'AUTHORIZED' entonces approved_by <> proposed_by
--    (refuerzo de segregación para AUTHORIZED).

-- Paso 0: Añadir columnas
ALTER TABLE authorizations
    ADD COLUMN proposed_by VARCHAR(512),
    ADD COLUMN approved_by VARCHAR(512),
    ADD COLUMN approved_at TIMESTAMPTZ;

-- Paso 1: Migrar datos históricos (fail-closed)
-- Marcar como EXPIRED cualquier AUTHORIZED sin evidencia de aprobación válida.
UPDATE authorizations
SET state = 'EXPIRED',
    revoked_reason = 'Historical authorization without valid approval evidence (B06.3 fail-closed)'
WHERE state = 'AUTHORIZED'
  AND (approved_by IS NULL OR approved_at IS NULL OR proposed_by IS NULL);


-- Paso 3: Constraint: AUTHORIZED requiere proposed_by, approved_by y approved_at no nulos
ALTER TABLE authorizations
    ADD CONSTRAINT chk_authorizations_authorized_requires_proposal_and_approval
    CHECK (
        state <> 'AUTHORIZED'
        OR (proposed_by IS NOT NULL
            AND approved_by IS NOT NULL
            AND approved_at IS NOT NULL)
    );

-- Paso 4: Constraint: approved_by debe ser distinto de proposed_by (cuando ambos no son null)
ALTER TABLE authorizations
    ADD CONSTRAINT chk_authorizations_approval_segregation
    CHECK (
        approved_by IS NULL
        OR proposed_by IS NULL
        OR approved_by <> proposed_by
    );

-- Paso 5: Constraint: AUTHORIZED requiere segregación (proposed_by <> approved_by)
ALTER TABLE authorizations
    ADD CONSTRAINT chk_authorizations_authorized_segregation
    CHECK (
        state <> 'AUTHORIZED'
        OR (proposed_by IS NOT NULL
            AND approved_by IS NOT NULL
            AND proposed_by <> approved_by)
    );

-- Índice para búsquedas por identidad
CREATE INDEX idx_authorizations_proposed_by ON authorizations (proposed_by);
CREATE INDEX idx_authorizations_approved_by ON authorizations (approved_by);