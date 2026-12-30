-- V2__init_execution_state.sql
-- Execution state tracking for outbox pattern

CREATE TABLE execution_state (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    authorization_id    UUID NOT NULL REFERENCES authorizations(id),
    action_hash         CHAR(64) NOT NULL,
    status              VARCHAR(20) NOT NULL DEFAULT 'EXECUTING',
    idempotency_key     VARCHAR(255) NOT NULL,
    provider_response   TEXT,
    error_message       TEXT,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    CONSTRAINT uk_execution_state_auth_id UNIQUE (authorization_id),
    CONSTRAINT chk_execution_state_status
        CHECK (status IN ('EXECUTING', 'CONFIRMED', 'FAILED', 'UNKNOWN')),
    CONSTRAINT chk_execution_state_action_hash_hex
        CHECK (action_hash ~ '^[0-9a-f]{64}$')
);

CREATE INDEX idx_execution_state_status ON execution_state (status);
CREATE INDEX idx_execution_state_auth_id ON execution_state (authorization_id);
CREATE INDEX idx_execution_state_created_at ON execution_state (created_at);

-- Append-only: no DELETE allowed
CREATE OR REPLACE FUNCTION prevent_execution_state_delete()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'execution_state is append-only: DELETE is not allowed';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_execution_state_no_delete
BEFORE DELETE ON execution_state
FOR EACH ROW EXECUTE FUNCTION prevent_execution_state_delete();
