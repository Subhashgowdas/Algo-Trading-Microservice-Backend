-- V1: trading settings. Never edit a migration that has run: add V2, V3, ...
--
-- A setting's value for a trader is resolved in this order (first one found wins):
--   1. the trader's own value for the broker      (only if the setting is trader_overridable)
--   2. the trader's own value for all brokers     (only if the setting is trader_overridable)
--   3. the platform default for the broker        (set by an admin)
--   4. the platform default for all brokers       (set by an admin)
--   5. default_value below                         (shipped with the product)
-- Per-broker values (1 and 3) exist only for settings whose scope_type is BROKER.

-- What can be set. Rows come only from migrations, together with the code that enforces them; the
-- only thing an admin changes here is trader_overridable.
CREATE TABLE setting_definitions (
    setting_key         VARCHAR(80)   NOT NULL,
    category            VARCHAR(20)   NOT NULL,
    label               VARCHAR(120)  NOT NULL,
    description         VARCHAR(500)  NOT NULL,
    value_type          VARCHAR(10)   NOT NULL,
    unit                VARCHAR(10),                      -- PERCENT, COUNT, SECONDS, MINUTES, RATIO
    choices             VARCHAR(200),                     -- CHOICE: allowed values, comma-separated
    min_value           NUMERIC(18,4),                    -- what any value must stay within
    max_value           NUMERIC(18,4),
    guard_min           NUMERIC(18,4),                    -- guard rail: the platform default must stay within
    guard_max           NUMERIC(18,4),
    default_value       VARCHAR(100)  NOT NULL,
    scope_type          VARCHAR(10)   NOT NULL DEFAULT 'GLOBAL',
    trader_overridable  BOOLEAN       NOT NULL DEFAULT TRUE,
    loosening           VARCHAR(10)   NOT NULL,           -- which direction takes more risk: UP, DOWN or NONE
    display_order       INTEGER       NOT NULL,
    version             BIGINT        NOT NULL DEFAULT 0,
    updated_by          BIGINT,
    updated_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),

    CONSTRAINT pk_setting_definitions        PRIMARY KEY (setting_key),
    CONSTRAINT ck_setting_definitions_key    CHECK (setting_key ~ '^[a-z][a-zA-Z0-9]*(\.[a-z][a-zA-Z0-9]*)+$'),
    CONSTRAINT ck_setting_definitions_cat    CHECK (category IN ('RISK', 'EXPOSURE', 'BEHAVIOUR', 'STRATEGY', 'EXECUTION')),
    CONSTRAINT ck_setting_definitions_type   CHECK (value_type IN ('DECIMAL', 'INTEGER', 'BOOLEAN', 'CHOICE')),
    CONSTRAINT ck_setting_definitions_scope  CHECK (scope_type IN ('GLOBAL', 'BROKER')),
    CONSTRAINT ck_setting_definitions_loose  CHECK (loosening IN ('UP', 'DOWN', 'NONE')),
    CONSTRAINT ck_setting_definitions_choice CHECK ((value_type = 'CHOICE') = (choices IS NOT NULL)),
    CONSTRAINT ck_setting_definitions_range  CHECK (min_value IS NULL OR max_value IS NULL OR min_value <= max_value),
    CONSTRAINT ck_setting_definitions_guard  CHECK (guard_min IS NULL OR guard_max IS NULL OR guard_min <= guard_max)
);

-- Every change ever made, never updated or deleted. The value in force for an owner, setting and
-- scope is the newest row (highest id) whose effective_from has passed; value NULL means "cleared,
-- fall back to the next level". A row with effective_from in the future is a pending change
-- (pre-commitment: a loosening takes effect the next day).
CREATE TABLE setting_values (
    id              BIGINT        GENERATED ALWAYS AS IDENTITY,
    owner_type      VARCHAR(10)   NOT NULL,
    user_id         BIGINT,                               -- USER rows: auth-service user id
    setting_key     VARCHAR(80)   NOT NULL,
    scope_key       VARCHAR(30)   NOT NULL DEFAULT '*',   -- '*' = all brokers, else a broker code (ZERODHA)
    value           VARCHAR(100),
    effective_from  TIMESTAMPTZ   NOT NULL,
    changed_by      BIGINT        NOT NULL,
    reason          VARCHAR(300),
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),

    CONSTRAINT pk_setting_values         PRIMARY KEY (id),
    CONSTRAINT fk_setting_values_key     FOREIGN KEY (setting_key) REFERENCES setting_definitions (setting_key),
    CONSTRAINT ck_setting_values_owner   CHECK ((owner_type = 'PLATFORM' AND user_id IS NULL)
                                             OR (owner_type = 'USER' AND user_id IS NOT NULL)),
    CONSTRAINT ck_setting_values_scope   CHECK (scope_key = '*' OR scope_key ~ '^[A-Z][A-Z0-9_]{1,29}$')
);

-- "values of a user" and "platform values" (user_id NULL), newest first.
CREATE INDEX idx_setting_values_owner ON setting_values (user_id, setting_key, scope_key, id DESC);

INSERT INTO setting_definitions
    (setting_key, category, label, description, value_type, unit, choices,
     min_value, max_value, guard_min, guard_max, default_value, scope_type, trader_overridable, loosening, display_order)
