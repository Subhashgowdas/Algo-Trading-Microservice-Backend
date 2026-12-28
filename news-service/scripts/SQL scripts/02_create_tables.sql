-- 26/12/26 · news-service · tables
-- Run: psql -h localhost -U postgres -d algotrade_news_db -v ON_ERROR_STOP=1 -f "news-service/scripts/SQL scripts/02_create_tables.sql"
--
-- Headlines with a link to where they were published, never whole articles. Both tables are filled from
-- public feeds and emptied after a month (app.keep-for), so nothing here needs a backup.

BEGIN;

CREATE TABLE stories (
    id           BIGINT GENERATED ALWAYS AS IDENTITY,
    fingerprint  CHAR(64)      NOT NULL,                     -- SHA-256 of source, link, title and summary: a story is kept once
    source       VARCHAR(40)   NOT NULL,                     -- its code in application.yaml
    publisher    VARCHAR(120)  NOT NULL,
    topic        VARCHAR(20)   NOT NULL,
    title        VARCHAR(500)  NOT NULL,
    summary      VARCHAR(600),
    url          VARCHAR(2000) NOT NULL,
    symbols      TEXT[]        NOT NULL DEFAULT '{}',        -- NSE symbols it is about
    published_at TIMESTAMPTZ   NOT NULL,
    read_at      TIMESTAMPTZ   NOT NULL,
    CONSTRAINT pk_stories PRIMARY KEY (id),
    CONSTRAINT uq_stories_fingerprint UNIQUE (fingerprint),
    CONSTRAINT ck_stories_topic CHECK (topic IN ('BUSINESS', 'ECONOMY', 'COMPANIES', 'GLOBAL', 'COMMODITIES', 'POLICY'))
);
CREATE INDEX ix_stories_newest ON stories (published_at DESC, id DESC);
CREATE INDEX ix_stories_topic  ON stories (topic, published_at DESC, id DESC);
CREATE INDEX ix_stories_symbols ON stories USING gin (symbols);

-- What happens to a share on a day: it goes ex-dividend, is split, its board meets.
CREATE TABLE market_events (
    id          BIGINT GENERATED ALWAYS AS IDENTITY,
    fingerprint CHAR(64)     NOT NULL,
    source      VARCHAR(40)  NOT NULL,
    kind        VARCHAR(20)  NOT NULL,
    event_date  DATE         NOT NULL,
    company     VARCHAR(200) NOT NULL,
    symbol      VARCHAR(40),                                 -- NULL: not an NSE main-board share
    detail      VARCHAR(500) NOT NULL,
    read_at     TIMESTAMPTZ  NOT NULL,
    CONSTRAINT pk_market_events PRIMARY KEY (id),
    CONSTRAINT uq_market_events_fingerprint UNIQUE (fingerprint),
    CONSTRAINT ck_market_events_kind CHECK (kind IN ('DIVIDEND', 'SPLIT', 'BONUS', 'RIGHTS', 'BUYBACK', 'RESULTS', 'BOARD_MEETING', 'OTHER'))
);
CREATE INDEX ix_market_events_date ON market_events (event_date, company);

-- When each source was read, so its limits hold across restarts and the screen can say how fresh the news is.
CREATE TABLE source_reads (
    source     VARCHAR(40) NOT NULL,
    read_at    TIMESTAMPTZ NOT NULL,                         -- the last try
    worked_at  TIMESTAMPTZ,                                  -- the last one that worked
    error      VARCHAR(300),                                 -- why the last try failed; NULL: it worked
    day        DATE        NOT NULL,                         -- the day reads_today counts
    reads_today INTEGER    NOT NULL,
    CONSTRAINT pk_source_reads PRIMARY KEY (source)
);

COMMIT;
