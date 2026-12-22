-- 21/12/26 · order-service · watchlists: up to five lists of instruments per user, for the trading page
-- Run: psql -h localhost -U postgres -d algotrade_order_db -f "order-service/scripts/SQL scripts/09_21-12-26_watchlists.sql"

-- One row per instrument on one of a user's lists (1 to 5), in the order the user keeps them.
CREATE TABLE watchlist_items (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id     BIGINT       NOT NULL,
    list_no     SMALLINT     NOT NULL,                    -- the tab: 1 to 5
    instrument  VARCHAR(60)  NOT NULL,                    -- NSE:INFY, NFO:NIFTY26DEC24000CE, or an index: NSE:NIFTY 50
    position    INTEGER      NOT NULL,                    -- 0 first
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_watchlist_items_list_no CHECK (list_no BETWEEN 1 AND 5),
    CONSTRAINT ck_watchlist_items_position CHECK (position >= 0),
    CONSTRAINT uq_watchlist_items UNIQUE (user_id, list_no, instrument)
);

CREATE INDEX idx_watchlist_items_user ON watchlist_items (user_id, list_no, position);
