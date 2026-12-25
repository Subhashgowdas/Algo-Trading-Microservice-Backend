-- 23/12/26 · order-service · same-day delivery trades charged as intraday
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/18_23-12-26_same_day_delivery_netting.sql"
-- Needs: SQL 17 (run it first). Restart order-service after it.
--
-- Shares bought and sold on the same day (CNC or MTF) are not delivered: as on a contract note, that
-- quantity is charged as intraday (STT on the sell only, intraday brokerage and stamp duty, no DP).
-- The buy is often charged before the sell happens, at delivery rates. Its saved charges never change:
-- the correction is a row of its own.
--
-- fill_charges.intraday_quantity: how much of the fill was charged as intraday when it was recorded
--         (it met the day's opposite delivery fills, oldest first).
-- charge_adjustments (live and paper): the correction of an earlier fill of the same scrip and day, made
--         when a later opposite fill met it: intraday charges minus the delivery charges it paid, for that
--         quantity, at the rates of its own time; and the DP charge given back once no shares leave the
--         demat that day. Added to its plan's charges (and on paper to the cash). Written once.
-- One transaction: if any statement fails, nothing changes.

BEGIN;

ALTER TABLE live.fill_charges  ADD COLUMN intraday_quantity INTEGER NOT NULL DEFAULT 0;
ALTER TABLE paper.fill_charges ADD COLUMN intraday_quantity INTEGER NOT NULL DEFAULT 0;
ALTER TABLE live.fill_charges  ADD CONSTRAINT ck_fill_charges_intraday CHECK (intraday_quantity BETWEEN 0 AND quantity);
ALTER TABLE paper.fill_charges ADD CONSTRAINT ck_fill_charges_intraday CHECK (intraday_quantity BETWEEN 0 AND quantity);

-- a scrip's fills of one day, for netting
CREATE INDEX idx_fill_charges_scrip_day ON live.fill_charges  (user_id, instrument, filled_at);
CREATE INDEX idx_fill_charges_scrip_day ON paper.fill_charges (user_id, instrument, filled_at);

CREATE TABLE live.charge_adjustments (
    id                  BIGINT         GENERATED ALWAYS AS IDENTITY,
    order_id            BIGINT         NOT NULL,                 -- the earlier fill corrected
    caused_by_order_id  BIGINT         NOT NULL,                 -- the later fill that met it
    plan_id             BIGINT         NOT NULL,                 -- the corrected fill's plan
    user_id             BIGINT         NOT NULL,
    broker_code         VARCHAR(20)    NOT NULL,
    rates_broker        VARCHAR(20),
    instrument          VARCHAR(50)    NOT NULL,
    side                VARCHAR(4)     NOT NULL,                 -- the corrected fill's side
    quantity            INTEGER        NOT NULL,                 -- now intraday (0: only the DP given back)
    price               NUMERIC(14,2)  NOT NULL,
    turnover            NUMERIC(18,2)  NOT NULL,
    brokerage           NUMERIC(14,2)  NOT NULL DEFAULT 0,       -- each: what changes (negative: given back)
    stt                 NUMERIC(14,2)  NOT NULL DEFAULT 0,
    exchange_fee        NUMERIC(14,2)  NOT NULL DEFAULT 0,
    sebi_fee            NUMERIC(14,2)  NOT NULL DEFAULT 0,
    stamp_duty          NUMERIC(14,2)  NOT NULL DEFAULT 0,
    ipft                NUMERIC(14,2)  NOT NULL DEFAULT 0,
    dp_charge           NUMERIC(14,2)  NOT NULL DEFAULT 0,
    gst                 NUMERIC(14,2)  NOT NULL DEFAULT 0,
    total               NUMERIC(14,2),                           -- NULL when not recorded
    recorded            BOOLEAN        NOT NULL,
    rate_ids            VARCHAR(300),
    note                VARCHAR(300),
    at                  TIMESTAMPTZ    NOT NULL,                 -- when the later fill filled
    created_at          TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_charge_adjustments        PRIMARY KEY (id),
    CONSTRAINT uq_charge_adjustments_pair   UNIQUE (order_id, caused_by_order_id),
    CONSTRAINT ck_charge_adjustments_side   CHECK (side IN ('BUY', 'SELL')),
    CONSTRAINT ck_charge_adjustments_qty    CHECK (quantity >= 0),
    CONSTRAINT ck_charge_adjustments_total  CHECK (recorded = (total IS NOT NULL))
);
CREATE INDEX idx_charge_adjustments_plan ON live.charge_adjustments (plan_id);
CREATE INDEX idx_charge_adjustments_at   ON live.charge_adjustments (user_id, at);

CREATE TABLE paper.charge_adjustments (LIKE live.charge_adjustments INCLUDING ALL);

ALTER TABLE live.charge_adjustments  ADD CONSTRAINT fk_charge_adjustments_fill   FOREIGN KEY (order_id)           REFERENCES live.fill_charges (order_id);
ALTER TABLE live.charge_adjustments  ADD CONSTRAINT fk_charge_adjustments_cause  FOREIGN KEY (caused_by_order_id) REFERENCES live.broker_orders (id);
ALTER TABLE live.charge_adjustments  ADD CONSTRAINT fk_charge_adjustments_plan   FOREIGN KEY (plan_id)            REFERENCES live.trade_plans (id);
ALTER TABLE paper.charge_adjustments ADD CONSTRAINT fk_charge_adjustments_fill   FOREIGN KEY (order_id)           REFERENCES paper.fill_charges (order_id);
ALTER TABLE paper.charge_adjustments ADD CONSTRAINT fk_charge_adjustments_cause  FOREIGN KEY (caused_by_order_id) REFERENCES paper.broker_orders (id);
ALTER TABLE paper.charge_adjustments ADD CONSTRAINT fk_charge_adjustments_plan   FOREIGN KEY (plan_id)            REFERENCES paper.trade_plans (id);
ALTER TABLE live.charge_adjustments  ADD CONSTRAINT ck_charge_adjustments_mode CHECK (broker_code <> 'PAPER');
ALTER TABLE paper.charge_adjustments ADD CONSTRAINT ck_charge_adjustments_mode CHECK (broker_code = 'PAPER');

COMMIT;
