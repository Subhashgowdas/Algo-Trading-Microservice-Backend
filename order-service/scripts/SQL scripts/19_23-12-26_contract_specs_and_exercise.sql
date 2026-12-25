-- 23/12/26 · order-service · contract multipliers, freeze limits, STT on exercised options
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/19_23-12-26_contract_specs_and_exercise.sql"
-- Needs: SQL 17 and 18 (run them first). Restart order-service after it.
--
-- public.contract_multipliers: how many exchange units one quantity of a contract is, per broker, exchange and
--         underlying (MCX CRUDEOIL 100, CDS USDINR 1000 ...). Kite counts MCX and currency quantities in
--         contracts, and its instrument list does not carry the multiplier, so the admin keeps it
--         (POST /api/admin/contracts/multipliers). A contract on MCX, CDS or BCD with no multiplier cannot be
--         planned: its risk, value, P&L and charges would be wrong. NSE, BSE, NFO and BFO are always 1.
-- public.freeze_limits: the most one order may hold (the exchange's freeze quantity), per broker, exchange and
--         underlying (* for every underlying of the exchange). A plan above it is refused and sizing stops at
--         it, so every stop, target and exit can go out as a single order. None kept: no limit is checked.
-- Both are never updated or deleted: a change is a new row from its date, as with charge_rates.
-- trade_plans.multiplier, fill_charges.multiplier (live and paper): the multiplier the plan was decided and
--         each fill was charged with (1 for everything before this script).
-- charge_rates: a new segment OPT_EXERCISE, the charges of an option bought and exercised at expiry, on its
--         intrinsic value. Seeded with Zerodha's STT on exercise, 0.15% of the intrinsic value (in force from
--         1 Apr 2026 as zerodha.com support shows it on 23 Dec 2026). Check it there before running.
-- One transaction: if any statement fails, nothing changes.

BEGIN;

-- ---------------------------------------------------------------- 1. contract multipliers

CREATE TABLE public.contract_multipliers (
    id              BIGINT         GENERATED ALWAYS AS IDENTITY,
    broker_code     VARCHAR(20)    NOT NULL,                 -- whose quantities: ZERODHA
    exchange        VARCHAR(6)     NOT NULL,                 -- MCX, CDS, BCD
    underlying      VARCHAR(40)    NOT NULL,                 -- the list's name column: CRUDEOIL, GOLDM, USDINR
    multiplier      NUMERIC(14,4)  NOT NULL,                 -- units per quantity
    effective_from  TIMESTAMPTZ    NOT NULL,
    changed_by      BIGINT         NOT NULL,                 -- the admin's user id
    note            VARCHAR(300),
    created_at      TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_contract_multipliers          PRIMARY KEY (id),
    CONSTRAINT ck_contract_multipliers_broker   CHECK (broker_code ~ '^[A-Z][A-Z0-9_]{1,19}$' AND broker_code <> 'PAPER'),
    CONSTRAINT ck_contract_multipliers_exchange CHECK (exchange IN ('MCX', 'CDS', 'BCD')),
    CONSTRAINT ck_contract_multipliers_value    CHECK (multiplier > 0)
);
CREATE INDEX idx_contract_multipliers_lookup ON public.contract_multipliers (broker_code, exchange, underlying, effective_from DESC);

-- ---------------------------------------------------------------- 2. freeze limits

CREATE TABLE public.freeze_limits (
    id              BIGINT         GENERATED ALWAYS AS IDENTITY,
    broker_code     VARCHAR(20)    NOT NULL,
    exchange        VARCHAR(6)     NOT NULL,                 -- NSE, NFO, BFO, MCX, ...
    underlying      VARCHAR(40)    NOT NULL,                 -- NIFTY, BANKNIFTY, RELIANCE, or * for every underlying
    max_quantity    INTEGER        NOT NULL,                 -- the most one order may hold, in the broker's quantity
    effective_from  TIMESTAMPTZ    NOT NULL,
    changed_by      BIGINT         NOT NULL,
    note            VARCHAR(300),
    created_at      TIMESTAMPTZ    NOT NULL,

    CONSTRAINT pk_freeze_limits          PRIMARY KEY (id),
    CONSTRAINT ck_freeze_limits_broker   CHECK (broker_code ~ '^[A-Z][A-Z0-9_]{1,19}$' AND broker_code <> 'PAPER'),
    CONSTRAINT ck_freeze_limits_exchange CHECK (exchange ~ '^[A-Z]{2,6}$'),
    CONSTRAINT ck_freeze_limits_value    CHECK (max_quantity > 0)
);
CREATE INDEX idx_freeze_limits_lookup ON public.freeze_limits (broker_code, exchange, underlying, effective_from DESC);

-- ---------------------------------------------------------------- 3. what plans and fills were worked out with

ALTER TABLE live.trade_plans   ADD COLUMN multiplier NUMERIC(14,4) NOT NULL DEFAULT 1;
ALTER TABLE paper.trade_plans  ADD COLUMN multiplier NUMERIC(14,4) NOT NULL DEFAULT 1;
ALTER TABLE live.trade_plans   ADD CONSTRAINT ck_trade_plans_multiplier CHECK (multiplier > 0);
ALTER TABLE paper.trade_plans  ADD CONSTRAINT ck_trade_plans_multiplier CHECK (multiplier > 0);
ALTER TABLE live.fill_charges  ADD COLUMN multiplier NUMERIC(14,4) NOT NULL DEFAULT 1;
ALTER TABLE paper.fill_charges ADD COLUMN multiplier NUMERIC(14,4) NOT NULL DEFAULT 1;

-- ---------------------------------------------------------------- 4. STT on exercised options

ALTER TABLE public.charge_rates DROP CONSTRAINT ck_charge_rates_segment;
ALTER TABLE public.charge_rates ADD CONSTRAINT ck_charge_rates_segment
    CHECK (segment IN ('EQ_DELIVERY', 'EQ_INTRADAY', 'FUT', 'OPT', 'CUR_FUT', 'CUR_OPT', 'COM_FUT', 'COM_OPT', 'OPT_EXERCISE'));

-- An exercised long option: STT 0.15% of the intrinsic value (the BUY side is the holder). A short option that is
-- exercised pays no more STT. The value of an OPT_EXERCISE row is intrinsic value x quantity.
INSERT INTO public.charge_rates (broker_code, segment, exchange, component, side, percent, flat, cap, taxable,
                                 effective_from, changed_by, note, created_at)
VALUES ('ZERODHA', 'OPT_EXERCISE', '*', 'STT', 'BUY', 0.15, 0, NULL, FALSE,
        TIMESTAMPTZ '2026-12-23 00:00:00+05:30', 0, 'support.zerodha.com: STT on exercise, 23 Dec 2026', now());

COMMIT;
