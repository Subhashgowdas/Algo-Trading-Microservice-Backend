-- 26/12/26 · order-service · converting a position sets aside its new product's margin
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/24_26-12-26_conversion_margin.sql"
-- Needs: SQL 23 (run it first). Restart order-service after it.
--
-- Holding an intraday (MIS) position overnight needs more margin than it was opened with (shares: their full
-- value). order-service now asks what the new product needs, refuses the conversion when the available margin
-- is short, and sets the difference aside once the conversion is done.
--
-- trade_plans (live and paper): convert_margin, what the position sets aside once converted; NULL when no
--         conversion is on its way.
-- One transaction: if any statement fails, nothing changes.

BEGIN;

ALTER TABLE live.trade_plans  ADD COLUMN convert_margin NUMERIC(16,2);
ALTER TABLE paper.trade_plans ADD COLUMN convert_margin NUMERIC(16,2);

COMMIT;
