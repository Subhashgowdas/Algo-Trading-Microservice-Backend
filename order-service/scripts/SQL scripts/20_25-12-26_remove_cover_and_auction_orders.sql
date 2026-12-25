-- 25/12/26 · order-service · cover (CO) and auction orders are gone: a plan never used them
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/20_25-12-26_remove_cover_and_auction_orders.sql"
-- Stops without changing anything if either schema still holds such an order.

BEGIN;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM live.broker_orders  WHERE variety IN ('CO', 'AUCTION'))
    OR EXISTS (SELECT 1 FROM paper.broker_orders WHERE variety IN ('CO', 'AUCTION')) THEN
        RAISE EXCEPTION 'Cover or auction orders are stored: settle them before running this script';
    END IF;
END $$;

ALTER TABLE live.broker_orders
    DROP CONSTRAINT ck_broker_orders_auction,
    DROP CONSTRAINT ck_broker_orders_variety,
    DROP COLUMN auction_number,
    ADD CONSTRAINT ck_broker_orders_variety CHECK (variety IN ('REGULAR', 'AMO', 'ICEBERG'));

ALTER TABLE paper.broker_orders
    DROP CONSTRAINT ck_broker_orders_auction,
    DROP CONSTRAINT ck_broker_orders_variety,
    DROP COLUMN auction_number,
    ADD CONSTRAINT ck_broker_orders_variety CHECK (variety IN ('REGULAR', 'AMO', 'ICEBERG'));

COMMIT;
