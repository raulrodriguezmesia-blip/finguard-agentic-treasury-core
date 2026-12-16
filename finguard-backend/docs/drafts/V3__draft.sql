-- V3__draft.sql
-- NO-EJECUTADO: borrador de diseño para F1. No aplicar hasta que CI valide.
-- NO EDITAR V1 ni V2 (cambiarían el checksum de Flyway y romperían bases existentes).

-- 1. UNIQUE sobre previous_proof_hash para serializar la cadena de proofs.
--    Mientras la cadena sea global (sin tenant_id), el valor GENESIS aparece una sola vez.
ALTER TABLE authorization_proofs
    ADD CONSTRAINT uk_authorization_proofs_previous_proof_hash UNIQUE (previous_proof_hash);

-- 2. Hacer authorization_id nullable para poder persistir proofs de DENY sin autorización.
--    Actualmente es NOT NULL REFERENCES authorizations(id).
--    Nota: PostgreSQL no permite ALTER ... DROP NOT NULL directamente si hay datos;
--    se hace en dos pasos si es necesario. Aquí asumimos tabla vacía o compatible.
ALTER TABLE authorization_proofs
    ALTER COLUMN authorization_id DROP NOT NULL;

-- 3. Trigger de transiciones de estado en execution_state.
--    Transiciones permitidas:
--      EXECUTING → CONFIRMED | FAILED | UNKNOWN
--      UNKNOWN   → CONFIRMED | FAILED
--    Prohibido: UPDATE de authorization_id, action_hash, idempotency_key.
CREATE OR REPLACE FUNCTION validate_execution_state_transition()
RETURNS TRIGGER AS $$
BEGIN
    -- Prohibir cambios a campos inmutables
    IF OLD.authorization_id IS DISTINCT FROM NEW.authorization_id THEN
        RAISE EXCEPTION 'execution_state.authorization_id is immutable';
    END IF;
    IF OLD.action_hash IS DISTINCT FROM NEW.action_hash THEN
        RAISE EXCEPTION 'execution_state.action_hash is immutable';
    END IF;
    IF OLD.idempotency_key IS DISTINCT FROM NEW.idempotency_key THEN
        RAISE EXCEPTION 'execution_state.idempotency_key is immutable';
    END IF;

    -- Validar transiciones de estado
    IF OLD.status = 'EXECUTING' THEN
        IF NEW.status NOT IN ('CONFIRMED', 'FAILED', 'UNKNOWN') THEN
            RAISE EXCEPTION 'Invalid transition EXECUTING -> %', NEW.status;
        END IF;
    ELSIF OLD.status = 'UNKNOWN' THEN
        IF NEW.status NOT IN ('CONFIRMED', 'FAILED') THEN
            RAISE EXCEPTION 'Invalid transition UNKNOWN -> %', NEW.status;
        END IF;
    ELSIF OLD.status = 'CONFIRMED' OR OLD.status = 'FAILED' THEN
        -- Estados terminales: no permitir cambios de estado
        IF OLD.status IS DISTINCT FROM NEW.status THEN
            RAISE EXCEPTION 'Status % is terminal, cannot transition to %', OLD.status, NEW.status;
        END IF;
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_execution_state_transition
BEFORE UPDATE ON execution_state
FOR EACH ROW EXECUTE FUNCTION validate_execution_state_transition();

-- 4. Plan futuro: cuando se añada tenant_id, cambiar a:
--    ALTER TABLE authorization_proofs
--        DROP CONSTRAINT uk_authorization_proofs_previous_proof_hash,
--        ADD CONSTRAINT uk_authorization_proofs_tenant_previous UNIQUE (tenant_id, previous_proof_hash);
