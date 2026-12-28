-- 23/12/26 · market-data-service · historical candle cache
-- Run: psql -h localhost -U postgres -d algotrade_market_db -f "market-data-service/scripts/SQL scripts/02_create_tables.sql"
--
-- Kite's candles of closed days never change, so each one is fetched once. candle_days records
-- every day a fetch covered (holidays included, with no candles), so a day is never asked again.
-- Today's candles are not stored: they come from Kite (reused for app.history.today-for) and from
-- live ticks. Candles are keyed by instrument name, not token: Kite reuses tokens of expired contracts.

CREATE TABLE candles (
    broker_code      VARCHAR(20)    NOT NULL,                -- ZERODHA: never mixed with another broker's data
    instrument       VARCHAR(80)    NOT NULL,                -- EXCHANGE:SYMBOL, e.g. NSE:INFY, NFO:NIFTY26DEC24000CE
    candle_interval  VARCHAR(10)    NOT NULL,                -- minute, 3minute, 5minute, 10minute, 15minute, 30minute, 60minute, day
    continuous       BOOLEAN        NOT NULL,                -- futures: Kite's continuous (rolled) series
    at               TIMESTAMPTZ    NOT NULL,                -- the candle's start
    open             NUMERIC(20, 7) NOT NULL,
    high             NUMERIC(20, 7) NOT NULL,
    low              NUMERIC(20, 7) NOT NULL,
    close            NUMERIC(20, 7) NOT NULL,
    volume           BIGINT         NOT NULL,
    oi               BIGINT,                                 -- derivatives only
    CONSTRAINT pk_candles PRIMARY KEY (broker_code, instrument, candle_interval, continuous, at),
    CONSTRAINT ck_candles_interval CHECK (candle_interval IN ('minute', '3minute', '5minute', '10minute', '15minute',
                                                              '30minute', '60minute', 'day')),
    CONSTRAINT ck_candles_prices   CHECK (high >= low AND volume >= 0)
);

CREATE TABLE candle_days (
    broker_code      VARCHAR(20)    NOT NULL,
    instrument       VARCHAR(80)    NOT NULL,
    candle_interval  VARCHAR(10)    NOT NULL,
    continuous       BOOLEAN        NOT NULL,
    day              DATE           NOT NULL,                -- in IST
    instrument_token BIGINT         NOT NULL,                -- Kite's token when fetched
    candle_count     INTEGER        NOT NULL,                -- 0 for a holiday or a day before listing
    fetched_at       TIMESTAMPTZ    NOT NULL,
    CONSTRAINT pk_candle_days PRIMARY KEY (broker_code, instrument, candle_interval, continuous, day),
    CONSTRAINT ck_candle_days_interval CHECK (candle_interval IN ('minute', '3minute', '5minute', '10minute', '15minute',
                                                                  '30minute', '60minute', 'day')),
    CONSTRAINT ck_candle_days_count CHECK (candle_count >= 0)
);
