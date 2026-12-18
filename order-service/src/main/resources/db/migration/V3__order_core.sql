-- V3: the order core. Orders get the full lifecycle a real broker needs (stored before sending,
-- Unknown on a timeout, looked up by tag), plans get an idempotency key, the paper broker gets its
-- own order book (it is now one broker adapter among others), and the kill switch arrives.

-- ---------------------------------------------------------------- orders

-- PENDING_SEND: stored, not yet answered by the broker (also what a crash leaves behind)
-- OPEN: accepted, waiting · UNKNOWN: the send timed out; looked up by tag, never re-sent blindly
-- FILLED, CANCELLED, REJECTED: final; a late update cannot move a final order back
ALTER TABLE broker_orders DROP CONSTRAINT ck_broker_orders_status;
ALTER TABLE broker_orders ALTER COLUMN status TYPE VARCHAR(15);
ALTER TABLE broker_orders ADD CONSTRAINT ck_broker_orders_status
    CHECK (status IN ('PENDING_SEND', 'OPEN', 'UNKNOWN', 'FILLED', 'CANCELLED', 'REJECTED'));

ALTER TABLE broker_orders ADD COLUMN broker_code         VARCHAR(30)  NOT NULL DEFAULT 'PAPER';
ALTER TABLE broker_orders ADD COLUMN tag                 VARCHAR(20);   -- our id at the broker (Kite: tag), unique
ALTER TABLE broker_orders ADD COLUMN broker_order_id     VARCHAR(40);   -- the broker's id, once known
ALTER TABLE broker_orders ADD COLUMN broker_status       VARCHAR(40);   -- the broker's own status word, as received
ALTER TABLE broker_orders ADD COLUMN status_message      VARCHAR(300);  -- why it was rejected, cancelled or unknown
ALTER TABLE broker_orders ADD COLUMN sent_at             TIMESTAMPTZ;
ALTER TABLE broker_orders ADD COLUMN cancel_requested_at TIMESTAMPTZ;
ALTER TABLE broker_orders ADD COLUMN lookups             INTEGER      NOT NULL DEFAULT 0;
ALTER TABLE broker_orders ADD COLUMN next_lookup_at      TIMESTAMPTZ;

UPDATE broker_orders SET tag = 'AT' || LPAD(id::text, 10, '0'), sent_at = created_at WHERE tag IS NULL;
ALTER TABLE broker_orders ALTER COLUMN tag SET NOT NULL;
ALTER TABLE broker_orders ALTER COLUMN broker_code DROP DEFAULT;
ALTER TABLE broker_orders ADD CONSTRAINT uq_broker_orders_tag UNIQUE (tag);

-- What the reconciler looks at: orders whose outcome is not known yet.
CREATE INDEX idx_broker_orders_unsettled ON broker_orders (next_lookup_at) WHERE status IN ('PENDING_SEND', 'UNKNOWN');
-- The paper broker now keeps its own book (paper_orders); this one is no longer read by price.
DROP INDEX idx_broker_orders_open;

-- ---------------------------------------------------------------- plans

-- FAILED: approved, but the entry never reached the market (refused by the broker, or never sent).
ALTER TABLE trade_plans DROP CONSTRAINT ck_trade_plans_status;
ALTER TABLE trade_plans ADD CONSTRAINT ck_trade_plans_status
    CHECK (status IN ('REJECTED', 'PENDING_ENTRY', 'OPEN', 'CLOSED', 'CANCELLED', 'FAILED'));

-- NO_STOP: closed at once because its stop could not be placed (a position never stays unprotected).
ALTER TABLE trade_plans DROP CONSTRAINT ck_trade_plans_exit;
ALTER TABLE trade_plans ADD CONSTRAINT ck_trade_plans_exit
    CHECK (exit_reason IS NULL OR exit_reason IN ('STOP', 'TARGET', 'MANUAL', 'NO_STOP'));

-- Made by the client when the ticket opens: a retry, a double click or a second tab sending the
-- same plan gets the first plan back instead of a second order.
ALTER TABLE trade_plans ADD COLUMN client_key         VARCHAR(64);
ALTER TABLE trade_plans ADD COLUMN status_message     VARCHAR(300);  -- why it FAILED
ALTER TABLE trade_plans ADD COLUMN exit_requested_at  TIMESTAMPTZ;   -- closing: stop and target being cancelled first
ALTER TABLE trade_plans ADD COLUMN exit_requested_why VARCHAR(10);
CREATE UNIQUE INDEX uq_trade_plans_client_key ON trade_plans (user_id, client_key) WHERE client_key IS NOT NULL;

-- ---------------------------------------------------------------- journal

-- The state each event moved to, so the journal alone rebuilds every plan and order (replay).
ALTER TABLE order_events ADD COLUMN plan_status  VARCHAR(15);
ALTER TABLE order_events ADD COLUMN order_status VARCHAR(15);
ALTER TABLE order_events ADD COLUMN price        NUMERIC(14,2);

-- ---------------------------------------------------------------- paper broker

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

-- Orders that were open at the paper broker before this version move to its new book.
INSERT INTO paper_orders (user_id, tag, instrument, side, order_type, quantity, limit_price, trigger_price,
                          status, created_at, updated_at)
SELECT user_id, tag, instrument, side, order_type, quantity, limit_price, trigger_price, 'OPEN', created_at, updated_at
FROM broker_orders WHERE status = 'OPEN' AND broker_code = 'PAPER';
UPDATE broker_orders b SET broker_order_id = 'P' || p.id FROM paper_orders p WHERE p.tag = b.tag;

-- ---------------------------------------------------------------- kill switch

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
