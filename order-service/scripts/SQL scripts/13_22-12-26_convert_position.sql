-- 22/12/26 · order-service · converting an open position's product (MIS to CNC or NRML, and back)
-- Run: psql -h localhost -U postgres -d algotrade_order_db -f "order-service/scripts/SQL scripts/13_22-12-26_convert_position.sql"

-- A conversion takes the stop and target off, re-books the position at the broker, then puts them back in the
-- new product. While it is on its way, these say where it stands; all null when there is none.
ALTER TABLE trade_plans
    ADD COLUMN convert_to            VARCHAR(10),               -- the product asked for
    ADD COLUMN convert_requested_at  TIMESTAMPTZ,
    ADD COLUMN convert_sent_at       TIMESTAMPTZ,               -- sent to the broker (protection is off until it settles)
    ADD COLUMN convert_lookups       INTEGER     NOT NULL DEFAULT 0,
    ADD COLUMN convert_next_check_at TIMESTAMPTZ,               -- no answer: when the broker's positions are read again
    ADD CONSTRAINT ck_trade_plans_convert_to CHECK (convert_to IS NULL OR convert_to IN ('CNC', 'MIS', 'NRML', 'MTF'));

CREATE INDEX idx_trade_plans_converting ON trade_plans (convert_next_check_at) WHERE convert_requested_at IS NOT NULL;
