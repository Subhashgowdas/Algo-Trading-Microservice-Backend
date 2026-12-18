-- 18/12/26 · order-service · create tables
-- Run: psql -h localhost -U postgres -d algotrade_order_db -f "order-service/scripts/SQL scripts/02_create_tables.sql"

-- ================================================================ trading settings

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

-- ================================================================ plans, orders and the journal
--
-- "No plan, no order": every position starts as a trade plan (entry, stop, target, reason). The
-- discipline engine checks the plan; its verdict on each check is kept in plan_checks whether the
-- plan was accepted or refused. An accepted plan gets an entry order; once filled, a stop and a
-- target order (one cancels the other). Every state change is appended to order_events.

-- Paper trading money: one account per user. Its row is also the user's lock: every change to the
-- user's plans and orders first locks it, so they happen one at a time.
CREATE TABLE paper_accounts (
    user_id           BIGINT         NOT NULL,
    starting_capital  NUMERIC(16,2)  NOT NULL,
    cash              NUMERIC(16,2)  NOT NULL,              -- free money; may go below 0 if a short gaps badly (a margin shortfall)
    version           BIGINT         NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ    NOT NULL,
    updated_at        TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_paper_accounts      PRIMARY KEY (user_id),
    CONSTRAINT ck_paper_accounts_capital CHECK (starting_capital > 0)
);

CREATE TABLE trade_plans (
    id                BIGINT         GENERATED ALWAYS AS IDENTITY,
    user_id           BIGINT         NOT NULL,
    broker_code       VARCHAR(30)    NOT NULL,              -- PAPER until live brokers are connected
    instrument        VARCHAR(50)    NOT NULL,              -- EXCHANGE:SYMBOL, e.g. NSE:RELIANCE
    side              VARCHAR(5)     NOT NULL,              -- LONG or SHORT
    entry_type        VARCHAR(10)    NOT NULL,              -- MARKET or LIMIT
    entry_price       NUMERIC(14,2),                        -- LIMIT only
    stop_price        NUMERIC(14,2)  NOT NULL,
    target_price      NUMERIC(14,2)  NOT NULL,
    quantity          INTEGER        NOT NULL,              -- 0 when refused before sizing
    risk_amount       NUMERIC(16,2)  NOT NULL,              -- loss if the stop is hit
    blocked_amount    NUMERIC(16,2)  NOT NULL DEFAULT 0,    -- cash set aside while waiting for the entry or open
    reason            VARCHAR(500)   NOT NULL,
    status            VARCHAR(15)    NOT NULL,
    entry_fill_price  NUMERIC(14,2),
    entry_filled_at   TIMESTAMPTZ,
    exit_price        NUMERIC(14,2),
    exit_reason       VARCHAR(10),                          -- STOP, TARGET, MANUAL or NO_STOP (stop could not be placed)
    closed_at         TIMESTAMPTZ,
    realized_pnl      NUMERIC(16,2),
    client_key         VARCHAR(64),                         -- one per ticket: the same ticket sent twice places one plan
    status_message     VARCHAR(300),                        -- why it FAILED
    exit_requested_at  TIMESTAMPTZ,                         -- closing: stop and target being cancelled first
    exit_requested_why VARCHAR(10),
    version           BIGINT         NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ    NOT NULL,
    updated_at        TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_trade_plans         PRIMARY KEY (id),
    CONSTRAINT ck_trade_plans_side    CHECK (side IN ('LONG', 'SHORT')),
    CONSTRAINT ck_trade_plans_entry   CHECK (entry_type IN ('MARKET', 'LIMIT')),
    CONSTRAINT ck_trade_plans_status  CHECK (status IN ('REJECTED', 'PENDING_ENTRY', 'OPEN', 'CLOSED', 'CANCELLED', 'FAILED')),
    CONSTRAINT ck_trade_plans_exit    CHECK (exit_reason IS NULL OR exit_reason IN ('STOP', 'TARGET', 'MANUAL', 'NO_STOP')),
    CONSTRAINT ck_trade_plans_qty     CHECK (quantity >= 0)
);

