-- 23/12/26 · auth-service · reset two-factor sign-in for a user who lost their authenticator and backup codes
-- Removes the authenticator, the backup codes and every trusted browser. At the next sign-in the
-- user sets up two-factor again (when app.two-factor.required is true).
-- Confirm who is asking first: this removes the second factor from the account.
-- Run: psql -h localhost -U postgres -d algotrade_auth_db -v email=user@example.com -f "auth-service/scripts/SQL scripts/reset_two_factor.sql"

BEGIN;

DELETE FROM user_two_factor
WHERE fk_user_id = (SELECT id FROM users WHERE email = lower(:'email'));

DELETE FROM two_factor_backup_codes
WHERE fk_user_id = (SELECT id FROM users WHERE email = lower(:'email'));

UPDATE trusted_devices SET revoked = TRUE
WHERE fk_user_id = (SELECT id FROM users WHERE email = lower(:'email')) AND NOT revoked;

COMMIT;

-- Shows the result (no row: that email is not registered).
SELECT u.email,
       EXISTS (SELECT 1 FROM user_two_factor t WHERE t.fk_user_id = u.id) AS two_factor_enabled
FROM users u
WHERE u.email = lower(:'email');
