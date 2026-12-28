-- 25/12/26 · order-service · futures and options settled at expiry, from an instrument snapshot
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/22_25-12-26_expiry_settlement.sql"
-- Needs: SQL 21 (run it first). Restart order-service after it.
--
-- A future or option still open when it expires is closed by the exchange, not by an order: an NSE or BSE
-- contract at its settlement spot's close that day (an index contract in cash, a stock contract by delivering
-- the shares; an option at its intrinsic value, worthless out of the money). order-service settles such a plan
-- itself, the day after expiry, on the verified close; the trader settles an MCX, CDS or BCD one by hand.
--
-- trade_plans (live and paper): the instrument snapshot, taken from the broker's list when a future or option
--         plan is made (whose list, when, underlying, CE/PE/FUT, expiry, strike, lot size, CASH or PHYSICAL, and
--         the instrument whose close it settles on; all NULL for shares). Settlement reads only these, never the
--         list of the day, which drops a contract once it has expired. EXPIRED as an exit reason.
-- expiry_settlements (live and paper): how each expired plan was settled, for the audit (one row a plan,
--         written once): the snapshot, the settlement price, where it came from and whether it was verified,
--         the entry price, the profit, and the charges: the STT on an option bought and exercised, at the rates
--         of the settlement; nothing on one that expired worthless or was sold. Shares delivered by a stock
--         contract are not charged here.
-- One transaction: if any statement fails, nothing changes.

BEGIN;

ALTER TABLE live.trade_plans  ADD COLUMN snapshot_broker VARCHAR(20);
ALTER TABLE live.trade_plans  ADD COLUMN snapshot_at     TIMESTAMPTZ;
ALTER TABLE live.trade_plans  ADD COLUMN underlying      VARCHAR(40);
ALTER TABLE live.trade_plans  ADD COLUMN instrument_type VARCHAR(3);     -- CE, PE or FUT
ALTER TABLE live.trade_plans  ADD COLUMN expiry          DATE;
ALTER TABLE live.trade_plans  ADD COLUMN strike          NUMERIC(14,4);  -- NULL for a future
ALTER TABLE live.trade_plans  ADD COLUMN lot_size        INTEGER;
ALTER TABLE live.trade_plans  ADD COLUMN settlement_type VARCHAR(8);     -- CASH or PHYSICAL; NULL: settled by hand
ALTER TABLE live.trade_plans  ADD COLUMN settlement_spot VARCHAR(60);    -- e.g. NSE:NIFTY 50, NSE:INFY; NULL: settled by hand
ALTER TABLE paper.trade_plans ADD COLUMN snapshot_broker VARCHAR(20);
ALTER TABLE paper.trade_plans ADD COLUMN snapshot_at     TIMESTAMPTZ;
ALTER TABLE paper.trade_plans ADD COLUMN underlying      VARCHAR(40);
ALTER TABLE paper.trade_plans ADD COLUMN instrument_type VARCHAR(3);
ALTER TABLE paper.trade_plans ADD COLUMN expiry          DATE;
ALTER TABLE paper.trade_plans ADD COLUMN strike          NUMERIC(14,4);
ALTER TABLE paper.trade_plans ADD COLUMN lot_size        INTEGER;
ALTER TABLE paper.trade_plans ADD COLUMN settlement_type VARCHAR(8);
ALTER TABLE paper.trade_plans ADD COLUMN settlement_spot VARCHAR(60);

-- a snapshot is whole or absent; an option has a strike, a future none
ALTER TABLE live.trade_plans  ADD CONSTRAINT ck_trade_plans_snapshot CHECK (
    (snapshot_at IS NULL AND snapshot_broker IS NULL AND underlying IS NULL AND instrument_type IS NULL AND expiry IS NULL
        AND strike IS NULL AND lot_size IS NULL AND settlement_type IS NULL AND settlement_spot IS NULL)
    OR (snapshot_at IS NOT NULL AND snapshot_broker IS NOT NULL AND expiry IS NOT NULL AND lot_size > 0
        AND ((instrument_type IN ('CE', 'PE') AND strike > 0) OR (instrument_type = 'FUT' AND strike IS NULL))));
