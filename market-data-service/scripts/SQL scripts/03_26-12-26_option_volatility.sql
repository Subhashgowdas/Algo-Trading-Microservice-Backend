-- 26/12/26 · market-data-service · the volatility of each underlying's options, day by day
-- Run: psql -h localhost -U postgres -d algotrade_market_db -v ON_ERROR_STOP=1 -f "market-data-service/scripts/SQL scripts/03_26-12-26_option_volatility.sql"
-- Needs: SQL 02. Restart market-data-service after it.
--
-- option_iv_days: the at-the-money implied volatility of the near-month options on each day (the day's last
--         reading, written by the F&O scanner). Kite has no history of it: the IV percentile counts from the
--         first day kept.

CREATE TABLE option_iv_days (
    broker_code  VARCHAR(20)   NOT NULL,                 -- ZERODHA: whose prices it was made from
    underlying   VARCHAR(50)   NOT NULL,                 -- NIFTY, INFY
    day          DATE          NOT NULL,                 -- in IST
    atm_iv       NUMERIC(8, 2) NOT NULL,                 -- in percent
    CONSTRAINT pk_option_iv_days PRIMARY KEY (broker_code, underlying, day),
    CONSTRAINT ck_option_iv_days_iv CHECK (atm_iv > 0)
);
