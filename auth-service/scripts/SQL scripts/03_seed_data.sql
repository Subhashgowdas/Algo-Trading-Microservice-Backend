-- 18/12/26 · auth-service · seed data: permissions, roles and email templates
-- Run: psql -h localhost -U postgres -d algotrade_auth_db -f "auth-service/scripts/SQL scripts/03_seed_data.sql"

-- What a role can be allowed to do (token scopes).
INSERT INTO permissions (code, description) VALUES
    ('broker:read',       'See broker accounts, portfolio, orders and market data'),
    ('broker:trade',      'Save broker credentials, log in to a broker, place orders'),
    ('broker:admin',      'Edit and publish the broker catalogue'),
    ('roles:manage',      'Create and edit roles, and assign roles to users'),
    ('settings:defaults', 'Set the platform trading defaults that every trader starts from'),
    ('settings:own',      'Set one''s own trading settings on top of the defaults');

-- Built-in roles. ROLE_USER is what a new sign-up gets; User and Trader are offered at sign-up, Admin never.
INSERT INTO roles (code, name, description, system_role, default_for_new_users, open_for_signup, created_at, updated_at) VALUES
    ('ROLE_USER',   'User',          'Trades with their own broker accounts',                                  TRUE, TRUE,  TRUE,  now(), now()),
    ('ROLE_ADMIN',  'Administrator', 'Everything a user can do, plus running the platform',                    TRUE, FALSE, FALSE, now(), now()),
    ('ROLE_TRADER', 'Trader',        'Trades with their own broker accounts and sets their own trading rules', TRUE, FALSE, TRUE,  now(), now());

-- What each role may do.
INSERT INTO role_permissions (role_id, permission_code) VALUES
    ((SELECT id FROM roles WHERE code = 'ROLE_USER'),   'broker:read'),
    ((SELECT id FROM roles WHERE code = 'ROLE_USER'),   'broker:trade'),

    ((SELECT id FROM roles WHERE code = 'ROLE_TRADER'), 'broker:read'),
    ((SELECT id FROM roles WHERE code = 'ROLE_TRADER'), 'broker:trade'),
    ((SELECT id FROM roles WHERE code = 'ROLE_TRADER'), 'settings:own'),

    ((SELECT id FROM roles WHERE code = 'ROLE_ADMIN'),  'broker:read'),
    ((SELECT id FROM roles WHERE code = 'ROLE_ADMIN'),  'broker:trade'),
    ((SELECT id FROM roles WHERE code = 'ROLE_ADMIN'),  'broker:admin'),
    ((SELECT id FROM roles WHERE code = 'ROLE_ADMIN'),  'roles:manage'),
    ((SELECT id FROM roles WHERE code = 'ROLE_ADMIN'),  'settings:defaults'),
    ((SELECT id FROM roles WHERE code = 'ROLE_ADMIN'),  'settings:own');

-- Emails: HTML with {{placeholders}}.
INSERT INTO email_templates (code, subject, body) VALUES
('REG_OTP', 'Your AlgoTrade verification code',
$html$<!DOCTYPE html>
<html>
<head><title>Verification code</title></head>
<body>
  <h2>Your verification code</h2>
  <p>Use this code to complete your registration:</p>
  <h1>{{otp}}</h1>
  <p>This code expires in {{expiryMinutes}} minutes.</p>
  <p>If you did not request it, you can ignore this email.</p>
</body>
</html>$html$),
('RESET_PWD', 'Your AlgoTrade password reset code',
$html$<!DOCTYPE html>
<html>
<head><title>Reset password</title></head>
<body>
  <h2>Password reset</h2>
  <p>Use this code to reset your password:</p>
  <h1>{{token}}</h1>
  <p>This code expires in {{expiryMinutes}} minutes.</p>
  <p>If you did not request a reset, your password is unchanged and you can ignore this email.</p>
</body>
</html>$html$);
