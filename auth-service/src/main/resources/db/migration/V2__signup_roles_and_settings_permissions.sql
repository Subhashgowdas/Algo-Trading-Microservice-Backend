-- V2: roles a new user may pick at sign-up, the Trader role, and the trading-settings permissions.

-- Offered on the sign-up page. Admin-type roles are never open: the application refuses to open a
-- role holding roles:manage or settings:defaults, and this check makes the database refuse it too
-- for the built-in Administrator.
ALTER TABLE roles ADD COLUMN open_for_signup BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE roles ADD CONSTRAINT ck_roles_admin_not_open CHECK (NOT (code = 'ROLE_ADMIN' AND open_for_signup));

INSERT INTO permissions (code, description) VALUES
    ('settings:defaults', 'Set the platform trading defaults that every trader starts from'),
    ('settings:own',      'Set one''s own trading settings on top of the defaults');

INSERT INTO roles (code, name, description, system_role, default_for_new_users, open_for_signup, created_at, updated_at) VALUES
    ('ROLE_TRADER', 'Trader', 'Trades with their own broker accounts and sets their own trading rules', TRUE, FALSE, TRUE, now(), now());

UPDATE roles SET open_for_signup = TRUE WHERE code = 'ROLE_USER';

INSERT INTO role_permissions (role_id, permission_code)
SELECT r.id, p.code
FROM roles r
JOIN permissions p ON (r.code = 'ROLE_TRADER' AND p.code IN ('broker:read', 'broker:trade', 'settings:own'))
                   OR (r.code = 'ROLE_ADMIN'  AND p.code IN ('settings:defaults', 'settings:own'))
ON CONFLICT DO NOTHING;
