-- 26/12/26 · broker-service · Fyers as a second broker
-- Run: psql -h localhost -U postgres -d algotrade_broker_db -v ON_ERROR_STOP=1 -f "broker-service/scripts/SQL scripts/05_26-12-26_fyers_broker.sql"
-- Needs: SQL 04. Restart broker-service after it (active brokers are cached at startup).
--
-- Fyers API v3: its login page, its API address, and what the user copies from the Fyers API dashboard. The names
-- stay apiKey and apiSecret, as for every broker; the labels are Fyers' own.

BEGIN;

INSERT INTO broker_metadata (broker_code, display_name, base_url, auth_url, credential_fields, created_at, updated_at)
VALUES (
    'FYERS',
    'Fyers API v3',
    'https://api-t1.fyers.in/api/v3',
    'https://api-t1.fyers.in/api/v3/generate-authcode',
    $json$
    [
        { "name": "apiKey",    "label": "App ID",    "secret": false, "required": true, "maxLength": 64 },
        { "name": "apiSecret", "label": "Secret ID", "secret": true,  "required": true, "maxLength": 128 }
    ]
    $json$::jsonb,
    now(),
    now()
)
ON CONFLICT (broker_code) DO NOTHING;

COMMIT;
