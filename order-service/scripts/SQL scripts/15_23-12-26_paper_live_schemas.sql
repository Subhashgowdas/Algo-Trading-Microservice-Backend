-- 23/12/26 · order-service · paper and live trading kept apart: one schema each, the same tables in both
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/15_23-12-26_paper_live_schemas.sql"
--
-- Before: every plan, order and GTT in public, told apart only by broker_code; the paper account row was
--         every user's lock (live trading included); one kill switch per user for paper and live together.
-- Now:    live  : the trade tables of live brokers (ZERODHA, ...); no paper table at all.
--         paper : the same trade tables, for paper only, plus paper's own book (paper_accounts, paper_orders).
--         public: what both share: settings, instruments, watchlists, kill switches, the paper/live switch.
--         order-service runs each request and job in one of them (search_path "live, public" or
--         "paper, public"), so a paper action cannot read or change a live row, and the reverse.
--         Ids are counted per schema: paper plan 5 and live plan 5 are different plans.
-- One transaction: if any statement fails, nothing changes.

BEGIN;

CREATE SCHEMA live;
CREATE SCHEMA paper;

-- ---------------------------------------------------------------- 1. the trade tables move to live as they are
-- (ids, sequences, constraints, indexes and foreign keys move with them)

ALTER TABLE public.trade_plans   SET SCHEMA live;
ALTER TABLE public.plan_checks   SET SCHEMA live;
ALTER TABLE public.gtt_triggers  SET SCHEMA live;
ALTER TABLE public.broker_orders SET SCHEMA live;
ALTER TABLE public.order_changes SET SCHEMA live;
ALTER TABLE public.order_events  SET SCHEMA live;
ALTER TABLE public.baskets       SET SCHEMA live;
ALTER TABLE public.basket_items  SET SCHEMA live;

-- ---------------------------------------------------------------- 2. paper gets the same tables
-- LIKE ... INCLUDING ALL copies columns, defaults, identity (a sequence of its own), checks and indexes;
-- foreign keys are added after.

CREATE TABLE paper.trade_plans   (LIKE live.trade_plans   INCLUDING ALL);
CREATE TABLE paper.plan_checks   (LIKE live.plan_checks   INCLUDING ALL);
CREATE TABLE paper.gtt_triggers  (LIKE live.gtt_triggers  INCLUDING ALL);
CREATE TABLE paper.broker_orders (LIKE live.broker_orders INCLUDING ALL);
CREATE TABLE paper.order_changes (LIKE live.order_changes INCLUDING ALL);
CREATE TABLE paper.order_events  (LIKE live.order_events  INCLUDING ALL);
CREATE TABLE paper.baskets       (LIKE live.baskets       INCLUDING ALL);
CREATE TABLE paper.basket_items  (LIKE live.basket_items  INCLUDING ALL);

ALTER TABLE paper.plan_checks   ADD CONSTRAINT fk_plan_checks_plan        FOREIGN KEY (plan_id)   REFERENCES paper.trade_plans (id) ON DELETE CASCADE;
ALTER TABLE paper.gtt_triggers  ADD CONSTRAINT gtt_triggers_plan_id_fkey  FOREIGN KEY (plan_id)   REFERENCES paper.trade_plans (id);
ALTER TABLE paper.broker_orders ADD CONSTRAINT fk_broker_orders_plan      FOREIGN KEY (plan_id)   REFERENCES paper.trade_plans (id);
ALTER TABLE paper.broker_orders ADD CONSTRAINT broker_orders_gtt_id_fkey  FOREIGN KEY (gtt_id)    REFERENCES paper.gtt_triggers (id);
ALTER TABLE paper.order_changes ADD CONSTRAINT fk_order_changes_order     FOREIGN KEY (order_id)  REFERENCES paper.broker_orders (id);
ALTER TABLE paper.order_changes ADD CONSTRAINT fk_order_changes_plan      FOREIGN KEY (plan_id)   REFERENCES paper.trade_plans (id);
ALTER TABLE paper.basket_items  ADD CONSTRAINT basket_items_basket_id_fkey FOREIGN KEY (basket_id) REFERENCES paper.baskets (id) ON DELETE CASCADE;
ALTER TABLE paper.basket_items  ADD CONSTRAINT basket_items_plan_id_fkey  FOREIGN KEY (plan_id)   REFERENCES paper.trade_plans (id);
ALTER TABLE paper.basket_items  ADD CONSTRAINT basket_items_order_id_fkey FOREIGN KEY (order_id)  REFERENCES paper.broker_orders (id);

