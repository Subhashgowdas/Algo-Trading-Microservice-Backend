-- 22/12/26 · order-service · baskets: saved sets of plans, checked for margin together, then placed one by one
-- Run: psql -h localhost -U postgres -d algotrade_order_db -f "order-service/scripts/SQL scripts/14_22-12-26_baskets.sql"

-- A trader's saved basket, for one broker.
CREATE TABLE baskets (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id     BIGINT       NOT NULL,
    name        VARCHAR(60)  NOT NULL,
    broker_code VARCHAR(30)  NOT NULL,
    version     BIGINT       NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_baskets_user_name UNIQUE (user_id, name)
);

-- Its items, in order. Each is a plan's ticket (instrument, side, entry, stop, target, choices) as JSON;
-- once placed, the plan it made and that plan's entry order.
CREATE TABLE basket_items (
    id        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    basket_id BIGINT      NOT NULL REFERENCES baskets (id) ON DELETE CASCADE,
    position  INTEGER     NOT NULL,
    request   JSONB       NOT NULL,
    plan_id   BIGINT      REFERENCES trade_plans (id),
    order_id  BIGINT      REFERENCES broker_orders (id),
    placed_at TIMESTAMPTZ
);

CREATE INDEX idx_basket_items_basket ON basket_items (basket_id, position);
