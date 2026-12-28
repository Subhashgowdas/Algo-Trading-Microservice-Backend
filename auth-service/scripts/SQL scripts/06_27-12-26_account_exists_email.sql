-- 27 Dec 2026: sign-up with an email that has an account goes to the sign-in page and sends no email any more.
-- Run on algotrade_auth_db, once, with the auth-service of the same day.
DELETE FROM email_templates WHERE code = 'ACCOUNT_EXISTS';
