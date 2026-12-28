-- 26/12/26 · order-service · stop-loss entries (SL and SL-M), and what of an order has filled
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/26_26-12-26_stop_loss_entries.sql"
-- Needs: SQL 25 (run it first). Restart order-service after it.
--
-- trade_plans (live and paper): an entry may wait for a trigger (SL: then a limit order; SL_M: then a market
--         order). entry_trigger holds it; NULL for MARKET and LIMIT entries.
-- order_changes: plan_entry_trigger, the plan's new trigger once the change is done; NULL: unchanged.
-- broker_orders: filled_quantity (all of it once FILLED; fewer when the broker cancelled the rest) and
--         triggered_at, when a stop order's trigger was reached.
-- paper_orders: SL is allowed too; triggered: its trigger was reached and it waits at its limit.
-- One transaction: if any statement fails, nothing changes.

BEGIN;

ALTER TABLE live.trade_plans
    ADD COLUMN entry_trigger NUMERIC(14,2),
    DROP CONSTRAINT ck_trade_plans_entry,
    ADD CONSTRAINT ck_trade_plans_entry CHECK (entry_type IN ('MARKET', 'LIMIT', 'SL', 'SL_M'));
ALTER TABLE paper.trade_plans
    ADD COLUMN entry_trigger NUMERIC(14,2),
    DROP CONSTRAINT ck_trade_plans_entry,
    ADD CONSTRAINT ck_trade_plans_entry CHECK (entry_type IN ('MARKET', 'LIMIT', 'SL', 'SL_M'));

ALTER TABLE live.order_changes  ADD COLUMN plan_entry_trigger NUMERIC(14,2);
ALTER TABLE paper.order_changes ADD COLUMN plan_entry_trigger NUMERIC(14,2);

ALTER TABLE live.broker_orders
    ADD COLUMN filled_quantity INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN triggered_at    TIMESTAMPTZ;
ALTER TABLE paper.broker_orders
    ADD COLUMN filled_quantity INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN triggered_at    TIMESTAMPTZ;
UPDATE live.broker_orders  SET filled_quantity = quantity WHERE status = 'FILLED';
UPDATE paper.broker_orders SET filled_quantity = quantity WHERE status = 'FILLED';
ALTER TABLE live.broker_orders
    ADD CONSTRAINT ck_broker_orders_filled CHECK (filled_quantity BETWEEN 0 AND quantity);
ALTER TABLE paper.broker_orders
    ADD CONSTRAINT ck_broker_orders_filled CHECK (filled_quantity BETWEEN 0 AND quantity);

ALTER TABLE paper.paper_orders
    ADD COLUMN triggered BOOLEAN NOT NULL DEFAULT false,
    DROP CONSTRAINT ck_paper_orders_type,
    ADD CONSTRAINT ck_paper_orders_type CHECK (order_type IN ('MARKET', 'LIMIT', 'SL', 'SL_M'));

COMMIT;
