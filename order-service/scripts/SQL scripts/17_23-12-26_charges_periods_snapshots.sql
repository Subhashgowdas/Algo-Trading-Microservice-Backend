-- 23/12/26 · order-service · charges on every fill, paper slippage, paper periods, daily snapshots
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/17_23-12-26_charges_periods_snapshots.sql"
-- Needs: SQL 15 and 16 (run them first).
--
-- public.charge_rates: the brokerage, taxes and fees a broker's trades pay, kept by the admin
--         (POST /api/admin/charge-rates). Never updated or deleted: a change is a new row from its date, so
--         a fill is always priced with the rates of its own time. The rows below are Zerodha's as its
--         charges page (zerodha.com/charges) showed them on 23 Dec 2026, from that day. Check them there
--         before running, and add a new row for any that has changed.
-- fill_charges (live and paper): what each fill paid, worked out once, when it filled, and never again.
--         Paper uses the rates of its price feed's broker (Zerodha), so paper results pay what live would.
-- trade_plans.charges: the sum of its fills' charges. NULL: not recorded (plans from before today, or a
--         fill no rate covered); the net result is then unknown, never guessed.
-- paper.paper_accounts.slippage_percent: how much worse than the price a paper market or stop order
--         fills (0 = off, the default); paper_orders.market_price: the price it would have had.
-- paper.paper_periods: each run of the paper account. A reset ends one and starts the next; the old
--         period and its trades stay.
-- daily_snapshots (live and paper): each day's results per trader and account, written once after the day.
-- One transaction: if any statement fails, nothing changes.

BEGIN;

-- ---------------------------------------------------------------- 1. the rates

CREATE TABLE public.charge_rates (
    id              BIGINT         GENERATED ALWAYS AS IDENTITY,
    broker_code     VARCHAR(20)    NOT NULL,                 -- whose charges: ZERODHA
    segment         VARCHAR(20)    NOT NULL,                 -- EQ_DELIVERY, EQ_INTRADAY, FUT, OPT, CUR_FUT, CUR_OPT, COM_FUT, COM_OPT
    exchange        VARCHAR(6)     NOT NULL DEFAULT '*',     -- NSE, BSE, NFO, BFO, CDS, BCD, MCX, or * for every exchange
    component       VARCHAR(12)    NOT NULL,                 -- BROKERAGE, STT, EXCHANGE, SEBI, STAMP, IPFT, DP, GST
    side            VARCHAR(4)     NOT NULL,                 -- BUY, SELL or BOTH
    percent         NUMERIC(12,8)  NOT NULL DEFAULT 0,       -- of the fill's value (quantity x price); GST: of the taxable charges
    flat            NUMERIC(12,2)  NOT NULL DEFAULT 0,       -- rupees per fill (options brokerage, DP)
    cap             NUMERIC(12,2),                           -- at most this per fill (brokerage: "0.03% or Rs 20, whichever is lower")
    taxable         BOOLEAN        NOT NULL DEFAULT FALSE,   -- GST is charged on it
    effective_from  TIMESTAMPTZ    NOT NULL,
    changed_by      BIGINT         NOT NULL,                 -- the admin's user id (0: this script)
    note            VARCHAR(300),
    created_at      TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_charge_rates           PRIMARY KEY (id),
    CONSTRAINT ck_charge_rates_broker    CHECK (broker_code ~ '^[A-Z][A-Z0-9_]{1,19}$' AND broker_code <> 'PAPER'),
    CONSTRAINT ck_charge_rates_segment   CHECK (segment IN ('EQ_DELIVERY', 'EQ_INTRADAY', 'FUT', 'OPT', 'CUR_FUT', 'CUR_OPT',
                                                            'COM_FUT', 'COM_OPT')),
    CONSTRAINT ck_charge_rates_exchange  CHECK (exchange = '*' OR exchange ~ '^[A-Z]{2,6}$'),
    CONSTRAINT ck_charge_rates_component CHECK (component IN ('BROKERAGE', 'STT', 'EXCHANGE', 'SEBI', 'STAMP', 'IPFT', 'DP', 'GST')),
    CONSTRAINT ck_charge_rates_side      CHECK (side IN ('BUY', 'SELL', 'BOTH')),
    CONSTRAINT ck_charge_rates_amounts   CHECK (percent >= 0 AND percent <= 100 AND flat >= 0 AND (cap IS NULL OR cap >= 0))
);