-- ---------------------------------------------------------------- 3. paper rows move from live to paper
-- (same ids; parents first, then children)

INSERT INTO paper.trade_plans   OVERRIDING SYSTEM VALUE SELECT * FROM live.trade_plans WHERE broker_code = 'PAPER';
INSERT INTO paper.plan_checks   SELECT * FROM live.plan_checks   WHERE plan_id IN (SELECT id FROM paper.trade_plans);
INSERT INTO paper.gtt_triggers  OVERRIDING SYSTEM VALUE SELECT * FROM live.gtt_triggers  WHERE plan_id IN (SELECT id FROM paper.trade_plans);
INSERT INTO paper.broker_orders OVERRIDING SYSTEM VALUE SELECT * FROM live.broker_orders WHERE plan_id IN (SELECT id FROM paper.trade_plans);
INSERT INTO paper.order_changes OVERRIDING SYSTEM VALUE SELECT * FROM live.order_changes WHERE plan_id IN (SELECT id FROM paper.trade_plans);
INSERT INTO paper.order_events  OVERRIDING SYSTEM VALUE SELECT * FROM live.order_events  WHERE plan_id IN (SELECT id FROM paper.trade_plans);
INSERT INTO paper.baskets       OVERRIDING SYSTEM VALUE SELECT * FROM live.baskets WHERE broker_code = 'PAPER';
INSERT INTO paper.basket_items  OVERRIDING SYSTEM VALUE SELECT * FROM live.basket_items  WHERE basket_id IN (SELECT id FROM paper.baskets);

DELETE FROM live.basket_items  WHERE basket_id IN (SELECT id FROM paper.baskets);
DELETE FROM live.baskets       WHERE broker_code = 'PAPER';
DELETE FROM live.order_events  WHERE plan_id IN (SELECT id FROM paper.trade_plans);
DELETE FROM live.order_changes WHERE plan_id IN (SELECT id FROM paper.trade_plans);
DELETE FROM live.broker_orders WHERE plan_id IN (SELECT id FROM paper.trade_plans);
DELETE FROM live.gtt_triggers  WHERE plan_id IN (SELECT id FROM paper.trade_plans);
DELETE FROM live.plan_checks   WHERE plan_id IN (SELECT id FROM paper.trade_plans);
DELETE FROM live.trade_plans   WHERE broker_code = 'PAPER';

-- paper's new id sequences continue after the moved rows
SELECT setval(pg_get_serial_sequence('paper.trade_plans',   'id'), COALESCE((SELECT max(id) FROM paper.trade_plans),   0) + 1, false);
SELECT setval(pg_get_serial_sequence('paper.gtt_triggers',  'id'), COALESCE((SELECT max(id) FROM paper.gtt_triggers),  0) + 1, false);
SELECT setval(pg_get_serial_sequence('paper.broker_orders', 'id'), COALESCE((SELECT max(id) FROM paper.broker_orders), 0) + 1, false);
SELECT setval(pg_get_serial_sequence('paper.order_changes', 'id'), COALESCE((SELECT max(id) FROM paper.order_changes), 0) + 1, false);
SELECT setval(pg_get_serial_sequence('paper.order_events',  'id'), COALESCE((SELECT max(id) FROM paper.order_events),  0) + 1, false);
SELECT setval(pg_get_serial_sequence('paper.baskets',       'id'), COALESCE((SELECT max(id) FROM paper.baskets),       0) + 1, false);
SELECT setval(pg_get_serial_sequence('paper.basket_items',  'id'), COALESCE((SELECT max(id) FROM paper.basket_items),  0) + 1, false);

