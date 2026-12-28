-- 21/12/26 · order-service · GTT (good till triggered): plan entries that wait at Zerodha for up to a year, and
--            the stop and target of positions held overnight, as one two-leg (OCO) GTT
-- Run: psql -h localhost -U postgres -d algotrade_order_db -f "order-service/scripts/SQL scripts/11_21-12-26_gtt.sql"

-- A plan's entry may now be placed as a GTT.
ALTER TABLE trade_plans DROP CONSTRAINT ck_trade_plans_variety;
ALTER TABLE trade_plans
    ADD CONSTRAINT ck_trade_plans_variety CHECK (entry_variety IN ('REGULAR', 'AMO', 'ICEBERG', 'GTT')),
    ADD COLUMN judged_price NUMERIC(14,4),              -- the last price the plan was decided at (a GTT sends it)
    ADD COLUMN tick_size    NUMERIC(10,4);              -- the instrument's tick (a GTT stop's limit is rounded to it)

-- Each GTT a plan has at the broker. ENTRY: one trigger, a limit order when it fires. PROTECT: the
-- position's stop and target as one two-leg GTT; when one fires, the other stops.
CREATE TABLE gtt_triggers (
    id                   BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id              BIGINT        NOT NULL,
    plan_id              BIGINT        NOT NULL REFERENCES trade_plans (id),
    broker_code          VARCHAR(30)   NOT NULL,
    role                 VARCHAR(10)   NOT NULL,         -- ENTRY or PROTECT
    instrument           VARCHAR(60)   NOT NULL,
    side                 VARCHAR(4)    NOT NULL,         -- of the orders it places: BUY or SELL
    quantity             INTEGER       NOT NULL,
    product              VARCHAR(10)   NOT NULL,
    trigger_price        NUMERIC(14,4) NOT NULL,         -- ENTRY: the entry; PROTECT: the stop
    limit_price          NUMERIC(14,4) NOT NULL,         -- the limit of that order
    target_trigger       NUMERIC(14,4),                  -- PROTECT only: the target
    target_limit         NUMERIC(14,4),
    last_price           NUMERIC(14,4) NOT NULL,         -- sent with it, as the broker asks
    state                VARCHAR(16)   NOT NULL,         -- PENDING_SEND, UNKNOWN, ACTIVE, TRIGGERED, DELETED, ENDED, FAILED
    broker_gtt_id        VARCHAR(30),
    broker_status        VARCHAR(20),                    -- the broker's word: active, triggered, expired, ...
    message              VARCHAR(300),
    fired_leg            VARCHAR(10),                    -- ENTRY, STOP or TARGET: which order it placed
    lookups              INTEGER       NOT NULL DEFAULT 0,
    next_check_at        TIMESTAMPTZ,
    sent_at              TIMESTAMPTZ,
    delete_requested_at  TIMESTAMPTZ,
    version              BIGINT        NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ   NOT NULL,
    updated_at           TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ck_gtt_role    CHECK (role IN ('ENTRY', 'PROTECT')),
    CONSTRAINT ck_gtt_side    CHECK (side IN ('BUY', 'SELL')),
    CONSTRAINT ck_gtt_product CHECK (product IN ('CNC', 'MIS', 'NRML', 'MTF')),
    CONSTRAINT ck_gtt_state   CHECK (state IN ('PENDING_SEND', 'UNKNOWN', 'ACTIVE', 'TRIGGERED', 'DELETED', 'ENDED', 'FAILED')),
    CONSTRAINT ck_gtt_target  CHECK ((role = 'PROTECT') = (target_trigger IS NOT NULL AND target_limit IS NOT NULL)),
    CONSTRAINT ck_gtt_leg     CHECK (fired_leg IS NULL OR fired_leg IN ('ENTRY', 'STOP', 'TARGET'))
);

CREATE INDEX idx_gtt_triggers_plan ON gtt_triggers (plan_id);
CREATE INDEX idx_gtt_triggers_due ON gtt_triggers (next_check_at) WHERE state IN ('PENDING_SEND', 'UNKNOWN', 'ACTIVE');

-- An order a GTT placed carries no tag of ours: it is known by the broker's order id and its GTT.
ALTER TABLE broker_orders ADD COLUMN gtt_id BIGINT REFERENCES gtt_triggers (id);
CREATE INDEX idx_broker_orders_broker_id ON broker_orders (broker_code, broker_order_id);