CREATE INDEX idx_charge_rates_lookup ON public.charge_rates (broker_code, segment, component, effective_from DESC);

-- Zerodha, as zerodha.com/charges showed on 23 Dec 2026. SEBI Rs 10 per crore = 0.0001%;
-- IPFT Rs 0.01 per crore = 0.0000001%, Rs 0.05 per lakh = 0.00005%, Rs 2 per lakh = 0.002%.
-- GST 18% on brokerage, exchange, SEBI and IPFT. DP Rs 15.34 (GST included) once per scrip a day on a delivery sell.
INSERT INTO public.charge_rates (broker_code, segment, exchange, component, side, percent, flat, cap, taxable,
                                 effective_from, changed_by, note, created_at)
SELECT 'ZERODHA', segment, exchange, component, side, percent, flat, cap, taxable,
       TIMESTAMPTZ '2026-12-23 00:00:00+05:30', 0, 'zerodha.com/charges, 23 Dec 2026', now()
FROM (VALUES
    -- equity delivery: no brokerage
    ('EQ_DELIVERY', '*',   'STT',       'BOTH', 0.1,        0,     NULL::NUMERIC, FALSE),
    ('EQ_DELIVERY', 'NSE', 'EXCHANGE',  'BOTH', 0.00307,    0,     NULL, TRUE),
    ('EQ_DELIVERY', 'BSE', 'EXCHANGE',  'BOTH', 0.00375,    0,     NULL, TRUE),
    ('EQ_DELIVERY', '*',   'SEBI',      'BOTH', 0.0001,     0,     NULL, TRUE),
    ('EQ_DELIVERY', '*',   'STAMP',     'BUY',  0.015,      0,     NULL, FALSE),
    ('EQ_DELIVERY', 'NSE', 'IPFT',      'BOTH', 0.0000001,  0,     NULL, TRUE),
    ('EQ_DELIVERY', '*',   'DP',        'SELL', 0,          15.34, NULL, FALSE),
    ('EQ_DELIVERY', '*',   'GST',       'BOTH', 18,         0,     NULL, FALSE),
    -- equity intraday
    ('EQ_INTRADAY', '*',   'BROKERAGE', 'BOTH', 0.03,       0,     20,   TRUE),
    ('EQ_INTRADAY', '*',   'STT',       'SELL', 0.025,      0,     NULL, FALSE),
    ('EQ_INTRADAY', 'NSE', 'EXCHANGE',  'BOTH', 0.00307,    0,     NULL, TRUE),
    ('EQ_INTRADAY', 'BSE', 'EXCHANGE',  'BOTH', 0.00375,    0,     NULL, TRUE),
    ('EQ_INTRADAY', '*',   'SEBI',      'BOTH', 0.0001,     0,     NULL, TRUE),
    ('EQ_INTRADAY', '*',   'STAMP',     'BUY',  0.003,      0,     NULL, FALSE),
    ('EQ_INTRADAY', 'NSE', 'IPFT',      'BOTH', 0.0000001,  0,     NULL, TRUE),
    ('EQ_INTRADAY', '*',   'GST',       'BOTH', 18,         0,     NULL, FALSE),
    -- equity futures
    ('FUT',         '*',   'BROKERAGE', 'BOTH', 0.03,       0,     20,   TRUE),
    ('FUT',         '*',   'STT',       'SELL', 0.05,       0,     NULL, FALSE),
    ('FUT',         'NFO', 'EXCHANGE',  'BOTH', 0.00183,    0,     NULL, TRUE),
    ('FUT',         '*',   'SEBI',      'BOTH', 0.0001,     0,     NULL, TRUE),
    ('FUT',         '*',   'STAMP',     'BUY',  0.002,      0,     NULL, FALSE),
    ('FUT',         'NFO', 'IPFT',      'BOTH', 0.0000001,  0,     NULL, TRUE),
    ('FUT',         '*',   'GST',       'BOTH', 18,         0,     NULL, FALSE),
    -- equity options (the value of an option fill is its premium)
    ('OPT',         '*',   'BROKERAGE', 'BOTH', 0,          20,    NULL, TRUE),
    ('OPT',         '*',   'STT',       'SELL', 0.15,       0,     NULL, FALSE),
    ('OPT',         'NFO', 'EXCHANGE',  'BOTH', 0.03553,    0,     NULL, TRUE),
    ('OPT',         'BFO', 'EXCHANGE',  'BOTH', 0.0325,     0,     NULL, TRUE),
    ('OPT',         '*',   'SEBI',      'BOTH', 0.0001,     0,     NULL, TRUE),
    ('OPT',         '*',   'STAMP',     'BUY',  0.003,      0,     NULL, FALSE),
    ('OPT',         'NFO', 'IPFT',      'BOTH', 0.0000001,  0,     NULL, TRUE),
    ('OPT',         '*',   'GST',       'BOTH', 18,         0,     NULL, FALSE),
    -- currency
    ('CUR_FUT',     '*',   'BROKERAGE', 'BOTH', 0.03,       0,     20,   TRUE),
    ('CUR_FUT',     'CDS', 'EXCHANGE',  'BOTH', 0.00035,    0,     NULL, TRUE),
    ('CUR_FUT',     'BCD', 'EXCHANGE',  'BOTH', 0.00045,    0,     NULL, TRUE),
    ('CUR_FUT',     '*',   'SEBI',      'BOTH', 0.0001,     0,     NULL, TRUE),
    ('CUR_FUT',     '*',   'STAMP',     'BUY',  0.0001,     0,     NULL, FALSE),
    ('CUR_FUT',     'CDS', 'IPFT',      'BOTH', 0.00005,    0,     NULL, TRUE),
    ('CUR_FUT',     '*',   'GST',       'BOTH', 18,         0,     NULL, FALSE),
    ('CUR_OPT',     '*',   'BROKERAGE', 'BOTH', 0,          20,    NULL, TRUE),
    ('CUR_OPT',     'CDS', 'EXCHANGE',  'BOTH', 0.0311,     0,     NULL, TRUE),
    ('CUR_OPT',     'BCD', 'EXCHANGE',  'BOTH', 0.001,      0,     NULL, TRUE),
    ('CUR_OPT',     '*',   'SEBI',      'BOTH', 0.0001,     0,     NULL, TRUE),
    ('CUR_OPT',     '*',   'STAMP',     'BUY',  0.0001,     0,     NULL, FALSE),
    ('CUR_OPT',     'CDS', 'IPFT',      'BOTH', 0.002,      0,     NULL, TRUE),
    ('CUR_OPT',     '*',   'GST',       'BOTH', 18,         0,     NULL, FALSE),
    -- commodity (non-agri: CTT and SEBI as for non-agricultural contracts)
    ('COM_FUT',     '*',   'BROKERAGE', 'BOTH', 0.03,       0,     20,   TRUE),
    ('COM_FUT',     '*',   'STT',       'SELL', 0.01,       0,     NULL, FALSE),
    ('COM_FUT',     'MCX', 'EXCHANGE',  'BOTH', 0.0021,     0,     NULL, TRUE),
    ('COM_FUT',     '*',   'SEBI',      'BOTH', 0.0001,     0,     NULL, TRUE),
    ('COM_FUT',     '*',   'STAMP',     'BUY',  0.002,      0,     NULL, FALSE),
    ('COM_FUT',     '*',   'GST',       'BOTH', 18,         0,     NULL, FALSE),
    ('COM_OPT',     '*',   'BROKERAGE', 'BOTH', 0,          20,    NULL, TRUE),
    ('COM_OPT',     '*',   'STT',       'SELL', 0.05,       0,     NULL, FALSE),
    ('COM_OPT',     'MCX', 'EXCHANGE',  'BOTH', 0.0418,     0,     NULL, TRUE),
    ('COM_OPT',     '*',   'SEBI',      'BOTH', 0.0001,     0,     NULL, TRUE),
    ('COM_OPT',     '*',   'STAMP',     'BUY',  0.003,      0,     NULL, FALSE),
    ('COM_OPT',     '*',   'GST',       'BOTH', 18,         0,     NULL, FALSE)
) AS r (segment, exchange, component, side, percent, flat, cap, taxable);

