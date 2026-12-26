-- V6__tenant_isolation_accounts.sql
-- Migración V6: aislamiento por tenant en la tabla accounts.
-- Se añade una columna tenant_id nullable.
-- Valor NULL significa "sin tenant asignado": las consultas con ámbito
-- de tenant nunca devuelven estas filas (comportamiento fail-closed).
-- No se asigna ningún valor por defecto a cuentas existentes para
-- respetar la regla "no inventar la pertenencia de cuentas históricas".
--
-- Índice para búsquedas por tenant (opcional, performance).
ALTER TABLE accounts
    ADD COLUMN tenant_id VARCHAR(64);

CREATE INDEX idx_accounts_tenant_id ON accounts (tenant_id);