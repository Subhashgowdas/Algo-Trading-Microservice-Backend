-- 20/12/26 · order-service · changing an order at the broker (modify): each change is a row of its own
-- Run: psql -h localhost -U postgres -d algotrade_order_db -f "order-service/scripts/SQL scripts/08_20-12-26_order_changes.sql"

-- How often an order was changed at the broker (Kite allows 25), and whether a change is on its way.
ALTER TABLE broker_orders
    ADD COLUMN modify_count        INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN change_requested_at TIMESTAMPTZ;

ALTER TABLE broker_orders
    ADD CONSTRAINT ck_broker_orders_modify_count CHECK (modify_count >= 0);

-- One row per change sent to a broker: new prices for one order, and what the plan becomes once it is done.
-- SENT: stored, being sent · ACCEPTED: the broker took the request (not yet seen in its order book)
-- UNKNOWN: no answer, looked up, never re-sent blindly · DONE: the broker shows the new price · FAILED: not applied
CREATE TABLE order_changes (
    id                  BIGINT        GENERATED ALWAYS AS IDENTITY,
    user_id             BIGINT        NOT NULL,
    plan_id             BIGINT        NOT NULL,
    order_id            BIGINT        NOT NULL,
    client_key          VARCHAR(64)   NOT NULL,                -- the client's key: sending it again changes nothing
    new_limit_price     NUMERIC(14,2),                         -- the order's new price (LIMIT, SL)
    new_trigger_price   NUMERIC(14,2),                         -- the order's new trigger (SL, SL_M)
    plan_entry_price    NUMERIC(14,2),                         -- the plan's prices once done; null: unchanged
    plan_stop_price     NUMERIC(14,2),
    plan_target_price   NUMERIC(14,2),
    state               VARCHAR(10)   NOT NULL,
    message             VARCHAR(300),
    lookups             INTEGER       NOT NULL DEFAULT 0,
    next_check_at       TIMESTAMPTZ,
    created_at          TIMESTAMPTZ   NOT NULL,
    updated_at          TIMESTAMPTZ   NOT NULL,

    CONSTRAINT pk_order_changes        PRIMARY KEY (id),
    CONSTRAINT fk_order_changes_order  FOREIGN KEY (order_id) REFERENCES broker_orders (id),
    CONSTRAINT fk_order_changes_plan   FOREIGN KEY (plan_id) REFERENCES trade_plans (id),
    CONSTRAINT uq_order_changes_key    UNIQUE (user_id, client_key, order_id),
    CONSTRAINT ck_order_changes_state  CHECK (state IN ('SENT', 'ACCEPTED', 'UNKNOWN', 'DONE', 'FAILED')),
    CONSTRAINT ck_order_changes_price  CHECK (new_limit_price IS NOT NULL OR new_trigger_price IS NOT NULL)
);

CREATE INDEX idx_order_changes_order ON order_changes (order_id);
-- What the reconciler looks at: changes whose outcome is not known yet.
CREATE INDEX idx_order_changes_open ON order_changes (next_check_at) WHERE state IN ('SENT', 'ACCEPTED', 'UNKNOWN');
