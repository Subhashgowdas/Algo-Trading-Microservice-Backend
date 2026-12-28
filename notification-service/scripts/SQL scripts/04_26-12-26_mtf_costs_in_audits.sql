-- 26/12/26 · notification-service · the audit emails show MTF interest and pledge charges
-- Run: psql -h localhost -U postgres -d algotrade_notification_db -v ON_ERROR_STOP=1 -f "notification-service/scripts/SQL scripts/04_26-12-26_mtf_costs_in_audits.sql"
--
-- They go in the two empty places of the charges table. A template an admin has rewritten there is left as it is;
-- {{interest}} and {{pledge}} can be placed in it by hand. Needs notification-service of the same day or later.

SET client_encoding = 'UTF8';                    -- this file is UTF-8, whatever the terminal is
BEGIN;

UPDATE email_templates
SET html = replace(replace(html,
        '<td align="right">{{ipft}}</td><td style="padding-left:24px"></td><td></td>',
        '<td align="right">{{ipft}}</td><td style="padding-left:24px">MTF interest</td><td align="right">{{interest}}</td>'),
        '<td align="right">{{dpCharge}}</td><td style="padding-left:24px"></td><td></td>',
        '<td align="right">{{dpCharge}}</td><td style="padding-left:24px">Pledge charges</td><td align="right">{{pledge}}</td>'),
    version = version + 1,
    updated_at = now()
WHERE code IN ('DAILY_AUDIT', 'WEEKLY_AUDIT');

COMMIT;