ALTER TABLE paper.trade_plans ADD CONSTRAINT ck_trade_plans_snapshot CHECK (
    (snapshot_at IS NULL AND snapshot_broker IS NULL AND underlying IS NULL AND instrument_type IS NULL AND expiry IS NULL
        AND strike IS NULL AND lot_size IS NULL AND settlement_type IS NULL AND settlement_spot IS NULL)
    OR (snapshot_at IS NOT NULL AND snapshot_broker IS NOT NULL AND expiry IS NOT NULL AND lot_size > 0
        AND ((instrument_type IN ('CE', 'PE') AND strike > 0) OR (instrument_type = 'FUT' AND strike IS NULL))));
ALTER TABLE live.trade_plans  ADD CONSTRAINT ck_trade_plans_settlement
    CHECK ((settlement_type IS NULL OR settlement_type IN ('CASH', 'PHYSICAL')) AND (settlement_spot IS NULL OR settlement_type IS NOT NULL));
ALTER TABLE paper.trade_plans ADD CONSTRAINT ck_trade_plans_settlement
    CHECK ((settlement_type IS NULL OR settlement_type IN ('CASH', 'PHYSICAL')) AND (settlement_spot IS NULL OR settlement_type IS NOT NULL));

ALTER TABLE live.trade_plans  DROP CONSTRAINT ck_trade_plans_exit;
ALTER TABLE paper.trade_plans DROP CONSTRAINT ck_trade_plans_exit;
ALTER TABLE live.trade_plans  ADD CONSTRAINT ck_trade_plans_exit
    CHECK (exit_reason IS NULL OR exit_reason IN ('STOP', 'TARGET', 'MANUAL', 'NO_STOP', 'SQUARE_OFF', 'EXPIRED'));
ALTER TABLE paper.trade_plans ADD CONSTRAINT ck_trade_plans_exit
    CHECK (exit_reason IS NULL OR exit_reason IN ('STOP', 'TARGET', 'MANUAL', 'NO_STOP', 'SQUARE_OFF', 'EXPIRED'));

-- the contracts still open, by expiry, for the settlement job
CREATE INDEX idx_trade_plans_expiring ON live.trade_plans  (expiry) WHERE expiry IS NOT NULL AND status IN ('PENDING_ENTRY', 'OPEN');
CREATE INDEX idx_trade_plans_expiring ON paper.trade_plans (expiry) WHERE expiry IS NOT NULL AND status IN ('PENDING_ENTRY', 'OPEN');

