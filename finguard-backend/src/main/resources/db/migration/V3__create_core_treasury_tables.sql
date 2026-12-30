-- V3__create_core_treasury_tables.sql
-- Tablas core del tesoro: accounts, transactions, fx_rates.
-- Alineado al 100 % con las entidades JPA para ddl-auto=validate.

CREATE TABLE accounts (
    id                  BIGSERIAL PRIMARY KEY,
    account_id          VARCHAR(100) UNIQUE NOT NULL,
    currency            VARCHAR(3) NOT NULL,
    current_balance     NUMERIC(19, 2) NOT NULL DEFAULT 0,
    available_balance   NUMERIC(19, 2) NOT NULL DEFAULT 0,
    reserved_balance    NUMERIC(19, 2) NOT NULL DEFAULT 0,
    currency_name       VARCHAR(200),
    is_frozen           BOOLEAN NOT NULL DEFAULT FALSE,
    created_at          TIMESTAMPTZ,
    updated_at          TIMESTAMPTZ
);

CREATE INDEX idx_accounts_account_id ON accounts (account_id);
CREATE INDEX idx_accounts_currency ON accounts (currency);
CREATE INDEX idx_accounts_is_frozen ON accounts (is_frozen);

CREATE TABLE transactions (
    id                   BIGSERIAL PRIMARY KEY,
    transaction_id       VARCHAR(100) UNIQUE NOT NULL,
    airwallex_reference_id VARCHAR(100),
    type                 VARCHAR(20) NOT NULL,
    status               VARCHAR(20) NOT NULL,
    direction            VARCHAR(10),
    amount               NUMERIC(19, 2) NOT NULL,
    currency             VARCHAR(3) NOT NULL,
    source_account_id    VARCHAR(100),
    destination_account_id VARCHAR(100),
    purpose_code         VARCHAR(20),
    description          VARCHAR(500),
    airwallex_response   TEXT,
    error_message        TEXT,
    created_at           TIMESTAMPTZ,
    updated_at           TIMESTAMPTZ
);

CREATE INDEX idx_transactions_transaction_id ON transactions (transaction_id);
CREATE INDEX idx_transactions_source_account ON transactions (source_account_id);
CREATE INDEX idx_transactions_destination_account ON transactions (destination_account_id);
CREATE INDEX idx_transactions_status ON transactions (status);
CREATE INDEX idx_transactions_type ON transactions (type);

CREATE TABLE fx_rates (
    id                 BIGSERIAL PRIMARY KEY,
    base_currency      VARCHAR(3) NOT NULL,
    quote_currency     VARCHAR(3) NOT NULL,
    rate               NUMERIC(19, 6) NOT NULL,
    airwallex_rate_id  VARCHAR(100),
    fetched_at         TIMESTAMPTZ,
    expires_at         TIMESTAMPTZ,
    CONSTRAINT uk_fx_rates_base_quote UNIQUE (base_currency, quote_currency)
);

CREATE INDEX idx_fx_rates_base_quote ON fx_rates (base_currency, quote_currency);
CREATE INDEX idx_fx_rates_expires_at ON fx_rates (expires_at);