-- A user's recent and open plans: what the discipline engine reads for every decision.
CREATE INDEX idx_trade_plans_user_created ON trade_plans (user_id, created_at DESC);
CREATE INDEX idx_trade_plans_user_open    ON trade_plans (user_id) WHERE status IN ('PENDING_ENTRY', 'OPEN');
CREATE UNIQUE INDEX uq_trade_plans_client_key ON trade_plans (user_id, client_key) WHERE client_key IS NOT NULL;

-- The engine's verdict on each check, in the order it ran them.
CREATE TABLE plan_checks (
    plan_id   BIGINT        NOT NULL,
    seq       INTEGER       NOT NULL,
    code      VARCHAR(40)   NOT NULL,
    layer     VARCHAR(15)   NOT NULL,
    passed    BOOLEAN       NOT NULL,
    message   VARCHAR(300)  NOT NULL,

    CONSTRAINT pk_plan_checks      PRIMARY KEY (plan_id, seq),
    CONSTRAINT fk_plan_checks_plan FOREIGN KEY (plan_id) REFERENCES trade_plans (id) ON DELETE CASCADE
);

CREATE TABLE broker_orders (
    id             BIGINT         GENERATED ALWAYS AS IDENTITY,
    plan_id        BIGINT         NOT NULL,
    user_id        BIGINT         NOT NULL,
    broker_code    VARCHAR(30)    NOT NULL,                 -- PAPER, ZERODHA, ...
    tag            VARCHAR(20)    NOT NULL,                 -- our id at the broker (Kite: tag)
    instrument     VARCHAR(50)    NOT NULL,
    role           VARCHAR(10)    NOT NULL,                 -- ENTRY, STOP, TARGET or EXIT
    side           VARCHAR(4)     NOT NULL,                 -- BUY or SELL
    order_type     VARCHAR(10)    NOT NULL,                 -- MARKET, LIMIT or SL_M
    quantity       INTEGER        NOT NULL,
    limit_price    NUMERIC(14,2),
    trigger_price  NUMERIC(14,2),
    status         VARCHAR(15)    NOT NULL,                 -- see ck_broker_orders_status below
    fill_price     NUMERIC(14,2),
    filled_at      TIMESTAMPTZ,
    broker_order_id     VARCHAR(40),                        -- the broker's id, once known
    broker_status       VARCHAR(40),                        -- the broker's own status word, as received
    status_message      VARCHAR(300),                       -- why it was rejected, cancelled or unknown
    sent_at             TIMESTAMPTZ,
    cancel_requested_at TIMESTAMPTZ,
    lookups             INTEGER        NOT NULL DEFAULT 0,  -- times asked at the broker after no answer
    next_lookup_at      TIMESTAMPTZ,
    version        BIGINT         NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ    NOT NULL,
    updated_at     TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_broker_orders        PRIMARY KEY (id),
    CONSTRAINT uq_broker_orders_tag    UNIQUE (tag),
    CONSTRAINT fk_broker_orders_plan   FOREIGN KEY (plan_id) REFERENCES trade_plans (id),
    CONSTRAINT ck_broker_orders_role   CHECK (role IN ('ENTRY', 'STOP', 'TARGET', 'EXIT')),
    CONSTRAINT ck_broker_orders_side   CHECK (side IN ('BUY', 'SELL')),
    CONSTRAINT ck_broker_orders_type   CHECK (order_type IN ('MARKET', 'LIMIT', 'SL_M')),
    -- PENDING_SEND: stored, not yet answered · OPEN: accepted, waiting · UNKNOWN: the send timed out, looked up
    -- by tag and never re-sent blindly · FILLED, CANCELLED, REJECTED: final
    CONSTRAINT ck_broker_orders_status CHECK (status IN ('PENDING_SEND', 'OPEN', 'UNKNOWN', 'FILLED', 'CANCELLED', 'REJECTED')),
    CONSTRAINT ck_broker_orders_qty    CHECK (quantity > 0)
);

