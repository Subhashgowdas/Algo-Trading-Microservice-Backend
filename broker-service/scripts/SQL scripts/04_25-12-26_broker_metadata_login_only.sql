-- 25/12/26 · broker-service · broker metadata keeps only what the login needs
-- Run: psql -h localhost -U postgres -d algotrade_broker_db -v ON_ERROR_STOP=1 -f "broker-service/scripts/SQL scripts/04_25-12-26_broker_metadata_login_only.sql"
--
-- Order calls moved to order-service, so nothing reads the order sections of a broker's metadata any more
-- (endpoints, capabilities, dictionary, field_rules, rate_limits). The login reads base_url and auth_url;
-- the credential form stays. Old history snapshots keep their copies; they are read without them.

BEGIN;

ALTER TABLE broker_metadata DROP CONSTRAINT IF EXISTS ck_broker_metadata_json;

ALTER TABLE broker_metadata
    DROP COLUMN IF EXISTS endpoints,
    DROP COLUMN IF EXISTS capabilities,
    DROP COLUMN IF EXISTS dictionary,
    DROP COLUMN IF EXISTS field_rules,
    DROP COLUMN IF EXISTS rate_limits;

ALTER TABLE broker_metadata ADD CONSTRAINT ck_broker_metadata_json CHECK (
    jsonb_typeof(credential_fields) = 'array' AND
    jsonb_array_length(credential_fields) > 0);

COMMENT ON TABLE broker_metadata IS
    'One row per supported broker: its login (API address, login page, credential form); ACTIVE rows are cached at startup.';

COMMIT;
