-- V2: trade plans, their orders, the event journal, and paper trading accounts.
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
    exit_reason       VARCHAR(10),                          -- STOP, TARGET or MANUAL
    closed_at         TIMESTAMPTZ,
    realized_pnl      NUMERIC(16,2),
    version           BIGINT         NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ    NOT NULL,
    updated_at        TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_trade_plans         PRIMARY KEY (id),
    CONSTRAINT ck_trade_plans_side    CHECK (side IN ('LONG', 'SHORT')),
    CONSTRAINT ck_trade_plans_entry   CHECK (entry_type IN ('MARKET', 'LIMIT')),
    CONSTRAINT ck_trade_plans_status  CHECK (status IN ('REJECTED', 'PENDING_ENTRY', 'OPEN', 'CLOSED', 'CANCELLED')),
    CONSTRAINT ck_trade_plans_exit    CHECK (exit_reason IS NULL OR exit_reason IN ('STOP', 'TARGET', 'MANUAL')),
    CONSTRAINT ck_trade_plans_qty     CHECK (quantity >= 0)
);

-- A user's recent and open plans: what the discipline engine reads for every decision.
CREATE INDEX idx_trade_plans_user_created ON trade_plans (user_id, created_at DESC);
CREATE INDEX idx_trade_plans_user_open    ON trade_plans (user_id) WHERE status IN ('PENDING_ENTRY', 'OPEN');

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
    instrument     VARCHAR(50)    NOT NULL,
    role           VARCHAR(10)    NOT NULL,                 -- ENTRY, STOP, TARGET or EXIT
    side           VARCHAR(4)     NOT NULL,                 -- BUY or SELL
    order_type     VARCHAR(10)    NOT NULL,                 -- MARKET, LIMIT or SL_M
    quantity       INTEGER        NOT NULL,
    limit_price    NUMERIC(14,2),
    trigger_price  NUMERIC(14,2),
    status         VARCHAR(10)    NOT NULL,                 -- OPEN, FILLED or CANCELLED
    fill_price     NUMERIC(14,2),
    filled_at      TIMESTAMPTZ,
    version        BIGINT         NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ    NOT NULL,
    updated_at     TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_broker_orders        PRIMARY KEY (id),
    CONSTRAINT fk_broker_orders_plan   FOREIGN KEY (plan_id) REFERENCES trade_plans (id),
    CONSTRAINT ck_broker_orders_role   CHECK (role IN ('ENTRY', 'STOP', 'TARGET', 'EXIT')),
    CONSTRAINT ck_broker_orders_side   CHECK (side IN ('BUY', 'SELL')),
    CONSTRAINT ck_broker_orders_type   CHECK (order_type IN ('MARKET', 'LIMIT', 'SL_M')),
    CONSTRAINT ck_broker_orders_status CHECK (status IN ('OPEN', 'FILLED', 'CANCELLED')),
    CONSTRAINT ck_broker_orders_qty    CHECK (quantity > 0)
);

CREATE INDEX idx_broker_orders_plan ON broker_orders (plan_id);
-- Orders waiting for a price: what each price update looks at.
CREATE INDEX idx_broker_orders_open ON broker_orders (instrument) WHERE status = 'OPEN';

-- The journal: every state change of a plan or order, never updated or deleted.
CREATE TABLE order_events (
    id          BIGINT        GENERATED ALWAYS AS IDENTITY,
    user_id     BIGINT        NOT NULL,
    plan_id     BIGINT        NOT NULL,
    order_id    BIGINT,
    event_type  VARCHAR(30)   NOT NULL,
    detail      VARCHAR(500)  NOT NULL,
    at          TIMESTAMPTZ   NOT NULL,

    CONSTRAINT pk_order_events PRIMARY KEY (id)
);

CREATE INDEX idx_order_events_plan ON order_events (plan_id, id);
