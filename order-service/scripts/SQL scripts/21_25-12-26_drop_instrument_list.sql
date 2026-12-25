-- 25/12/26 · order-service · the instrument list moves to market-data-service (one owner, kept in memory there)
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/21_25-12-26_drop_instrument_list.sql"
--
-- order-service no longer downloads or stores a broker's instrument list: /api/instruments asks
-- market-data-service, which loads Kite's list with the trader's own login. Nothing else reads these
-- tables. They only held a copy of the broker's list, which is downloaded again every day.
-- The pg_trgm extension (06) stays: dropping it needs the database owner and nothing is gained.

BEGIN;

DROP INDEX IF EXISTS idx_instruments_search;
DROP TABLE IF EXISTS instruments;
DROP TABLE IF EXISTS instrument_lists;

COMMIT;
