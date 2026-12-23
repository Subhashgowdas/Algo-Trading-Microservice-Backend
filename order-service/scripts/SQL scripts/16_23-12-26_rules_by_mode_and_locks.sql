-- 23/12/26 · order-service · trading rules per side (paper and live), and the admin's locks on live
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/16_23-12-26_rules_by_mode_and_locks.sql"
-- Needs: SQL 15 (run it first).
--
-- Before: one set of rules per trader, for paper and live together.
-- Now:    setting_values.mode says which side a row is for. A role's value (the admin's default) is a LIVE
--         value and is the default on paper too. A trader's own value is for one side: their paper rules
--         never touch their live ones, nor the reverse (the admin's own paper rules are only theirs).
--         Every trader's existing values are kept on live and copied to paper (same values, dates and
--         reasons), so nothing a trader sees changes today.
--         setting_locks: an admin's lock on a setting, for one trader or for everyone in a role, on live
--         only. value NULL pins the role's default; a value pins that value. Binding on live: the trader's
--         lock, then their role's, then their own value, then the role's default. Like setting_values,
--         never updated or deleted: a lock and its release are rows of their own (the newest wins).
-- One transaction: if any statement fails, nothing changes.

BEGIN;

-- ---------------------------------------------------------------- 1. a side for every rule

ALTER TABLE public.setting_values ADD COLUMN mode VARCHAR(5) NOT NULL DEFAULT 'LIVE';

-- each trader's own values also for paper, in their original order (oldest first)
INSERT INTO public.setting_values (owner_type, user_id, role_code, setting_key, scope_key, value, effective_from,
                                   changed_by, reason, created_at, mode)
SELECT owner_type, user_id, role_code, setting_key, scope_key, value, effective_from, changed_by, reason, created_at,
       'PAPER'
FROM public.setting_values
WHERE owner_type = 'USER'
ORDER BY id;

ALTER TABLE public.setting_values ALTER COLUMN mode DROP DEFAULT;
ALTER TABLE public.setting_values ADD CONSTRAINT ck_setting_values_mode CHECK (mode IN ('PAPER', 'LIVE'));
-- a role's value is the admin's default: always a live value
ALTER TABLE public.setting_values ADD CONSTRAINT ck_setting_values_role_mode CHECK (owner_type = 'USER' OR mode = 'LIVE');

-- ---------------------------------------------------------------- 2. the admin's locks (live only)

CREATE TABLE public.setting_locks (
    id           BIGINT GENERATED ALWAYS AS IDENTITY,
    owner_type   VARCHAR(10)   NOT NULL,
    user_id      BIGINT,
    role_code    VARCHAR(50),
    setting_key  VARCHAR(80)   NOT NULL,
    scope_key    VARCHAR(30)   NOT NULL DEFAULT '*',
    locked       BOOLEAN       NOT NULL,
    value        VARCHAR(100),
    changed_by   BIGINT        NOT NULL,
    reason       VARCHAR(300),
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT pk_setting_locks PRIMARY KEY (id),
    CONSTRAINT fk_setting_locks_key FOREIGN KEY (setting_key) REFERENCES public.setting_definitions (setting_key),
    CONSTRAINT ck_setting_locks_owner CHECK ((owner_type = 'ROLE' AND role_code IS NOT NULL AND user_id IS NULL)
                                          OR (owner_type = 'USER' AND user_id IS NOT NULL AND role_code IS NULL)),
    CONSTRAINT ck_setting_locks_role  CHECK (role_code IS NULL OR role_code ~ '^ROLE_[A-Z][A-Z0-9_]{1,44}$'),
    CONSTRAINT ck_setting_locks_scope CHECK (scope_key = '*' OR scope_key ~ '^[A-Z][A-Z0-9_]{1,29}$'),
    -- a release pins nothing
    CONSTRAINT ck_setting_locks_value CHECK (locked OR value IS NULL)
);

CREATE INDEX idx_setting_locks_user ON public.setting_locks (user_id, id) WHERE user_id IS NOT NULL;
CREATE INDEX idx_setting_locks_role ON public.setting_locks (role_code, id) WHERE role_code IS NOT NULL;

COMMIT;
