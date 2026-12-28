-- 19/12/26 · order-service · the broker's instrument list (Zerodha's daily list), for searching stocks and contracts
-- Run: psql -h localhost -U postgres -d algotrade_order_db -f "order-service/scripts/SQL scripts/06_19-12-26_instrument_list.sql"
--
-- order-service fills these itself: it downloads the list with a trader's Zerodha login (once a day,
-- the first time someone searches after 08:30 IST, or with "Load now") and replaces the old one.

-- Every instrument the broker lists today, e.g. NSE:INFY, NFO:NIFTY26DEC24000CE.
CREATE TABLE instruments (
    broker_code      VARCHAR(20)   NOT NULL,              -- whose list: ZERODHA
    exchange         VARCHAR(10)   NOT NULL,              -- NSE, BSE, NFO, BFO, MCX, CDS, ...
    tradingsymbol    VARCHAR(40)   NOT NULL,              -- INFY, NIFTY26DEC24000CE
    name             VARCHAR(200),                        -- INFOSYS; the underlying for derivatives
    instrument_type  VARCHAR(10)   NOT NULL,              -- EQ, FUT, CE, PE
    segment          VARCHAR(20)   NOT NULL,              -- NSE, NFO-OPT, NFO-FUT, ...
    expiry           DATE,                                -- derivatives only
    strike           NUMERIC(14,4),                       -- options only
    tick_size        NUMERIC(10,4) NOT NULL,              -- prices must be a multiple of this
    lot_size         INTEGER       NOT NULL,              -- quantities must be a multiple of this
    broker_token     BIGINT        NOT NULL,              -- the broker's id for it (Kite instrument_token)
    search_text      VARCHAR(250)  NOT NULL,              -- tradingsymbol and name in capitals, for search
    CONSTRAINT pk_instruments PRIMARY KEY (broker_code, exchange, tradingsymbol)
);

-- Search: "any part of the symbol or name" in a few ms instead of reading every row.
-- pg_trgm comes with PostgreSQL (on AWS RDS too); creating it needs the database owner or rds_superuser.
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX idx_instruments_search ON instruments USING gin (search_text gin_trgm_ops);

-- When each broker's list was last loaded.
CREATE TABLE instrument_lists (
    broker_code  VARCHAR(20) PRIMARY KEY,
    loaded_at    TIMESTAMPTZ NOT NULL,
    row_count    INTEGER     NOT NULL,
    loaded_by    BIGINT      NOT NULL                     -- the user whose login downloaded it
);