VALUES
    -- RISK: how much can be lost
    ('risk.perTrade.percent', 'RISK', 'Risk per trade',
     'Most a single trade may lose if its stop is hit, as a share of deployable capital.',
     'DECIMAL', 'PERCENT', NULL, 0.1, 10, 1, 5, '2', 'GLOBAL', TRUE, 'UP', 10),
    ('risk.dailyLoss.scope', 'RISK', 'Daily loss limit applies to',
     'ALL_BROKERS: one limit for the day across every broker. PER_BROKER: each broker has its own limit.',
     'CHOICE', NULL, 'ALL_BROKERS,PER_BROKER', NULL, NULL, NULL, NULL, 'ALL_BROKERS', 'GLOBAL', TRUE, 'NONE', 20),
    ('risk.dailyLoss.percent', 'RISK', 'Daily loss limit',
     'Trading stops for the day once the day''s loss reaches this share of deployable capital.',
     'DECIMAL', 'PERCENT', NULL, 0.5, 20, NULL, 10, '3', 'BROKER', TRUE, 'UP', 30),
    ('risk.weeklyLoss.percent', 'RISK', 'Weekly loss limit',
     'Trading stops for the rest of the week once the week''s loss reaches this share of deployable capital.',
     'DECIMAL', 'PERCENT', NULL, 1, 30, NULL, 15, '6', 'GLOBAL', TRUE, 'UP', 40),
    ('capital.deployable.percent', 'RISK', 'Deployable share of funds',
     'Share of the live broker funds that sizing may use. The rest is never put at risk.',
     'DECIMAL', 'PERCENT', NULL, 10, 100, NULL, NULL, '80', 'BROKER', TRUE, 'UP', 50),

    -- EXPOSURE: how much is open at once
    ('exposure.maxPosition.percent', 'EXPOSURE', 'Largest position',
     'Most of deployable capital one position may use (margin or premium).',
     'DECIMAL', 'PERCENT', NULL, 1, 100, NULL, 50, '20', 'GLOBAL', TRUE, 'UP', 110),
    ('exposure.maxOpenPositions', 'EXPOSURE', 'Open positions',
     'Most positions (a multi-leg strategy counts once) open at the same time.',
     'INTEGER', 'COUNT', NULL, 1, 50, NULL, NULL, '5', 'GLOBAL', TRUE, 'UP', 120),
    ('exposure.maxSector.percent', 'EXPOSURE', 'One sector',
     'Most of deployable capital in one sector or one index''s options.',
     'DECIMAL', 'PERCENT', NULL, 5, 100, NULL, NULL, '40', 'GLOBAL', TRUE, 'UP', 130),
    ('options.maxPremiumPerDay.percent', 'EXPOSURE', 'Option premium bought per day',
     'Most option premium paid for bought options in one day, as a share of deployable capital.',
     'DECIMAL', 'PERCENT', NULL, 0, 100, NULL, NULL, '5', 'GLOBAL', TRUE, 'UP', 140),

    -- BEHAVIOUR: guards against revenge trading and over-trading
    ('behaviour.maxEntriesPerDay', 'BEHAVIOUR', 'Entries per day',
     'Most new positions opened in one day.',
     'INTEGER', 'COUNT', NULL, 1, 100, NULL, NULL, '6', 'GLOBAL', TRUE, 'UP', 210),
    ('behaviour.cooldownAfterLoss.minutes', 'BEHAVIOUR', 'Pause after a loss',
     'No new entry for this long after a position closes at a loss.',
     'INTEGER', 'MINUTES', NULL, 0, 240, NULL, NULL, '15', 'GLOBAL', TRUE, 'DOWN', 220),
    ('behaviour.consecutiveLosses.stop', 'BEHAVIOUR', 'Losses in a row before stopping',
     'Trading stops for the day after this many losing trades in a row.',
     'INTEGER', 'COUNT', NULL, 1, 20, NULL, NULL, '3', 'GLOBAL', TRUE, 'UP', 230),
    ('behaviour.reentry.minutes', 'BEHAVIOUR', 'Wait before re-entering an instrument',
     'After closing a position, no new position in the same instrument for this long.',
     'INTEGER', 'MINUTES', NULL, 0, 240, NULL, NULL, '30', 'GLOBAL', TRUE, 'DOWN', 240),
    ('plan.minRewardToRisk', 'BEHAVIOUR', 'Minimum reward to risk',
     'A trade plan''s target must be at least this many times its stop distance.',
     'DECIMAL', 'RATIO', NULL, 0.5, 10, NULL, NULL, '1.5', 'GLOBAL', TRUE, 'DOWN', 250),
    ('discipline.precommit.enabled', 'BEHAVIOUR', 'Loosening waits until the next day',
     'A trader''s change that takes more risk applies from the next day; a stricter change applies at once.',
     'BOOLEAN', NULL, NULL, NULL, NULL, NULL, NULL, 'true', 'GLOBAL', FALSE, 'DOWN', 260),

    -- STRATEGY
    ('strategy.undefinedRisk.allowed', 'STRATEGY', 'Undefined-risk strategies',
     'Allow strategies whose loss is not capped by a bought leg (short straddle, short strangle).',
     'BOOLEAN', NULL, NULL, NULL, NULL, NULL, NULL, 'true', 'GLOBAL', TRUE, 'UP', 310),

    -- EXECUTION
    ('plan.stopPlacement.seconds', 'EXECUTION', 'Time to place the stop',
     'After an entry fills, its protective stop must be at the broker within this many seconds or the position is closed.',
     'INTEGER', 'SECONDS', NULL, 1, 120, NULL, 30, '5', 'GLOBAL', TRUE, 'UP', 410),
    ('execution.stalePrice.seconds', 'EXECUTION', 'Oldest usable price',
     'An order is refused when the latest price is older than this.',
     'INTEGER', 'SECONDS', NULL, 1, 60, NULL, NULL, '3', 'GLOBAL', TRUE, 'UP', 420),
    ('execution.priceBand.percent', 'EXECUTION', 'Limit price band',
     'A limit price may be at most this far from the latest price.',
     'DECIMAL', 'PERCENT', NULL, 0.1, 20, NULL, NULL, '2', 'GLOBAL', TRUE, 'UP', 430);