CREATE INDEX idx_broker_orders_plan ON broker_orders (plan_id);
-- What the reconciler looks at: orders whose outcome is not known yet.
CREATE INDEX idx_broker_orders_unsettled ON broker_orders (next_lookup_at) WHERE status IN ('PENDING_SEND', 'UNKNOWN');

-- The journal: every state change of a plan or order, never updated or deleted.
CREATE TABLE order_events (
    id          BIGINT        GENERATED ALWAYS AS IDENTITY,
    user_id     BIGINT        NOT NULL,
    plan_id     BIGINT        NOT NULL,
    order_id    BIGINT,
    event_type  VARCHAR(30)   NOT NULL,
    detail      VARCHAR(500)  NOT NULL,
    at          TIMESTAMPTZ   NOT NULL,
    plan_status   VARCHAR(15),                             -- the state the event moved to: the journal alone
    order_status  VARCHAR(15),                             -- rebuilds every plan and order
    price         NUMERIC(14,2),

    CONSTRAINT pk_order_events PRIMARY KEY (id)
);

CREATE INDEX idx_order_events_plan ON order_events (plan_id, id);

-- ================================================================ paper broker

-- The paper broker's own order book: what a real broker's book is to its adapter. Kept apart from
-- broker_orders so the order manager treats paper exactly like a live broker.
CREATE TABLE paper_orders (
    id             BIGINT         GENERATED ALWAYS AS IDENTITY,
    user_id        BIGINT         NOT NULL,
    tag            VARCHAR(20)    NOT NULL,
    instrument     VARCHAR(50)    NOT NULL,
    side           VARCHAR(4)     NOT NULL,
    order_type     VARCHAR(10)    NOT NULL,
    quantity       INTEGER        NOT NULL,
    limit_price    NUMERIC(14,2),
    trigger_price  NUMERIC(14,2),
    status         VARCHAR(10)    NOT NULL,                 -- OPEN, FILLED, CANCELLED or REJECTED
    fill_price     NUMERIC(14,2),
    message        VARCHAR(300),
    created_at     TIMESTAMPTZ    NOT NULL,
    updated_at     TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_paper_orders        PRIMARY KEY (id),
    CONSTRAINT uq_paper_orders_tag    UNIQUE (tag),
    CONSTRAINT ck_paper_orders_side   CHECK (side IN ('BUY', 'SELL')),
    CONSTRAINT ck_paper_orders_type   CHECK (order_type IN ('MARKET', 'LIMIT', 'SL_M')),
    CONSTRAINT ck_paper_orders_status CHECK (status IN ('OPEN', 'FILLED', 'CANCELLED', 'REJECTED')),
    CONSTRAINT ck_paper_orders_qty    CHECK (quantity > 0)
);

CREATE INDEX idx_paper_orders_open ON paper_orders (instrument) WHERE status = 'OPEN';

-- ================================================================ kill switch

-- One row per user, and user_id 0 for the whole platform. Engaged: no new entries, waiting
-- entries cancelled; open positions keep their stops and can always be closed.
CREATE TABLE kill_switches (
    user_id        BIGINT         NOT NULL,
    engaged        BOOLEAN        NOT NULL,
    reason         VARCHAR(300),
    changed_by     BIGINT         NOT NULL,
    engaged_at     TIMESTAMPTZ,
    release_at     TIMESTAMPTZ,                             -- a trader's release waits for the next day
    version        BIGINT         NOT NULL DEFAULT 0,
    updated_at     TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_kill_switches PRIMARY KEY (user_id)
);

-- Every engage and release, never updated or deleted.
CREATE TABLE kill_switch_events (
    id          BIGINT        GENERATED ALWAYS AS IDENTITY,
    user_id     BIGINT        NOT NULL,                     -- 0: the platform switch
    action      VARCHAR(20)   NOT NULL,                     -- ENGAGED, RELEASE_REQUESTED, RELEASED
    reason      VARCHAR(300),
    changed_by  BIGINT        NOT NULL,
    at          TIMESTAMPTZ   NOT NULL,

    CONSTRAINT pk_kill_switch_events PRIMARY KEY (id)
);

CREATE INDEX idx_kill_switch_events_user ON kill_switch_events (user_id, id DESC);
