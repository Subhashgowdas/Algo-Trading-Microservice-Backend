-- 25/12/26 · notification-service · tables
-- Run: psql -h localhost -U postgres -d algotrade_notification_db -v ON_ERROR_STOP=1 -f "notification-service/scripts/SQL scripts/02_create_tables.sql"
--
-- Users are auth-service's: their ids are kept here, never their names; an address is kept only on the
-- emails sent to it (90 days) and on the suppression list.

BEGIN;

-- What emails are made from. The layout belongs to the shared email module (algotrade-email-starter) and is
-- the same in auth-service, so one admin API edits both.
CREATE TABLE email_templates (
    code        VARCHAR(100) NOT NULL,
    category    VARCHAR(20)  NOT NULL,
    description VARCHAR(300) NOT NULL DEFAULT '',
    subject     VARCHAR(200) NOT NULL,
    html        TEXT         NOT NULL,
    text        TEXT,                                        -- plain-text body; NULL: made from the HTML
    active      BOOLEAN      NOT NULL DEFAULT TRUE,          -- FALSE: emails of this kind are not sent
    version     INTEGER      NOT NULL DEFAULT 1,             -- stops two edits from overwriting each other
    updated_by  VARCHAR(20),                                 -- user id of the admin; NULL: as delivered
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT pk_email_templates PRIMARY KEY (code),
    CONSTRAINT ck_email_templates_category CHECK (category IN ('SECURITY', 'REPORT', 'ALERT', 'REMINDER'))
);

-- Every email, stored before it is sent. The idempotency key (e.g. DAILY_AUDIT:LIVE:2026-12-24:7) makes the
-- same email impossible to store twice.
CREATE TABLE email_messages (
    id              BIGINT GENERATED ALWAYS AS IDENTITY,
    idempotency_key VARCHAR(200) NOT NULL,
    user_id         BIGINT       NOT NULL,
    template_code   VARCHAR(100) NOT NULL,
    model           JSONB        NOT NULL,                   -- the values its template is filled with
    status          VARCHAR(20)  NOT NULL,
    attempts        INTEGER      NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL,
    recipient       VARCHAR(320),                            -- the address it went to (looked up when sending)
    provider        VARCHAR(50),                             -- which mail provider accepted it
    note            VARCHAR(500),                            -- the last error, or why it was not sent
    created_at      TIMESTAMPTZ  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL,
    sent_at         TIMESTAMPTZ,
    CONSTRAINT pk_email_messages PRIMARY KEY (id),
    CONSTRAINT uq_email_messages_key UNIQUE (idempotency_key),
    CONSTRAINT ck_email_messages_status CHECK (status IN ('QUEUED', 'SENDING', 'SENT', 'FAILED', 'SUPPRESSED')),
    CONSTRAINT ck_email_messages_sent CHECK ((status = 'SENT') = (sent_at IS NOT NULL))
);
CREATE INDEX idx_email_messages_due ON email_messages (next_attempt_at, id) WHERE status IN ('QUEUED', 'SENDING');
CREATE INDEX idx_email_messages_user ON email_messages (user_id, id);
CREATE INDEX idx_email_messages_created ON email_messages (created_at);

-- Addresses nothing is sent to: refused by their mail server, or put here by an admin.
CREATE TABLE email_suppressions (
    address    VARCHAR(320) NOT NULL,                        -- lower case
    reason     VARCHAR(300) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    CONSTRAINT pk_email_suppressions PRIMARY KEY (address),
    CONSTRAINT ck_email_suppressions_lower CHECK (address = lower(address))
);

-- Which emails a user turned off or on; no row: on.
CREATE TABLE email_preferences (
    user_id       BIGINT       NOT NULL,
    template_code VARCHAR(100) NOT NULL,
    enabled       BOOLEAN      NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL,
    CONSTRAINT pk_email_preferences PRIMARY KEY (user_id, template_code)
);

-- Reports done, so each period is reported once, and one missed during a downtime is noticed.
CREATE TABLE report_runs (
    period      VARCHAR(10) NOT NULL,
    mode        VARCHAR(10) NOT NULL,
    from_date   DATE        NOT NULL,
    to_date     DATE        NOT NULL,
    emails      INTEGER     NOT NULL,                        -- how many traders were written to
    finished_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT pk_report_runs PRIMARY KEY (period, mode, to_date),
    CONSTRAINT ck_report_runs_period CHECK (period IN ('DAILY', 'WEEKLY')),
    CONSTRAINT ck_report_runs_mode CHECK (mode IN ('LIVE', 'PAPER')),
    CONSTRAINT ck_report_runs_dates CHECK (from_date <= to_date)
);

-- How far order-service's journal has been read for each kind of alert.
CREATE TABLE journal_cursors (
    template_code VARCHAR(100) NOT NULL,
    mode          VARCHAR(10)  NOT NULL,
    last_id       BIGINT       NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL,
    CONSTRAINT pk_journal_cursors PRIMARY KEY (template_code, mode),
    CONSTRAINT ck_journal_cursors_mode CHECK (mode IN ('LIVE', 'PAPER'))
);

COMMIT;