CREATE TABLE live.expiry_settlements (
    id               BIGINT         GENERATED ALWAYS AS IDENTITY,
    plan_id          BIGINT         NOT NULL,
    user_id          BIGINT         NOT NULL,
    broker_code      VARCHAR(20)    NOT NULL,
    rates_broker     VARCHAR(20),
    instrument       VARCHAR(50)    NOT NULL,
    side             VARCHAR(5)     NOT NULL,                 -- the plan's: LONG or SHORT
    -- the contract, as the plan's snapshot kept it
    underlying       VARCHAR(40),
    instrument_type  VARCHAR(3)     NOT NULL,                 -- CE, PE or FUT
    expiry           DATE           NOT NULL,
    strike           NUMERIC(14,4),                           -- NULL for a future
    settlement_type  VARCHAR(8),                              -- CASH or PHYSICAL (the snapshot's, or the trader's word where it had none); NULL: not known
    snapshot_broker  VARCHAR(20)    NOT NULL,                 -- whose list the snapshot came from
    snapshot_at      TIMESTAMPTZ    NOT NULL,                 -- when it was taken
    -- the price it settled at
    spot             VARCHAR(50),                             -- what the price is the close of (NSE:NIFTY 50); NULL when typed
    settle_price     NUMERIC(14,4)  NOT NULL,
    price_source     VARCHAR(120),                            -- e.g. Kite day close of NSE:NIFTY 50 on 2026-12-29; typed by the trader
    verified         BOOLEAN        NOT NULL,                 -- the exchange's close of a finished day, read from the broker
    manual           BOOLEAN        NOT NULL,                 -- the price was typed by the trader
    -- the result
    entry_price      NUMERIC(14,4),                           -- the plan's average entry
    value            NUMERIC(14,4)  NOT NULL,                 -- what one unit closed at: an option's intrinsic value, a future's price
    quantity         INTEGER        NOT NULL,
    multiplier       NUMERIC(14,4)  NOT NULL DEFAULT 1,
    realized_pnl     NUMERIC(16,2)  NOT NULL,                 -- before charges
    outcome          VARCHAR(10)    NOT NULL,
    -- the charges
    turnover         NUMERIC(18,2)  NOT NULL,                 -- value x quantity x multiplier
    brokerage        NUMERIC(14,2)  NOT NULL DEFAULT 0,
    stt              NUMERIC(14,2)  NOT NULL DEFAULT 0,
    exchange_fee     NUMERIC(14,2)  NOT NULL DEFAULT 0,
    sebi_fee         NUMERIC(14,2)  NOT NULL DEFAULT 0,
    stamp_duty       NUMERIC(14,2)  NOT NULL DEFAULT 0,
    ipft             NUMERIC(14,2)  NOT NULL DEFAULT 0,
    gst              NUMERIC(14,2)  NOT NULL DEFAULT 0,
    total            NUMERIC(14,2),                           -- NULL when not recorded
    recorded         BOOLEAN        NOT NULL,
    rate_ids         VARCHAR(300),
    note             VARCHAR(300),
    settled_at       TIMESTAMPTZ    NOT NULL,
    created_at       TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_expiry_settlements          PRIMARY KEY (id),
    CONSTRAINT uq_expiry_settlements_plan     UNIQUE (plan_id),
    CONSTRAINT ck_expiry_settlements_side     CHECK (side IN ('LONG', 'SHORT')),
    CONSTRAINT ck_expiry_settlements_type     CHECK (instrument_type IN ('CE', 'PE', 'FUT')),
    CONSTRAINT ck_expiry_settlements_settle   CHECK (settlement_type IS NULL OR settlement_type IN ('CASH', 'PHYSICAL')),
    CONSTRAINT ck_expiry_settlements_outcome  CHECK (outcome IN ('WORTHLESS', 'EXERCISED', 'ASSIGNED', 'SETTLED', 'DELIVERED')),
    CONSTRAINT ck_expiry_settlements_qty      CHECK (quantity > 0),
    CONSTRAINT ck_expiry_settlements_prices   CHECK (settle_price >= 0 AND value >= 0 AND multiplier > 0),
    CONSTRAINT ck_expiry_settlements_price    CHECK (manual OR verified),   -- an automatic settlement only ever on a verified price
    CONSTRAINT ck_expiry_settlements_total    CHECK (recorded = (total IS NOT NULL))
);
CREATE INDEX idx_expiry_settlements_at ON live.expiry_settlements (user_id, settled_at);

CREATE TABLE paper.expiry_settlements (LIKE live.expiry_settlements INCLUDING ALL);

ALTER TABLE live.expiry_settlements  ADD CONSTRAINT fk_expiry_settlements_plan FOREIGN KEY (plan_id) REFERENCES live.trade_plans (id);
ALTER TABLE paper.expiry_settlements ADD CONSTRAINT fk_expiry_settlements_plan FOREIGN KEY (plan_id) REFERENCES paper.trade_plans (id);
ALTER TABLE live.expiry_settlements  ADD CONSTRAINT ck_expiry_settlements_mode CHECK (broker_code <> 'PAPER');
ALTER TABLE paper.expiry_settlements ADD CONSTRAINT ck_expiry_settlements_mode CHECK (broker_code = 'PAPER');

COMMIT;
