-- 19/12/26 · order-service · orders keep their variety, product and validity; the SL order type
-- Run: psql -h localhost -U postgres -d algotrade_order_db -f "order-service/scripts/SQL scripts/07_19-12-26_order_variety_product_validity.sql"
-- Orders and plans already stored become what they were: regular CNC orders valid for the day.

-- Each order at the broker: how it was placed (it is cancelled under the same variety).
ALTER TABLE broker_orders
    ADD COLUMN variety            VARCHAR(10) NOT NULL DEFAULT 'REGULAR',  -- REGULAR, AMO, CO, ICEBERG or AUCTION
    ADD COLUMN product            VARCHAR(10) NOT NULL DEFAULT 'CNC',      -- CNC, MIS, NRML or MTF
    ADD COLUMN validity           VARCHAR(5)  NOT NULL DEFAULT 'DAY',      -- DAY, IOC or TTL
    ADD COLUMN validity_minutes   INTEGER,                                 -- TTL only
    ADD COLUMN disclosed_quantity INTEGER,                                 -- equity only; null: all of it
    ADD COLUMN iceberg_legs       INTEGER,                                 -- ICEBERG only
    ADD COLUMN auction_number     VARCHAR(10);                             -- AUCTION only

ALTER TABLE broker_orders DROP CONSTRAINT ck_broker_orders_type;
ALTER TABLE broker_orders
    ADD CONSTRAINT ck_broker_orders_type     CHECK (order_type IN ('MARKET', 'LIMIT', 'SL', 'SL_M')),
    ADD CONSTRAINT ck_broker_orders_variety  CHECK (variety IN ('REGULAR', 'AMO', 'CO', 'ICEBERG', 'AUCTION')),
    ADD CONSTRAINT ck_broker_orders_product  CHECK (product IN ('CNC', 'MIS', 'NRML', 'MTF')),
    ADD CONSTRAINT ck_broker_orders_validity CHECK (validity IN ('DAY', 'IOC', 'TTL')),
    ADD CONSTRAINT ck_broker_orders_ttl      CHECK ((validity = 'TTL') = (validity_minutes IS NOT NULL)),
    ADD CONSTRAINT ck_broker_orders_legs     CHECK ((variety = 'ICEBERG') = (iceberg_legs IS NOT NULL)),
    ADD CONSTRAINT ck_broker_orders_auction  CHECK ((variety = 'AUCTION') = (auction_number IS NOT NULL));

-- Each plan: the product of all its orders, and how its entry is placed
-- (stop, target and exit are always regular orders valid for the day).
ALTER TABLE trade_plans
    ADD COLUMN product                VARCHAR(10) NOT NULL DEFAULT 'CNC',
    ADD COLUMN entry_variety          VARCHAR(10) NOT NULL DEFAULT 'REGULAR',  -- REGULAR, AMO or ICEBERG
    ADD COLUMN entry_validity         VARCHAR(5)  NOT NULL DEFAULT 'DAY',
    ADD COLUMN entry_validity_minutes INTEGER,
    ADD COLUMN iceberg_legs           INTEGER;

ALTER TABLE trade_plans
    ADD CONSTRAINT ck_trade_plans_product  CHECK (product IN ('CNC', 'MIS', 'NRML', 'MTF')),
    ADD CONSTRAINT ck_trade_plans_variety  CHECK (entry_variety IN ('REGULAR', 'AMO', 'ICEBERG')),
    ADD CONSTRAINT ck_trade_plans_validity CHECK (entry_validity IN ('DAY', 'IOC', 'TTL')),
    ADD CONSTRAINT ck_trade_plans_ttl      CHECK ((entry_validity = 'TTL') = (entry_validity_minutes IS NOT NULL)),
    ADD CONSTRAINT ck_trade_plans_legs     CHECK ((entry_variety = 'ICEBERG') = (iceberg_legs IS NOT NULL));