-- The database itself refuses a row in the wrong schema.
ALTER TABLE paper.trade_plans   ADD CONSTRAINT ck_trade_plans_mode   CHECK (broker_code = 'PAPER');
ALTER TABLE paper.broker_orders ADD CONSTRAINT ck_broker_orders_mode CHECK (broker_code = 'PAPER');
ALTER TABLE paper.gtt_triggers  ADD CONSTRAINT ck_gtt_triggers_mode  CHECK (broker_code = 'PAPER');
ALTER TABLE paper.baskets       ADD CONSTRAINT ck_baskets_mode       CHECK (broker_code = 'PAPER');
ALTER TABLE live.trade_plans    ADD CONSTRAINT ck_trade_plans_mode   CHECK (broker_code <> 'PAPER');
ALTER TABLE live.broker_orders  ADD CONSTRAINT ck_broker_orders_mode CHECK (broker_code <> 'PAPER');
ALTER TABLE live.gtt_triggers   ADD CONSTRAINT ck_gtt_triggers_mode  CHECK (broker_code <> 'PAPER');
ALTER TABLE live.baskets        ADD CONSTRAINT ck_baskets_mode       CHECK (broker_code <> 'PAPER');

-- ---------------------------------------------------------------- 4. paper's own book moves to paper

ALTER TABLE public.paper_accounts SET SCHEMA paper;
ALTER TABLE public.paper_orders   SET SCHEMA paper;

-- ---------------------------------------------------------------- 5. the user's lock, one per schema
-- Every change to a user's plans and orders first locks this row, so they happen one at a time. Paper
-- and live lock separately: a paper action never waits for a live one.

CREATE TABLE live.account_locks (
    user_id     BIGINT       NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL,
    CONSTRAINT pk_account_locks PRIMARY KEY (user_id)
);
CREATE TABLE paper.account_locks (LIKE live.account_locks INCLUDING ALL);

-- ---------------------------------------------------------------- 6. kill switches per account, plus "stop everything"
-- scope: ALL (stop everything: paper and every live broker), PAPER, or a live broker's code (ZERODHA).
-- The platform switch is user 0, scope ALL. A user's existing switch becomes their "stop everything".

ALTER TABLE public.kill_switches ADD COLUMN scope VARCHAR(20) NOT NULL DEFAULT 'ALL';
ALTER TABLE public.kill_switches DROP CONSTRAINT pk_kill_switches;
ALTER TABLE public.kill_switches ADD CONSTRAINT pk_kill_switches PRIMARY KEY (user_id, scope);
ALTER TABLE public.kill_switches ADD CONSTRAINT ck_kill_switches_scope CHECK (scope ~ '^[A-Z][A-Z0-9_]{1,19}$');
ALTER TABLE public.kill_switches ALTER COLUMN scope DROP DEFAULT;

ALTER TABLE public.kill_switch_events ADD COLUMN scope VARCHAR(20) NOT NULL DEFAULT 'ALL';
ALTER TABLE public.kill_switch_events ALTER COLUMN scope DROP DEFAULT;

-- ---------------------------------------------------------------- 7. the paper/live switch
-- Which side the user is working on. No row: PAPER. Switching never touches running trades: live
-- stops, GTTs and square-offs go on while the user is in paper, and the reverse.

CREATE TABLE public.trader_modes (
    user_id     BIGINT       NOT NULL,
    mode        VARCHAR(5)   NOT NULL,
    version     BIGINT       NOT NULL DEFAULT 0,
    updated_at  TIMESTAMPTZ  NOT NULL,
    CONSTRAINT pk_trader_modes PRIMARY KEY (user_id),
    CONSTRAINT ck_trader_modes_mode CHECK (mode IN ('PAPER', 'LIVE'))
);

COMMIT;
