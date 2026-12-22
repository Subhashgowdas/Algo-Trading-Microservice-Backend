-- 19/12/26 · order-service · trading rules are set by the admin per role; no built-in values
-- Run: psql -h localhost -U postgres -d algotrade_order_db -f "order-service/scripts/SQL scripts/04_19-12-26_trading_rules_per_role.sql"
--
-- Before: one platform value per setting, else a built-in default.
-- Now:    the admin sets a value for each role (owner_type ROLE + role_code). A setting nobody set is
--         empty, and a user whose role has empty rules cannot place trades until the admin fills them in.
--         Pre-commitment is off unless the admin switches it on for a role.

-- Old platform values have no role: they go, and the admin sets them again per role.
DELETE FROM setting_values WHERE owner_type = 'PLATFORM';

ALTER TABLE setting_values ADD COLUMN role_code VARCHAR(50);   -- ROLE rows: the role it was set for, e.g. ROLE_TRADER

ALTER TABLE setting_values DROP CONSTRAINT ck_setting_values_owner;
ALTER TABLE setting_values ADD CONSTRAINT ck_setting_values_owner
    CHECK ((owner_type = 'ROLE' AND role_code IS NOT NULL AND user_id IS NULL)
        OR (owner_type = 'USER' AND user_id IS NOT NULL AND role_code IS NULL));
ALTER TABLE setting_values ADD CONSTRAINT ck_setting_values_role
    CHECK (role_code IS NULL OR role_code ~ '^ROLE_[A-Z][A-Z0-9_]{1,44}$');

-- "values of a role", oldest first.
CREATE INDEX idx_setting_values_role ON setting_values (role_code, id) WHERE role_code IS NOT NULL;

-- No built-in values any more.
ALTER TABLE setting_definitions DROP COLUMN default_value;
