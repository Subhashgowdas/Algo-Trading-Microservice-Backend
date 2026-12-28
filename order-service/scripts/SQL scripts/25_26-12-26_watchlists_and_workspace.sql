-- 26/12/26 · order-service · named watchlists with groups, and a place for saved screens
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/25_26-12-26_watchlists_and_workspace.sql"
-- Needs: SQL 09 (run it first). Restart order-service after it.
--
-- watchlists: replaces watchlist_items (five numbered lists of 50). A user names their lists and puts the
--         instruments in groups; each list is one row, its groups as JSON. What was on the numbered lists is
--         carried over as "Watchlist 1" to "Watchlist 5".
-- workspace_documents: preferences, layouts, chart templates and drawings, as the screens write them.
-- One transaction: if any statement fails, nothing changes.

BEGIN;

CREATE TABLE public.watchlists (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id     BIGINT       NOT NULL,
    name        VARCHAR(40)  NOT NULL,
    position    INTEGER      NOT NULL,                    -- 0 first
    groups      JSONB        NOT NULL,                    -- [{"name","color","items":[{"instrument","kind"}]}]
    version     BIGINT       NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_watchlists_position CHECK (position >= 0),
    CONSTRAINT ck_watchlists_groups CHECK (jsonb_typeof(groups) = 'array')
);

CREATE UNIQUE INDEX uq_watchlists_user_name ON public.watchlists (user_id, lower(name));

INSERT INTO public.watchlists (user_id, name, position, groups)
SELECT user_id, 'Watchlist ' || list_no, list_no - 1,
       jsonb_build_array(jsonb_build_object('name', NULL, 'color', NULL, 'items',
           jsonb_agg(jsonb_build_object('instrument', instrument, 'kind', CASE
               WHEN instrument IN ('NSE:NIFTY 50', 'NSE:NIFTY BANK', 'NSE:NIFTY FIN SERVICE', 'NSE:NIFTY MID SELECT',
                                   'NSE:INDIA VIX', 'BSE:SENSEX', 'BSE:BANKEX') THEN 'INDEX'
               WHEN split_part(instrument, ':', 1) NOT IN ('NFO', 'BFO', 'MCX', 'CDS', 'BCD') THEN 'STOCK'
               WHEN right(instrument, 3) = 'FUT' THEN 'FUTURE'
               ELSE 'OPTION' END) ORDER BY position)))
FROM public.watchlist_items
GROUP BY user_id, list_no;

DROP TABLE public.watchlist_items;

CREATE TABLE public.workspace_documents (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id     BIGINT       NOT NULL,
    kind        VARCHAR(20)  NOT NULL,
    name        VARCHAR(80)  NOT NULL,                    -- a layout's name, or an instrument (drawings)
    body        JSONB        NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ck_workspace_documents_kind CHECK (kind IN ('PREFERENCES', 'LAYOUT', 'CHART_TEMPLATE', 'DRAWINGS')),
    CONSTRAINT uq_workspace_documents UNIQUE (user_id, kind, name)
);

COMMIT;
