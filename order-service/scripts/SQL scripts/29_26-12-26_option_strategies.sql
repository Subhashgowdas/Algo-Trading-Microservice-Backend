-- 26/12/26 · order-service · Option strategies: several legs placed, watched and closed as one
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/29_26-12-26_option_strategies.sql"
-- Needs: SQL 28 (run it first). Restart order-service after it.
--
-- option_strategies (live and paper): one row per strategy placed. Its legs are trade_plans; it carries what is
--         one for all of them: the stop-loss and target on their combined profit, the margin, the risk, its state.
-- trade_plans: strategy_id (NULL: a plan of its own). A leg has no stop or target of its own, so those two may be
--         NULL for a leg, and only for a leg. exit_reason gets UNWOUND: closed because the strategy could not be
--         opened whole.
-- public.workspace_documents: a new kind, STRATEGY: strategies kept to use again.
-- One transaction: if any statement fails, nothing changes.

BEGIN;

CREATE TABLE live.option_strategies (
    id              BIGINT         GENERATED ALWAYS AS IDENTITY,
    user_id         BIGINT         NOT NULL,
    broker_code     VARCHAR(20)    NOT NULL,
    name            VARCHAR(60)    NOT NULL,
    underlying      VARCHAR(40)    NOT NULL,
    product         VARCHAR(10)    NOT NULL,
    stop_loss       NUMERIC(16,2),                          -- closes all legs at this combined loss; NULL: the most it can lose is known
    target          NUMERIC(16,2),                          -- closes all legs at this combined profit; NULL: none
    max_loss        NUMERIC(16,2),                          -- at expiry, from the prices it was decided at; NULL: not limited
    risk_amount     NUMERIC(16,2)  NOT NULL,
    margin          NUMERIC(16,2)  NOT NULL,                -- for all legs together, as the broker priced them
    status          VARCHAR(10)    NOT NULL,                -- PLACING, OPEN, CLOSING, CLOSED, FAILED (never whole)
    status_message  VARCHAR(300),
    exit_reason     VARCHAR(10),
    client_key      VARCHAR(64)    NOT NULL,
    due_at          TIMESTAMPTZ,                            -- PLACING: whole by then, or closed again; CLOSING: when it is tried again
    created_at      TIMESTAMPTZ    NOT NULL,
    opened_at       TIMESTAMPTZ,
    closed_at       TIMESTAMPTZ,
    updated_at      TIMESTAMPTZ    NOT NULL,
    version         BIGINT         NOT NULL,
    CONSTRAINT pk_option_strategies PRIMARY KEY (id),
    CONSTRAINT uq_option_strategies_client_key UNIQUE (user_id, client_key),
    CONSTRAINT ck_option_strategies_status CHECK (status IN ('PLACING', 'OPEN', 'CLOSING', 'CLOSED', 'FAILED')),
    CONSTRAINT ck_option_strategies_exit   CHECK (exit_reason IS NULL OR exit_reason IN ('STOP', 'TARGET', 'MANUAL', 'NO_STOP', 'SQUARE_OFF', 'EXPIRED', 'UNWOUND')),
    CONSTRAINT ck_option_strategies_limits CHECK (stop_loss > 0 AND target > 0 AND max_loss >= 0 AND risk_amount >= 0 AND margin >= 0),
    CONSTRAINT ck_option_strategies_stop   CHECK (stop_loss IS NOT NULL OR max_loss IS NOT NULL)
);
CREATE INDEX idx_option_strategies_user   ON live.option_strategies (user_id, id DESC);
CREATE INDEX idx_option_strategies_active ON live.option_strategies (status) WHERE status IN ('PLACING', 'OPEN', 'CLOSING');

CREATE TABLE paper.option_strategies (LIKE live.option_strategies INCLUDING ALL);

ALTER TABLE live.option_strategies  ADD CONSTRAINT ck_option_strategies_side CHECK (broker_code <> 'PAPER');
ALTER TABLE paper.option_strategies ADD CONSTRAINT ck_option_strategies_side CHECK (broker_code = 'PAPER');

ALTER TABLE live.trade_plans
    ADD COLUMN strategy_id BIGINT,
    ADD CONSTRAINT fk_trade_plans_strategy FOREIGN KEY (strategy_id) REFERENCES live.option_strategies (id),
    ALTER COLUMN stop_price DROP NOT NULL,
    ALTER COLUMN target_price DROP NOT NULL,
    ADD CONSTRAINT ck_trade_plans_own_exits CHECK (strategy_id IS NOT NULL OR (stop_price IS NOT NULL AND target_price IS NOT NULL)),
    DROP CONSTRAINT ck_trade_plans_exit,
    ADD CONSTRAINT ck_trade_plans_exit
        CHECK (exit_reason IS NULL OR exit_reason IN ('STOP', 'TARGET', 'MANUAL', 'NO_STOP', 'SQUARE_OFF', 'EXPIRED', 'UNWOUND'));
ALTER TABLE paper.trade_plans
    ADD COLUMN strategy_id BIGINT,
    ADD CONSTRAINT fk_trade_plans_strategy FOREIGN KEY (strategy_id) REFERENCES paper.option_strategies (id),
    ALTER COLUMN stop_price DROP NOT NULL,
    ALTER COLUMN target_price DROP NOT NULL,
    ADD CONSTRAINT ck_trade_plans_own_exits CHECK (strategy_id IS NOT NULL OR (stop_price IS NOT NULL AND target_price IS NOT NULL)),
    DROP CONSTRAINT ck_trade_plans_exit,
    ADD CONSTRAINT ck_trade_plans_exit
        CHECK (exit_reason IS NULL OR exit_reason IN ('STOP', 'TARGET', 'MANUAL', 'NO_STOP', 'SQUARE_OFF', 'EXPIRED', 'UNWOUND'));

CREATE INDEX idx_trade_plans_strategy ON live.trade_plans  (strategy_id) WHERE strategy_id IS NOT NULL;
CREATE INDEX idx_trade_plans_strategy ON paper.trade_plans (strategy_id) WHERE strategy_id IS NOT NULL;

-- What a screen may keep for a user: strategies to use again, too.
ALTER TABLE public.workspace_documents
    DROP CONSTRAINT ck_workspace_documents_kind,
    ADD CONSTRAINT ck_workspace_documents_kind CHECK (kind IN ('PREFERENCES', 'LAYOUT', 'CHART_TEMPLATE', 'DRAWINGS', 'STRATEGY'));

COMMIT;
