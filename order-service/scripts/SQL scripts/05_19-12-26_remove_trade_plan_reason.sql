-- 19/12/26 · order-service · remove "Why this trade?" (the written reason) from trade plans
-- Run: psql -h localhost -U postgres -d algotrade_order_db -f "order-service/scripts/SQL scripts/05_19-12-26_remove_trade_plan_reason.sql"

ALTER TABLE trade_plans DROP COLUMN reason;
