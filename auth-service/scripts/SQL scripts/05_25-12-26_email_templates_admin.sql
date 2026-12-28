-- 25/12/26 · auth-service · email templates edited by admins
-- Run: psql -h localhost -U postgres -d algotrade_auth_db -v ON_ERROR_STOP=1 -f "auth-service/scripts/SQL scripts/05_25-12-26_email_templates_admin.sql"
-- Restart auth-service after it (the old build does not start on the new columns, nor the new one on the old).
--
-- email_templates: the layout of the shared email module (algotrade-email-starter), the same as in
--     notification-service, so one admin API edits both: a category (SECURITY emails cannot be switched off),
--     a description, a plain-text body (NULL: made from the HTML), who changed it and a version that stops two
--     edits from overwriting each other. Rows and their texts are kept; status becomes active yes/no.
-- permissions: notifications:manage (edit templates, see and resend emails), given to Administrator.
-- One transaction: if any statement fails, nothing changes.

BEGIN;

ALTER TABLE email_templates RENAME COLUMN body TO html;
ALTER TABLE email_templates ALTER COLUMN subject TYPE VARCHAR(200);
ALTER TABLE email_templates ADD COLUMN category    VARCHAR(20)  NOT NULL DEFAULT 'SECURITY';
ALTER TABLE email_templates ADD COLUMN description VARCHAR(300) NOT NULL DEFAULT '';
ALTER TABLE email_templates ADD COLUMN text        TEXT;
ALTER TABLE email_templates ADD COLUMN active      BOOLEAN      NOT NULL DEFAULT TRUE;
ALTER TABLE email_templates ADD COLUMN version     INTEGER      NOT NULL DEFAULT 1;
ALTER TABLE email_templates ADD COLUMN updated_by  VARCHAR(20);
ALTER TABLE email_templates ADD COLUMN updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now();
UPDATE email_templates SET active = (status = 'ACTIVE');
ALTER TABLE email_templates DROP COLUMN status;     -- its check goes with it
ALTER TABLE email_templates ALTER COLUMN category DROP DEFAULT;
ALTER TABLE email_templates ADD CONSTRAINT ck_email_templates_category
    CHECK (category IN ('SECURITY', 'REPORT', 'ALERT', 'REMINDER'));

UPDATE email_templates SET description = 'The code that completes a registration'         WHERE code = 'REG_OTP';
UPDATE email_templates SET description = 'The code that resets a password'                WHERE code = 'RESET_PWD';
UPDATE email_templates SET description = 'Someone registered with an address already used' WHERE code = 'ACCOUNT_EXISTS';
UPDATE email_templates SET description = 'The password was changed'                       WHERE code = 'PASSWORD_CHANGED';

INSERT INTO permissions (code, description) VALUES
    ('notifications:manage', 'Edit email templates, and see and resend the emails sent')
ON CONFLICT (code) DO NOTHING;
INSERT INTO role_permissions (role_id, permission_code)
SELECT id, 'notifications:manage' FROM roles WHERE code = 'ROLE_ADMIN'
ON CONFLICT DO NOTHING;

COMMIT;
