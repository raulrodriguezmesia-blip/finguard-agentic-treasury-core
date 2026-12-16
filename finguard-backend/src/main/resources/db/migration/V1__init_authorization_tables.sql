-- V1__init_authorization_tables.sql
-- Authorizations and append-only authorization proofs

CREATE TABLE authorizations (
    id              UUID PRIMARY KEY,
    action_hash     CHAR(64) NOT NULL,
    policy_version  VARCHAR(64) NOT NULL,
    state           VARCHAR(20) NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    expires_at      TIMESTAMPTZ NOT NULL,
    revoked_reason  VARCHAR(500),
    consumed_at     TIMESTAMPTZ,

    CONSTRAINT chk_authorizations_state
        CHECK (state IN ('REQUESTED', 'AUTHORIZED', 'REVOKED', 'EXPIRED', 'CONSUMED')),
    CONSTRAINT chk_authorizations_action_hash_hex
        CHECK (action_hash ~ '^[0-9a-f]{64}$')
);

CREATE INDEX idx_authorizations_action_hash ON authorizations (action_hash);
CREATE INDEX idx_authorizations_state ON authorizations (state);

CREATE TABLE authorization_proofs (
    id                  UUID PRIMARY KEY,
    authorization_id    UUID NOT NULL REFERENCES authorizations(id),
    action_hash         CHAR(64) NOT NULL,
    decision            VARCHAR(16) NOT NULL,
    reason              VARCHAR(1000) NOT NULL,
    policy_version      VARCHAR(64) NOT NULL,
    evaluated_at        TIMESTAMPTZ NOT NULL,
    previous_proof_hash CHAR(64) NOT NULL,
    proof_hash          CHAR(64) NOT NULL,
    signature           TEXT NOT NULL,
    key_id              VARCHAR(128) NOT NULL,
    signing_alg         VARCHAR(32) NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    CONSTRAINT uk_authorization_proofs_proof_hash UNIQUE (proof_hash),
    CONSTRAINT chk_authorization_proofs_decision
        CHECK (decision IN ('ALLOW', 'DENY', 'ESCALATE')),
    CONSTRAINT chk_authorization_proofs_action_hash_hex
        CHECK (action_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT chk_authorization_proofs_prev_hash_valid
        CHECK (previous_proof_hash = 'GENESIS' OR previous_proof_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT chk_authorization_proofs_proof_hash_hex
        CHECK (proof_hash ~ '^[0-9a-f]{64}$')
);

CREATE INDEX idx_authorization_proofs_auth_id ON authorization_proofs (authorization_id);
CREATE INDEX idx_authorization_proofs_action_hash ON authorization_proofs (action_hash);
CREATE INDEX idx_authorization_proofs_created_at ON authorization_proofs (created_at, id);

-- Append-only enforcement: prevent UPDATE and DELETE
CREATE OR REPLACE FUNCTION prevent_authorization_proof_mutation()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'authorization_proofs is append-only: % is not allowed', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_authorization_proofs_no_update
BEFORE UPDATE ON authorization_proofs
FOR EACH ROW EXECUTE FUNCTION prevent_authorization_proof_mutation();

CREATE TRIGGER trg_authorization_proofs_no_delete
BEFORE DELETE ON authorization_proofs
FOR EACH ROW EXECUTE FUNCTION prevent_authorization_proof_mutation();

-- Idempotency keys table (replaces in-memory ConcurrentHashMap)
CREATE TABLE idempotency_keys (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           VARCHAR(64) NOT NULL DEFAULT 'default',
    idempotency_key     VARCHAR(255) NOT NULL,
    request_hash        CHAR(64) NOT NULL,
    status              VARCHAR(20) NOT NULL DEFAULT 'PROCESSING',
    response_body       TEXT,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at          TIMESTAMPTZ NOT NULL,

    CONSTRAINT uk_idempotency_keys_tenant_key UNIQUE (tenant_id, idempotency_key),
    CONSTRAINT chk_idempotency_keys_status
        CHECK (status IN ('PROCESSING', 'COMPLETED', 'FAILED'))
);

CREATE INDEX idx_idempotency_keys_expires ON idempotency_keys (expires_at);
