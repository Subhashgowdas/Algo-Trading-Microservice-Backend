-- 26/12/26 · order-service · price alerts
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/31_26-12-26_price_alerts.sql"
-- Needs: SQL 15. Restart order-service after it.
--
-- price_alerts (live and paper): a price its trader wants to hear about when the instrument crosses it. It tells once.
-- price_alert_events (live and paper): each one that told, as it was then; never changed, and kept when the alert is
--         deleted. notification-service reads them for its emails.
-- One transaction: if any statement fails, nothing changes.

BEGIN;

CREATE TABLE live.price_alerts (
    id              BIGINT        GENERATED ALWAYS AS IDENTITY,
    user_id         BIGINT        NOT NULL,
    broker_code     VARCHAR(20)   NOT NULL,                 -- whose prices it is held against
    instrument      VARCHAR(67)   NOT NULL,
    price           NUMERIC(14,4) NOT NULL,
    active          BOOLEAN       NOT NULL,
    seen_below      BOOLEAN,                                -- the side of the price the instrument was last seen on; NULL: not seen yet
    triggered_at    TIMESTAMPTZ,                            -- when it told; NULL: it has not since it was last turned on
    triggered_price NUMERIC(14,4),                          -- the last price then
    created_at      TIMESTAMPTZ   NOT NULL,
    updated_at      TIMESTAMPTZ   NOT NULL,
    version         BIGINT        NOT NULL,
    CONSTRAINT pk_price_alerts PRIMARY KEY (id),
    CONSTRAINT uq_price_alerts_same UNIQUE (user_id, broker_code, instrument, price),
    CONSTRAINT ck_price_alerts_price CHECK (price > 0),
    CONSTRAINT ck_price_alerts_told  CHECK ((triggered_at IS NULL) = (triggered_price IS NULL) AND NOT (active AND triggered_at IS NOT NULL))
);
CREATE INDEX idx_price_alerts_active ON live.price_alerts (id) WHERE active;

CREATE TABLE live.price_alert_events (
    id          BIGINT        GENERATED ALWAYS AS IDENTITY,
    alert_id    BIGINT        NOT NULL,
    user_id     BIGINT        NOT NULL,
    broker_code VARCHAR(20)   NOT NULL,
    instrument  VARCHAR(67)   NOT NULL,
    price       NUMERIC(14,4) NOT NULL,                     -- the alert's
    last_price  NUMERIC(14,4) NOT NULL,                     -- the instrument's when it was crossed
    rising      BOOLEAN       NOT NULL,                     -- crossed from below
    at          TIMESTAMPTZ   NOT NULL,
    CONSTRAINT pk_price_alert_events PRIMARY KEY (id)
);
CREATE INDEX idx_price_alert_events_at ON live.price_alert_events (at);

CREATE TABLE paper.price_alerts       (LIKE live.price_alerts INCLUDING ALL);
CREATE TABLE paper.price_alert_events (LIKE live.price_alert_events INCLUDING ALL);

ALTER TABLE live.price_alerts  ADD CONSTRAINT ck_price_alerts_side CHECK (broker_code <> 'PAPER');
ALTER TABLE paper.price_alerts ADD CONSTRAINT ck_price_alerts_side CHECK (broker_code = 'PAPER');

COMMIT;