-- ---------------------------------------------------------------- 2. charges on every fill

CREATE TABLE live.fill_charges (
    id            BIGINT         GENERATED ALWAYS AS IDENTITY,
    order_id      BIGINT         NOT NULL,                   -- the filled order (one row per fill)
    plan_id       BIGINT         NOT NULL,
    user_id       BIGINT         NOT NULL,
    broker_code   VARCHAR(20)    NOT NULL,                   -- where it filled (PAPER, ZERODHA)
    rates_broker  VARCHAR(20),                               -- whose rates priced it (paper: its feed's broker)
    instrument    VARCHAR(50)    NOT NULL,
    segment       VARCHAR(20),
    side          VARCHAR(4)     NOT NULL,
    quantity      INTEGER        NOT NULL,
    price         NUMERIC(14,2)  NOT NULL,
    turnover      NUMERIC(18,2)  NOT NULL,
    brokerage     NUMERIC(14,2)  NOT NULL DEFAULT 0,
    stt           NUMERIC(14,2)  NOT NULL DEFAULT 0,
    exchange_fee  NUMERIC(14,2)  NOT NULL DEFAULT 0,
    sebi_fee      NUMERIC(14,2)  NOT NULL DEFAULT 0,
    stamp_duty    NUMERIC(14,2)  NOT NULL DEFAULT 0,
    ipft          NUMERIC(14,2)  NOT NULL DEFAULT 0,
    dp_charge     NUMERIC(14,2)  NOT NULL DEFAULT 0,
    gst           NUMERIC(14,2)  NOT NULL DEFAULT 0,
    total         NUMERIC(14,2),                             -- NULL when not recorded
    recorded      BOOLEAN        NOT NULL,                   -- FALSE: no rate covered it (see note)
    rate_ids      VARCHAR(300),                              -- the charge_rates rows used, e.g. "12,13,15"
    note          VARCHAR(300),
    filled_at     TIMESTAMPTZ    NOT NULL,
    created_at    TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_fill_charges        PRIMARY KEY (id),
    CONSTRAINT uq_fill_charges_order  UNIQUE (order_id),
    CONSTRAINT ck_fill_charges_side   CHECK (side IN ('BUY', 'SELL')),
    CONSTRAINT ck_fill_charges_total  CHECK (recorded = (total IS NOT NULL))
);
CREATE INDEX idx_fill_charges_plan ON live.fill_charges (plan_id);
CREATE INDEX idx_fill_charges_user_day ON live.fill_charges (user_id, filled_at);

CREATE TABLE paper.fill_charges (LIKE live.fill_charges INCLUDING ALL);

ALTER TABLE live.fill_charges  ADD CONSTRAINT fk_fill_charges_order FOREIGN KEY (order_id) REFERENCES live.broker_orders (id);
ALTER TABLE live.fill_charges  ADD CONSTRAINT fk_fill_charges_plan  FOREIGN KEY (plan_id)  REFERENCES live.trade_plans (id);
ALTER TABLE paper.fill_charges ADD CONSTRAINT fk_fill_charges_order FOREIGN KEY (order_id) REFERENCES paper.broker_orders (id);
ALTER TABLE paper.fill_charges ADD CONSTRAINT fk_fill_charges_plan  FOREIGN KEY (plan_id)  REFERENCES paper.trade_plans (id);
ALTER TABLE live.fill_charges  ADD CONSTRAINT ck_fill_charges_mode CHECK (broker_code <> 'PAPER');
ALTER TABLE paper.fill_charges ADD CONSTRAINT ck_fill_charges_mode CHECK (broker_code = 'PAPER');

-- every plan's charges; NULL for the plans from before (not recorded)
ALTER TABLE live.trade_plans  ADD COLUMN charges NUMERIC(16,2);
ALTER TABLE paper.trade_plans ADD COLUMN charges NUMERIC(16,2);

-- ---------------------------------------------------------------- 3. paper slippage

ALTER TABLE paper.paper_accounts ADD COLUMN slippage_percent NUMERIC(6,4) NOT NULL DEFAULT 0;
ALTER TABLE paper.paper_accounts ADD CONSTRAINT ck_paper_accounts_slippage CHECK (slippage_percent >= 0 AND slippage_percent <= 1);
ALTER TABLE paper.paper_orders ADD COLUMN market_price NUMERIC(14,2);

-- ---------------------------------------------------------------- 4. paper periods
-- The first period of an existing account starts when the account was made; the next reset ends it.

CREATE TABLE paper.paper_periods (
    id                BIGINT         GENERATED ALWAYS AS IDENTITY,
    user_id           BIGINT         NOT NULL,
    number            INTEGER        NOT NULL,              -- 1, 2, 3 ... per trader
    starting_capital  NUMERIC(16,2)  NOT NULL,
    started_at        TIMESTAMPTZ    NOT NULL,
    ended_at          TIMESTAMPTZ,                          -- NULL: the current period
    ending_cash       NUMERIC(16,2),                        -- the rest: frozen when the period ends
    trades            INTEGER,
    wins              INTEGER,
    gross_pnl         NUMERIC(16,2),
    charges           NUMERIC(16,2),                        -- NULL: some trade's charges were not recorded
    net_pnl           NUMERIC(16,2),

    CONSTRAINT pk_paper_periods        PRIMARY KEY (id),
    CONSTRAINT uq_paper_periods_number UNIQUE (user_id, number),
    CONSTRAINT ck_paper_periods_dates  CHECK (ended_at IS NULL OR ended_at >= started_at)
);
CREATE UNIQUE INDEX uq_paper_periods_current ON paper.paper_periods (user_id) WHERE ended_at IS NULL;

INSERT INTO paper.paper_periods (user_id, number, starting_capital, started_at)
SELECT user_id, 1, starting_capital, created_at FROM paper.paper_accounts;

-- ---------------------------------------------------------------- 5. daily snapshots

CREATE TABLE live.daily_snapshots (
    id           BIGINT         GENERATED ALWAYS AS IDENTITY,
    user_id      BIGINT         NOT NULL,
    broker_code  VARCHAR(20)    NOT NULL,
    day          DATE           NOT NULL,                   -- in IST
    trades       INTEGER        NOT NULL,                   -- positions closed that day
    wins         INTEGER        NOT NULL,
    losses       INTEGER        NOT NULL,
    gross_pnl    NUMERIC(16,2)  NOT NULL,
    charges      NUMERIC(16,2),                             -- every fill of the day; NULL: one was not recorded
    net_pnl      NUMERIC(16,2),
    fills        INTEGER        NOT NULL,
    cash_end     NUMERIC(16,2),                             -- paper: the account's cash at the day's end
    created_at   TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_daily_snapshots     PRIMARY KEY (id),
    CONSTRAINT uq_daily_snapshots_day UNIQUE (user_id, broker_code, day)
);
CREATE TABLE paper.daily_snapshots (LIKE live.daily_snapshots INCLUDING ALL);
ALTER TABLE live.daily_snapshots  ADD CONSTRAINT ck_daily_snapshots_mode CHECK (broker_code <> 'PAPER');
ALTER TABLE paper.daily_snapshots ADD CONSTRAINT ck_daily_snapshots_mode CHECK (broker_code = 'PAPER');

COMMIT;
