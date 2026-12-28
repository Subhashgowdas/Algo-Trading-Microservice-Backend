-- 21/12/26 · order-service · intraday (MIS) plans: AlgoTrade closes them before the broker's square-off
-- Run: psql -h localhost -U postgres -d algotrade_order_db -f "order-service/scripts/SQL scripts/10_21-12-26_intraday_square_off.sql"

-- A position can now close for one more reason: SQUARE_OFF, our exit of an intraday position a few
-- minutes before the broker would square it off (and cancel its stop and target with it).
ALTER TABLE trade_plans DROP CONSTRAINT ck_trade_plans_exit;
ALTER TABLE trade_plans
    ADD CONSTRAINT ck_trade_plans_exit CHECK (exit_reason IS NULL OR exit_reason IN ('STOP', 'TARGET', 'MANUAL', 'NO_STOP', 'SQUARE_OFF'));
