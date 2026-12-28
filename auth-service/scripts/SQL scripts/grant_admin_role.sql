-- 19/12/26 · auth-service · give a registered user the Administrator role
-- Needed once for the first admin: only an Administrator can give roles on the Roles screen.
-- Register the account first, then:
-- Run: psql -h localhost -U postgres -d algotrade_auth_db -v email=you@example.com -f "auth-service/scripts/SQL scripts/grant_admin_role.sql"
-- Then sign out and sign in again: the admin screens appear in the menu under your avatar.

INSERT INTO user_roles (user_id, role_id)
SELECT u.id, r.id
FROM users u, roles r
WHERE u.email = lower(:'email')
  AND r.code = 'ROLE_ADMIN'
ON CONFLICT DO NOTHING;

-- Shows the user's roles now (no row: that email is not registered).
SELECT u.email, r.code AS role
FROM users u
JOIN user_roles ur ON ur.user_id = u.id
JOIN roles r ON r.id = ur.role_id
WHERE u.email = lower(:'email');
