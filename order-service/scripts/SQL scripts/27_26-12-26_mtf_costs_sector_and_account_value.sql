-- 26/12/26 · order-service · MTF charges and interest, sector limit, stop deadline, daily account value
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/27_26-12-26_mtf_costs_sector_and_account_value.sql"
-- Needs: SQL 26 (run it first). Restart order-service after it.
--
-- public.charge_rates: MTF gets a segment of its own, EQ_MTF: delivery's taxes and fees, its own brokerage, and
--         two charges of holding, not of a fill: INTEREST (percent a day of the amount borrowed) and PLEDGE
--         (rupees per stock, when the shares are pledged and again when they are unpledged). Zerodha's figures as
--         its support pages gave them on 26 Dec 2026: check them there, and add a new row for any that changed.
-- holding_costs (live and paper): the interest of each day an MTF position was held, and its pledge charges.
--         One row per plan, kind and day, written once.
-- trade_plans: sector (the company's sector, or the index a contract is on), for the "One sector" limit;
--         stop_within_seconds, the trader's rule when the plan was made, and stop_due_at: the stop must be at the
--         broker by then or the position is closed (NULL: it is there, or was never due).
-- account_values (live and paper): what each account was worth on each day (the day's last reading).
-- One transaction: if any statement fails, nothing changes.

BEGIN;

-- ---------------------------------------------------------------- 1. MTF rates

ALTER TABLE public.charge_rates
    DROP CONSTRAINT ck_charge_rates_segment,
    ADD CONSTRAINT ck_charge_rates_segment CHECK (segment IN ('EQ_DELIVERY', 'EQ_INTRADAY', 'EQ_MTF', 'FUT', 'OPT', 'CUR_FUT',
                                                              'CUR_OPT', 'COM_FUT', 'COM_OPT', 'OPT_EXERCISE')),
    DROP CONSTRAINT ck_charge_rates_component,
    ADD CONSTRAINT ck_charge_rates_component CHECK (component IN ('BROKERAGE', 'STT', 'EXCHANGE', 'SEBI', 'STAMP', 'IPFT', 'DP',
                                                                  'GST', 'INTEREST', 'PLEDGE'));

INSERT INTO public.charge_rates (broker_code, segment, exchange, component, side, percent, flat, cap, taxable,
                                 effective_from, changed_by, note, created_at)
SELECT broker_code, 'EQ_MTF', exchange, component, side, percent, flat, cap, taxable, effective_from, 0,
       'As delivery', now()
FROM public.charge_rates
WHERE broker_code = 'ZERODHA' AND segment = 'EQ_DELIVERY' AND component <> 'BROKERAGE';

INSERT INTO public.charge_rates (broker_code, segment, exchange, component, side, percent, flat, cap, taxable,
                                 effective_from, changed_by, note, created_at)
SELECT 'ZERODHA', 'EQ_MTF', '*', component, 'BOTH', percent, flat, cap, taxable,
       TIMESTAMPTZ '2026-12-23 00:00:00+05:30', 0, note, now()
FROM (VALUES
    ('BROKERAGE', 0.3,  0,  20::NUMERIC,   TRUE,  'MTF: 0.3% or Rs 20 an order, whichever is lower'),
    ('INTEREST',  0.04, 0,  NULL::NUMERIC, FALSE, 'MTF: a day, on the amount borrowed, from the day after the buy'),
    ('PLEDGE',    0,    15, NULL::NUMERIC, TRUE,  'MTF: per stock, when pledged and when unpledged')
) AS r (component, percent, flat, cap, taxable, note);

-- ---------------------------------------------------------------- 2. the cost of holding

CREATE TABLE live.holding_costs (
    id            BIGINT         GENERATED ALWAYS AS IDENTITY,
    plan_id       BIGINT         NOT NULL,
    user_id       BIGINT         NOT NULL,
    broker_code   VARCHAR(20)    NOT NULL,
    rates_broker  VARCHAR(20),
    instrument    VARCHAR(50)    NOT NULL,
    kind          VARCHAR(10)    NOT NULL,                  -- INTEREST, PLEDGE, UNPLEDGE
    day           DATE           NOT NULL,                  -- the day it is for
    borrowed      NUMERIC(16,2)  NOT NULL,                  -- what the broker funded: the position at its entry less the margin paid
    amount        NUMERIC(14,2)  NOT NULL DEFAULT 0,
    gst           NUMERIC(14,2)  NOT NULL DEFAULT 0,
    total         NUMERIC(14,2),                            -- NULL when no rate covered it (then nobody knows it)
    rate_ids      VARCHAR(300),
    at            TIMESTAMPTZ    NOT NULL,                  -- the start of that day; an unpledge: the sale
    created_at    TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_holding_costs       PRIMARY KEY (id),
    CONSTRAINT uq_holding_costs_day   UNIQUE (plan_id, kind, day),
    CONSTRAINT ck_holding_costs_kind  CHECK (kind IN ('INTEREST', 'PLEDGE', 'UNPLEDGE')),
    CONSTRAINT ck_holding_costs_money CHECK (borrowed >= 0 AND amount >= 0 AND gst >= 0)
);
CREATE INDEX idx_holding_costs_day ON live.holding_costs (at);

CREATE TABLE paper.holding_costs (LIKE live.holding_costs INCLUDING ALL);

ALTER TABLE live.holding_costs  ADD CONSTRAINT fk_holding_costs_plan FOREIGN KEY (plan_id) REFERENCES live.trade_plans (id);
ALTER TABLE paper.holding_costs ADD CONSTRAINT fk_holding_costs_plan FOREIGN KEY (plan_id) REFERENCES paper.trade_plans (id);
ALTER TABLE live.holding_costs  ADD CONSTRAINT ck_holding_costs_mode CHECK (broker_code <> 'PAPER');
ALTER TABLE paper.holding_costs ADD CONSTRAINT ck_holding_costs_mode CHECK (broker_code = 'PAPER');

-- ---------------------------------------------------------------- 3. sector and stop deadline

ALTER TABLE live.trade_plans
    ADD COLUMN sector              VARCHAR(60),
    ADD COLUMN stop_within_seconds INTEGER,
    ADD COLUMN stop_due_at         TIMESTAMPTZ;
ALTER TABLE paper.trade_plans
    ADD COLUMN sector              VARCHAR(60),
    ADD COLUMN stop_within_seconds INTEGER,
    ADD COLUMN stop_due_at         TIMESTAMPTZ;
CREATE INDEX idx_trade_plans_stop_due ON live.trade_plans (stop_due_at)  WHERE stop_due_at IS NOT NULL;
CREATE INDEX idx_trade_plans_stop_due ON paper.trade_plans (stop_due_at) WHERE stop_due_at IS NOT NULL;

-- ---------------------------------------------------------------- 4. what an account is worth, day by day

CREATE TABLE live.account_values (
    id              BIGINT         GENERATED ALWAYS AS IDENTITY,
    user_id         BIGINT         NOT NULL,
    broker_code     VARCHAR(20)    NOT NULL,
    day             DATE           NOT NULL,
    cash            NUMERIC(16,2)  NOT NULL,                -- free funds
    used_margin     NUMERIC(16,2)  NOT NULL,                -- set aside by open positions and waiting entries
    positions_pnl   NUMERIC(16,2)  NOT NULL,                -- of the open positions, at the last price
    holdings_cost   NUMERIC(16,2)  NOT NULL,                -- the demat shares at their average price
    holdings_value  NUMERIC(16,2)  NOT NULL,                -- and at the last price
    total           NUMERIC(16,2)  NOT NULL,
    read_at         TIMESTAMPTZ    NOT NULL,                -- the day's last reading

    CONSTRAINT pk_account_values     PRIMARY KEY (id),
    CONSTRAINT uq_account_values_day UNIQUE (user_id, broker_code, day)
);
CREATE TABLE paper.account_values (LIKE live.account_values INCLUDING ALL);
ALTER TABLE live.account_values  ADD CONSTRAINT ck_account_values_mode CHECK (broker_code <> 'PAPER');
ALTER TABLE paper.account_values ADD CONSTRAINT ck_account_values_mode CHECK (broker_code = 'PAPER');

COMMIT;
