# AlgoTrade backend

Spring Boot 4 / Java 25 microservices. This page takes a fresh checkout to a running system you can test by hand.

| Module | What it is | Port |
| --- | --- | --- |
| `auth-service` | Users, login, registration, access and refresh tokens; publishes its token keys | 8081 |
| `broker-service` | Broker accounts and logins (Zerodha, Fyers): encrypted API keys, the daily login and its session, which the other services read over its internal API | 8082 |
| `order-service` | Trading settings (the admin's rules per role and each trader's own rules), the discipline engine ("no plan, no order"), the order manager (broker-neutral order lifecycle, never-resend recovery, kill switches, a replayable journal), the paper broker and the Zerodha order adapter (off until live trading starts) | 8083 |
| `market-data-service` | Market data of the user's own broker, Zerodha (Kite Connect) or Fyers (API v3): live quotes over the broker's ticker, streamed to the browser (SSE), candles (history kept in its own database, today built from ticks), the option chain with IV and Greeks, and the instrument list with its search (also served to order-service) | 8084 |
| `execution-gateway` | Makes the calls to a broker's order API from the static IP whitelisted there, for order-service only: allowed calls only, paced, never repeated. No database, no state | 8085 |
| `notification-service` | Emails about trading: each trader's daily and weekly audit, GTT alerts and price alerts, stored before they are sent; templates admins edit | 8086 |
| `news-service` | Market news and the calendar of corporate actions, read from free feeds (NSE, RBI, SEBI, the Fed, the ECB, business papers; Marketaux with a key); headlines with a link, kept 30 days | 8087 |
| `algotrade-security-starter` | Shared library: token checks, ProblemDetail errors, request ids, CORS, and the service key on internal APIs (`X-Internal-Key`) | – |
| `algotrade-email-starter` | Shared library: email with provider failover (Gmail, Brevo, SES), templates (on the class path or in the service's database, with an admin API), health (`algotrade.email.*`) | – |
| `common-cache-infrastructure` | Shared library: Redis cache | – |
| Frontend (`../Algo-Trading-Microservice-Frontend`, app `apps/web`) | Next.js app with a server-side BFF (pnpm workspace) | 3000 |

## 1. Prerequisites

| Tool | Version | Check |
| --- | --- | --- |
| JDK | 25 | `java -version` |
| PostgreSQL (with `psql`) | 17 or newer (local: 18) | `psql --version` |
| Redis | any recent, on `localhost:6379` | `redis-cli ping` → `PONG` |
| Node.js + pnpm | 22+ | `node -v`, `pnpm -v` |
| Git Bash (Windows) | for the `.sh` scripts and `openssl` | `openssl version` |

Maven is not needed: each project has the Maven wrapper (`mvnw` / `mvnw.cmd`).

## 2. One-time setup

Run these from the `Algo-Trading-Microservice-Backend` folder (Git Bash).

**2.1 Token signing key** (auth-service signs access tokens with it). Writes `.secrets/jwt/` (git-ignored):

```bash
scripts/generate-jwt-keys.sh
```

**2.2 Databases.** Plain SQL files, run by hand with `psql`, in number order. Each service has its own in
`<service>/scripts/SQL scripts/`:

| File | What it does |
|---|---|
| `01_create_database.sql` | `CREATE DATABASE` |
| `02_create_tables.sql` | every table and index |
| `03_seed_data.sql` | the rows the service needs (roles, permissions, trading settings, the Zerodha catalogue entry) |

```bash
psql -h localhost -U postgres -f "auth-service/scripts/SQL scripts/01_create_database.sql"
psql -h localhost -U postgres -d algotrade_auth_db -f "auth-service/scripts/SQL scripts/02_create_tables.sql"
psql -h localhost -U postgres -d algotrade_auth_db -f "auth-service/scripts/SQL scripts/03_seed_data.sql"
# the same three for broker-service (algotrade_broker_db) and order-service (algotrade_order_db)
# market-data-service has 01, 02 and 03 (algotrade_market_db): no seed data
# notification-service: 01 to 05 (algotrade_notification_db); news-service: 01 and 02 (algotrade_news_db); execution-gateway has no database
```

**A change to a table** (a new column, a new table, a fix) is a new file in the same folder, never an edit to an
existing one: the next number, the date (dd-mm-yy) and what it does, with the same in its first line.

```
order-service/scripts/SQL scripts/08_20-12-26_add_note_to_trade_plans.sql

-- 20/12/26 · order-service · add a note to trade plans
ALTER TABLE trade_plans ADD COLUMN note VARCHAR(200);
```

Change files so far (run after 01-03):

| File | What it does |
|---|---|
| `order-service/.../04_19-12-26_trading_rules_per_role.sql` | trading rules are set by the admin per role (`role_code`); no built-in values; old platform values are removed |
| `order-service/.../05_19-12-26_remove_trade_plan_reason.sql` | drops `trade_plans.reason` ("Why this trade?" is gone) |
| `order-service/.../06_19-12-26_instrument_list.sql` | `instruments` and `instrument_lists` (Zerodha's instrument list) and the `pg_trgm` search index |
| `order-service/.../07_19-12-26_order_variety_product_validity.sql` | orders keep their variety, product and validity (and TTL minutes, iceberg legs, disclosed quantity, auction number); plans keep their product and how the entry is placed; the `SL` order type. Stored rows become regular CNC DAY orders |
| `order-service/.../08_20-12-26_order_changes.sql` | changing an order at the broker: each change is a row of its own in `order_changes` (its key, the new price, Sent/Accepted/Unknown/Done/Failed); orders count their changes (`modify_count`, Kite allows 25) |
| `order-service/.../09_21-12-26_watchlists.sql` | the trading page's watchlists: five lists per user, up to 50 instruments or indices each, in the user's order (`watchlist_items`) |
| `order-service/.../10_21-12-26_intraday_square_off.sql` | a position may close for one more reason: `SQUARE_OFF`, AlgoTrade's exit of an intraday (MIS) position before the broker squares it off |
| `order-service/.../11_21-12-26_gtt.sql` | GTTs: a plan's entry may be a GTT; each GTT a plan keeps at Zerodha is a row of `gtt_triggers` (entry, or a position's stop and target as one two-leg GTT); an order a GTT placed points at it (`broker_orders.gtt_id`); plans keep the price and tick they were decided at |
| `order-service/.../12_22-12-26_order_book.sql` | indexes for the order book: a user's orders newest first, and one order's journal |
| `order-service/.../13_22-12-26_convert_position.sql` | where a position's conversion between products stands (MIS to CNC or NRML, and back) |
| `order-service/.../14_22-12-26_baskets.sql` | saved baskets and their items (each a plan's ticket as JSONB, then the plan and entry order it placed) |
| `order-service/.../15_23-12-26_paper_live_schemas.sql` | paper and live kept apart: schema `live` holds the trade tables of live brokers, schema `paper` the same tables for paper plus `paper_accounts` and `paper_orders` (existing paper rows move there, same ids); `public` keeps what both share. Each side gets its own lock per user (`account_locks`); kill switches get a `scope` (ALL, PAPER or a live broker); `trader_modes` holds each user's paper/live switch. Restart order-service right after running it |
| `order-service/.../16_23-12-26_rules_by_mode_and_locks.sql` | trading rules per side: `setting_values.mode` (a role's default is a LIVE value and the paper default too; a trader's own value is for PAPER or LIVE; existing own values are kept on live and copied to paper). `setting_locks`: the admin's locks on live, per trader or per role. Needs SQL 15 first; restart order-service after it |
| `order-service/.../17_23-12-26_charges_periods_snapshots.sql` | charges: `public.charge_rates` (the admin's effective-dated rates per broker, segment, exchange, charge and side; seeded with Zerodha's as published on zerodha.com/charges on 23 Dec 2026: check them), `fill_charges` on each side (every fill's brokerage, taxes and fees, saved once), `trade_plans.charges`. Paper: `paper_accounts.slippage_percent`, `paper_orders.market_price`, `paper_periods` (each run of the account; period 1 is made for existing accounts). `daily_snapshots` on each side. Needs SQL 15 and 16 first; restart order-service after it |
| `order-service/.../18_23-12-26_same_day_delivery_netting.sql` | shares bought and sold the same day (CNC, MTF) charged as intraday: `fill_charges.intraday_quantity` (how much of a fill met the day's opposite fills), `charge_adjustments` on each side (the correction of an earlier fill it met, and DP given back). Needs SQL 17 first; restart order-service after it |
| `order-service/.../19_23-12-26_contract_specs_and_exercise.sql` | `contract_multipliers` (units per quantity of MCX, CDS and BCD contracts, kept by the admin) and `freeze_limits` (the most one order may hold, per exchange and underlying or `*`), both effective-dated; `trade_plans.multiplier` and `fill_charges.multiplier` on each side (1 for older rows); charge segment `OPT_EXERCISE` seeded with Zerodha's STT on exercised options (0.15% of the intrinsic value: check it on zerodha.com). Needs SQL 17 and 18 first; restart order-service after it |
| `order-service/.../20_25-12-26_remove_cover_and_auction_orders.sql` | cover (CO) and auction orders are gone (a plan never used them): drops `broker_orders.auction_number`, and a variety is REGULAR, AMO or ICEBERG. Stops without changing anything if either schema still holds such an order |
| `order-service/.../21_25-12-26_drop_instrument_list.sql` | drops `instruments` and `instrument_lists`: the instrument list moved to market-data-service, which keeps it in memory |
| `order-service/.../22_25-12-26_expiry_settlement.sql` | futures and options settled at expiry: the instrument snapshot on `trade_plans` on each side (`snapshot_broker`, `snapshot_at`, `underlying`, `instrument_type`, `expiry`, `strike`, `lot_size`, `settlement_type`, `settlement_spot`, taken when the plan is made), exit reason `EXPIRED`, and `expiry_settlements` on each side (how each expired plan settled, for the audit: the snapshot, the price and its source, verified or typed, entry, P&L and charges; once). Needs SQL 21 first; restart order-service after it |
| `order-service/.../23_25-12-26_append_only_journal.sql` | `order_events` on each side is append-only in the database itself: changing or deleting a line is refused, whoever is logged in. Needs SQL 15; no restart |
| `order-service/.../24_26-12-26_conversion_margin.sql` | Converting a position (MIS to CNC or NRML) keeps what its new product sets aside, so the money is checked and blocked. Needs SQL 23; restart order-service |
| `order-service/.../25_26-12-26_watchlists_and_workspace.sql` | Named watchlists with groups (`watchlists`; the numbered lists of SQL 09 are carried over, `watchlist_items` is dropped) and saved screens (`workspace_documents`: preferences, layouts, chart templates, drawings). Restart order-service |
| `order-service/.../26_26-12-26_stop_loss_entries.sql` | Stop-loss entries (SL and SL-M): the entry's trigger on plans and their changes, when a stop order was triggered, and how much of an order has filled. Restart order-service |
| `order-service/.../27_26-12-26_mtf_costs_sector_and_account_value.sql` | MTF rates (`EQ_MTF`: brokerage, a day's interest, pledging) and what each position held with MTF cost (`holding_costs`); a plan's sector and the time its stop must be at the broker; what each account was worth each day (`account_values`). Restart order-service |
| `order-service/.../28_26-12-26_rule_names.sql` | The names and descriptions of the trading rules, in the terms brokers use (texts only). Restart order-service |
| `order-service/.../29_26-12-26_option_strategies.sql` | Option strategies placed, watched and closed as one (`option_strategies`, `trade_plans.strategy_id`: a leg has no stop or target of its own), and saved ones (`workspace_documents` kind `STRATEGY`). Restart order-service |
| `order-service/.../30_26-12-26_position_size_and_utilization.sql` | Position size (full contract value) and capital utilization (margin or premium) as two limits: the new setting starts with the values the position size had. Needs SQL 16 and 28, before the new order-service starts; restart order-service after it |
| `order-service/.../31_26-12-26_price_alerts.sql` | Price alerts of each side (`price_alerts`) and every crossing told (`price_alert_events`, read by notification-service). Before the new order-service starts; restart order-service after it |
| `order-service/.../32_26-12-26_fyers_charges_and_contracts.sql` | Fyers's charges (its brokerage, DP, MTF interest and pledge; the statutory ones as at Zerodha; BSE's new rates from 1 Jan 2027) and the units of MCX and currency contracts. No restart |
| `order-service/.../33_28-12-26_averaging_and_position_size.sql` | Only texts: how the position limits count orders that add to a position, and that the position size is for shares. Needs SQL 30; restart order-service after it |
| `notification-service/.../04_26-12-26_mtf_costs_in_audits.sql` | The audit emails show MTF interest and pledge charges. Restart notification-service |
| `notification-service/.../05_26-12-26_price_alert_email.sql` | The email of a crossed price alert. Before the new notification-service starts |
| `auth-service/.../05_25-12-26_email_templates_admin.sql` | `email_templates` gets what admins edit (category, description, plain text, active, version, who changed it) and the permission `notifications:manage`, given to Administrator. Restart auth-service right after it: the old build does not start on the new columns, nor the new one on the old |
| `auth-service/.../06_27-12-26_account_exists_email.sql` | Sign-up with an email that has an account sends no email any more: drops its template `ACCOUNT_EXISTS`. With the auth-service of the same day |
| `broker-service/.../04_25-12-26_broker_metadata_login_only.sql` | `broker_metadata` keeps only what the login needs (base and login URLs, the credential fields): drops `endpoints`, `capabilities`, `dictionary`, `field_rules` and `rate_limits`, which nothing read |
| `broker-service/.../05_26-12-26_fyers_broker.sql` | Fyers in the broker catalogue (login address, credential fields, session end). Restart broker-service |

**The first admin.** Sign-up never offers Admin. Register normally, then give that account the role by hand:

```bash
psql -h localhost -U postgres -d algotrade_auth_db -v email=me@example.com \
     -f "auth-service/scripts/SQL scripts/grant_admin_role.sql"
```

Log in again afterwards: the new token carries the admin permissions.

**Trading rules.** Nothing is set to begin with. The admin opens Trading defaults, picks a role and sets its
values; until every rule is set for a user's role, that user's trading calls answer 409 `RULES_NOT_SET`. A user
with several roles is held to the strictest value among them. Pre-commitment (a trader's looser change waits until
the next day) is off unless the admin switches it on for a role.

**Rules per side.** A role's values are live values, and also every trader's starting point on paper. A trader's
own values are kept per side and follow their paper/live switch (`/api/settings/me` works on the side they are on,
with the same `X-Trading-Mode` check): a paper change never touches live, nor the reverse. On paper a trader may set
any rule (not pre-commitment) and every change applies at once; on live only the rules the admin lets traders set,
and with pre-commitment a looser change waits until midnight. **Locks (live only):** the admin can lock a rule for
one trader (`?userId=`) or for everyone in a role (`?role=`), pinned to the role's default (no value) or to a value
of their own; the trader cannot change it until it is released. On live the order is: the trader's lock, their
role's lock, their own value, the role's value. Locks and releases are kept as history.

Run it on your database the same way. The services do not change tables themselves: at startup JPA checks the
entities against the tables (`ddl-auto: validate`) and the service stops if a file was not run.

**2.3 Env files.** Copy each template and fill in the REQUIRED values. `.env` files are git-ignored; never commit them.

```bash
cp auth-service/.env.example auth-service/.env
cp broker-service/.env.example broker-service/.env
cp order-service/.env.example order-service/.env
cp market-data-service/.env.example market-data-service/.env
cp execution-gateway/.env.example execution-gateway/.env
cp notification-service/.env.example notification-service/.env
openssl rand -base64 32        # paste into broker-service/.env as CREDENTIALS_ENCRYPTION_KEY
```

| Variable | Service | Required | Value for local use |
| --- | --- | --- | --- |
| `AUTH_DB_PASSWORD` | auth | yes | your PostgreSQL password |
| `JWT_PRIVATE_KEY_PATH` | auth | yes | `file:../.secrets/jwt/private_pkcs8.pem` (from step 2.1) |
| `EMAIL_PROVIDER` | auth, notification | no (dev: `mock`, prod: `smtp`) | `mock`: codes are logged instead of emailed |
| `MAIL_USERNAME`, `MAIL_PASSWORD` | auth, notification | only when `EMAIL_PROVIDER=smtp` | Gmail address + Gmail app password |
| `AUTH_COOKIE_SECURE` | auth | no (default `true`) | leave unset; `Secure` cookies also work on `http://localhost` |
| `BROKER_DB_PASSWORD` | broker | yes | your PostgreSQL password |
| `ORDER_DB_PASSWORD` | order | yes | your PostgreSQL password |
| `MARKET_DATA_URL` | order | no (default `http://localhost:8084`) | where order-service reads the brokers' prices and instrument lists (needs `INTERNAL_API_KEY`); the only source: without it there are no live prices and no instrument search, never a guess |
| `MARKET_DB_PASSWORD` | market-data | yes | your PostgreSQL password |
| `ZERODHA_DATA_ENABLED` | market-data | no (default `false`) | `true` once the Kite Connect data subscription is active |
| `FYERS_DATA_ENABLED` | market-data | no (default `false`) | `true` to read prices, candles and option chains with the users' Fyers logins |
| `ZERODHA_ORDERS_ENABLED`, `FYERS_ORDERS_ENABLED` | order | no (default `false`) | `true` lets live plans go to that broker: real orders. Its data must be on too, or every plan is refused for want of a price |
| `INTERNAL_API_KEY` | all | with a live broker on; execution-gateway and notification-service always | the same value in every service (at least 32 characters) |
| `EXECUTION_GATEWAY_URLS` | order | no (empty: order-service calls the broker itself) | `http://localhost:8085`; two, comma-separated: the active gateway, then its standby |
| `NOTIFICATION_DB_PASSWORD` | notification | yes | your PostgreSQL password |
| `NEWS_DB_PASSWORD` | news | yes (in `news-service/.env`) | your PostgreSQL password |
| `NEWS_PERSONAL_USE` | news | no (`true`) | `false` once the platform is used as a business: the business papers' feeds are free for personal, non-commercial use only, and are not read then |
| `MARKETAUX_API_TOKEN` | news | no (empty: Marketaux is not read) | a free key from marketaux.com |
| `MARKETAUX_REQUESTS_PER_DAY` | news | no (25, the free plan) | what your plan allows |
| `NOTIFICATION_PUBLIC_URL` | notification | no (empty: emails have no unsubscribe link) | where the internet reaches it, e.g. `https://api.example.com` |
| `DAILY_REPORT_AT`, `WEEKLY_REPORT_DAY`, `WEEKLY_REPORT_AT` | notification | no | defaults `07:30`, `SATURDAY`, `08:00` (IST) |
| `PRICE_ALERT_EMAILS` | notification | no (`true`) | `false`: price alerts are only shown on screen |
| `REPORT_SIDES`, `ALERT_SIDES` | notification | no (`LIVE,PAPER`) | `LIVE`: no emails about paper trading |
| `CREDENTIALS_ENCRYPTION_KEY` | broker | yes | `openssl rand -base64 32`; never change it once credentials are saved |
| `AUTH_DB_URL`, `BROKER_DB_URL`, `ORDER_DB_URL`, `*_DB_USERNAME` | all | no | defaults: `localhost:5432`, user `postgres` |
| `REDIS_HOST`, `REDIS_PORT` | auth, broker | no | defaults: `localhost`, `6379` |
| `CORS_ALLOWED_ORIGINS` | all | prod only | dev default `http://localhost:3000`; prod: e.g. `https://app.example.com` |
| `AUTH_JWKS_URI` | broker, order | no | default `http://localhost:8081/.well-known/jwks.json` |
| `FRONTEND_BASE_URL` | broker | prod only | dev default `http://localhost:3000` (Zerodha login returns to `<this>/ZERODHA/callback`) |
| `JWT_PREVIOUS_PUBLIC_KEY_PATHS` | auth | only while rotating keys | printed by `scripts/generate-jwt-keys.sh --rotate` |

| `SPRING_PROFILES_ACTIVE` | all | deployments only | leave unset locally (= `dev`); `prod` in every deployment |

A real environment variable overrides the same name in `.env`. Each service reads `.env` from the folder it is started in.

**Profiles.** With no `SPRING_PROFILES_ACTIVE`, both services run the `dev` profile (`application-dev.yml`): mock email,
localhost CORS and frontend URL, every SQL statement in the log. A deployment sets
`SPRING_PROFILES_ACTIVE=prod`, which leaves only the strict settings of `application.yml`; the service then refuses to start
until `CORS_ALLOWED_ORIGINS` (both) and `FRONTEND_BASE_URL` (broker) are set.

**2.4 Frontend packages:**

```bash
cd ../Algo-Trading-Microservice-Frontend && pnpm install
```

## 3. Build

Builds the shared libraries first (installed into `~/.m2`), then the services, with all tests:

```powershell
.\scripts\build-all.ps1              # PowerShell; add -SkipTests for a quick rebuild
```
```bash
scripts/build-all.sh                 # Git Bash;   add --skip-tests for a quick rebuild
```

Result: `auth-service/target/auth-service-0.0.1-SNAPSHOT.jar` and `<service>/target/<service>-1.0.0-SNAPSHOT.jar` for the others.
After changing a shared library (`common-cache-infrastructure`, the two starters), rebuild it before the services.

## 4. Run

All at once, on Windows (each in order, once the one before is ready; what already runs is left alone):

```powershell
.\scripts\start-all.ps1              # -Stop ends them; logs in <service>\target\run.log
```

Or start in this order, each in its own terminal and **from the service's own folder** (so its `.env` and key path resolve):

```bash
cd auth-service   && java -jar target/auth-service-0.0.1-SNAPSHOT.jar     # 1st: broker-service checks tokens against it
cd broker-service && java -jar target/broker-service-1.0.0-SNAPSHOT.jar
cd order-service  && java -jar target/order-service-1.0.0-SNAPSHOT.jar
cd market-data-service && java -jar target/market-data-service-1.0.0-SNAPSHOT.jar
cd execution-gateway && java -jar target/execution-gateway-1.0.0-SNAPSHOT.jar          # only for live orders (EXECUTION_GATEWAY_URLS)
cd notification-service && java -jar target/notification-service-1.0.0-SNAPSHOT.jar    # emails; nothing waits for it
cd news-service && java -jar target/news-service-1.0.0-SNAPSHOT.jar    # news; nothing waits for it
cd ../Algo-Trading-Microservice-Frontend && pnpm dev                 # http://localhost:3000
```

From an IDE, run `AuthServiceApplication` / `BrokerServiceApplication` / `OrderServiceApplication` with the working directory set to the service folder.
Ready when each returns `{"status":"UP"}`: http://localhost:8081/actuator/health, :8082/actuator/health, :8083, :8084, :8085, :8086 and :8087 the same.
For load balancers and containers: `/actuator/health/liveness` (the process is alive) and `/actuator/health/readiness`
(also checks the database and Redis; DOWN means: send no traffic).

**Zerodha orders are not live yet.** order-service has the Zerodha (Kite Connect v3) adapter and Kite's order stream, tested
against a simulated Kite and broker-service (`ZerodhaContractTest`, `ZerodhaOrderChoicesContractTest`, `ZerodhaOrderFlowTest`,
`KiteOrderSocketTest`). They are off
(`ZERODHA_ORDERS_ENABLED`); switched on, plans with `"brokerCode":"ZERODHA"` are placed at Zerodha.

**Market hours.** `app.trading.hours` in order-service holds each exchange's opening and closing times and its holidays.
While a market is closed only AMO and GTT entries are taken (check `MARKET_OPEN`), paper included, and prices are not
judged by their age. **Enter the holidays of each new year there** from the exchange's circular.

**Zerodha without a data plan.** `ZERODHA_PRICES_FROM=FYERS` (market-data-service; empty by default) answers a Zerodha
account with Fyers prices; the user then logs in to both. Empty, each account sees only its own broker's prices.

**Fyers orders are not live yet either.** The Fyers (API v3) adapter does what Zerodha's does: regular, AMO and GTT
orders, changes, cancels, order updates, funds, margin, positions, holdings and conversions, tested against a
simulated Fyers (`Fyers*Test`). Switch it on with `FYERS_ORDERS_ENABLED=true` in order-service,
`FYERS_DATA_ENABLED=true` for market-data-service and SQL broker 05 and order 32. The user's Fyers app must be a
trading app (its ID ends in -200) with the redirect URL `<app>/fyers/callback` and the static IP of
execution-gateway (or of order-service without a gateway). What differs from Zerodha:

- SL-M is taken for NSE shares only; a GTT's legs share one side and product; no iceberg, no minutes validity, no BSE
  currency; a CNC or MTF position is not converted.
- Fyers does not say which order a GTT placed. AlgoTrade looks for it in the order book, and when it cannot be told
  apart it alerts once and places nothing in its stead, so a position is never sold twice.
- With both brokers on, each account's prices, charts, option chain and instrument list come from its own broker. Paper
  uses the first broker of `app.paper.price-feed` (order-service) and `app.feed-order` (market-data-service) the
  trader is logged in to.

- **Instrument list:** the order ticket searches Zerodha's list of everything tradable (`GET /instruments`, about
  100,000 stocks, futures and options). market-data-service owns it: it downloads it with the searching trader's own
  Zerodha login, in the background, the first time someone searches after 08:30 IST (`fresh-from`), and keeps
  it in memory, indexed by name, token, underlying and expiry; the old list answers until the new one is in.
  order-service's `/api/instruments` (search, status, refresh) asks market-data-service's internal API
  (`/internal/v1/instruments`, with `X-Internal-Key`), so the screens did not change. "Load now" in the search box
  (`POST /api/instruments/refresh`) loads it at once. A list that arrives broken is not kept. Without a Zerodha
  login today the search says so; with Zerodha data off, or `MARKET_DATA_URL` or `INTERNAL_API_KEY` not set, there
  is no list. Each broker's list is its own: `?broker=ZERODHA` on search, status and refresh; none named, the side
  your switch is on. Paper searches its price feed's list.
  The ticket warns when a price is not on the instrument's tick (e.g. 0.05) or a quantity is not a whole number of
  lots, and does not send such a plan to Zerodha. The engine checks the same on the server for every Zerodha plan,
  against today's list: `LISTED` (on the list and not expired), `TICK_SIZE` (entry, stop and target on the tick) and
  `QUANTITY` (whole lots; a plan sized by the engine is rounded down to whole lots). Without today's list the plan
  fails `LISTED` and the list starts loading with your login: check again a moment later. Paper plans have no list.
- **Finding instruments to add:** `GET /api/instruments/search?q=&kind=&group=&exchange=&limit=` (at most 250).
  `kind` is STOCK, ETF, INDEX, FUTURE or OPTION (repeat it for several); `group` is a ready-made list from
  `GET /api/instruments/groups` (Nifty 50, Bank Nifty, sectors, F&O stocks). With a kind or a group, `q` may be left
  out. market-data-service reads the ETFs, sectors and index members from NSE's public files once a day
  (`app.reference` in its `application.yaml`; add a list there); without them the search still works, with no
  ready-made lists.
- **Watchlists and prices** (the trading page): `GET` and `POST /api/watchlists`, `PUT` and
  `DELETE /api/watchlists/{id}`, `PUT /api/watchlists/order` (`{"ids":[2,1]}`). A list has a name and groups, and is
  saved whole with the `version` it was read at: a list changed elsewhere since answers 409 `WATCHLIST_CHANGED`.
  Limits: `app.watchlists` (20 lists, 250 instruments and 20 groups a list).
  Prices: `GET /api/market/quotes?i=NSE:INFY&i=NSE:NIFTY 50` (at most `app.market.max-instruments`, 300) and `GET /api/market/indices` (NIFTY 50,
  NIFTY BANK, SENSEX), for one account (`?broker=PAPER` or `ZERODHA`; none named, the side your switch is on):
  last price and the day's change, read from market-data-service in one request (its ticker, so the page's 2 s
  polling never spends Kite's quote limit), kept 2 s per user; the page polls every 2 s. A live account shows its own broker's prices only: without a
  login today, no price and `loginNeeded`, never a paper or another broker's price. When market-data-service does not
  answer, the last prices serve for 30 s. What one user's login read is never shown to another user. Indices are named as Kite names them, spaces and all, and are never traded. These need only `broker:read`:
  they place nothing. Market data does not need the static IP; only placing orders does.
- **Saved screens:** `GET /api/workspace/{kind}`, `GET`, `PUT` and `DELETE /api/workspace/{kind}/{name}`, where kind is
  `preferences`, `layouts`, `chart-templates`, `drawings` or `strategies`: any JSON object, kept per user as the screen wrote it
  (limits: `app.workspace`). The same on paper and live; needs `broker:read`.
- **Changing a plan** (`POST /api/trading/plans/{id}/change`, with `clientKey` and the prices that change): a waiting
  entry can change its limit, stop and target; an open position its stop and target. A change may only make the trade
  safer: it never raises the risk or the money set aside, the stop of a position only moves closer to the price, and
  the reward to risk and the price band still hold. A stop or target change, and an entry limit change, is sent to
  Kite (`PUT /orders/:variety/:order_id`) as a change of its own, with its own key, and is trusted only once the order
  book or the order stream shows the new price; until then the old price holds and a second change waits. A change
  with no answer is looked up like an order, never sent again. An entry that fills before its change applies fills at
  the old price, and the journal says so. Iceberg entries cannot be changed (cancel and place again).
- **Sessions:** order-service reads the day's Kite session from broker-service's internal API,
  `GET /internal/v1/broker-sessions/ZERODHA/users/{id}`, with the header `X-Internal-Key`. Set the same
  `INTERNAL_API_KEY` (at least 32 characters, `openssl rand -base64 32`) in `broker-service/.env` and `order-service/.env`.
  Without it the internal API answers 404, and order-service refuses to start with Zerodha enabled.
- **Order updates:** one Kite WebSocket per user while they have an order live at Zerodha, reopened after a drop
  (5 s, doubling to 60 s). The order book is read after every reconnect and every 30 s, so a missed message is
  caught. Run a single order-service instance: Kite allows 3 sockets per API key.
- **Discipline on live data:** a ZERODHA plan is judged on its last traded price from market-data-service (kept 1 s;
  no answer: the plan is not decided, 503, never a stale or made-up price) and the funds free at Zerodha (`/user/margins`, the segment's `net`, kept 2 s),
  never on the paper book or account. The funds check compares the available margin with Zerodha's margin for the entry
  (`POST /margins/orders`, counting open positions and orders, kept 2 s), not its full value, and an engine-sized plan
  is sized on it; the plan sets that margin aside. **Available margin** is the deployable share of the capital
  (`capital.deployable.percent`, e.g. 60%) less the margin in use, and never more than the free cash: with ₹1,00,000,
  60% and ₹20,000 in use, ₹40,000 is left for new positions; the other ₹40,000 is the reserve and is never offered.
  Options have two rules of their own: the premium paid for options bought in a day
  (`options.maxPremiumPerDay.percent`), and selling one with nothing bought against it
  (`strategy.undefinedRisk.allowed`). One position has two limits, checked apart: its size
  (`exposure.maxPosition.percent`, check `POSITION_SIZE`) counts the value of shares, and the capital it uses
  (`exposure.maxCapitalUtilization.percent`, check `CAPITAL_UTILIZATION`) counts the margin of futures, intraday and MTF
  or the premium of options. A contract is worth many times the capital behind it, so futures and options have no
  position size: their risk, the capital they use and their sector limit them. **Adding to a position** (averaging) is
  allowed: orders for the same instrument and side are one position, which needs no further free place, and the risk, the
  size and the capital of the whole of it are held to the limits of one position. The other side, or another
  instrument, is a new position. One sector's share (`exposure.maxSector.percent`: a company's sector as NSE gives
  it, or the index a contract is on) counts what positions set aside: margin, premium, or the full value of shares bought
  in full. A position whose stop is not confirmed at the broker within `plan.stopPlacement.seconds` of its fill is closed
  at market, with an alert (`STOP_LATE`). No margin
  answer: a live plan is not decided (503); paper (priced with its feed broker's margin, your own login) counts the
  full value and says so, except an option sold, whose funds check then fails. Capital, open positions and open risk count per broker; entries, losing streaks,
  cooldowns and re-entry waits count across brokers. `GET /api/trading/status?broker=ZERODHA` shows the limits on Zerodha's funds.
  `GET /api/trading/brokers/live` lists the live brokers a trader may choose to trade with, on either side.
  `GET /api/trading/brokers` lists where plans can go on the side you are working on: `PAPER` on paper, each live
  broker switched on here in live; the trading screen offers exactly these.
- **Paper and live, kept apart:** each user has a switch, `GET`/`PUT /api/trading/mode` (`{"mode":"LIVE"}`;
  default `PAPER`). Every `/api/trading/**` request then works on that side only, in its own database schema
  (`paper` or `live`, SQL 15): a paper screen can neither read nor change a live plan, order, GTT or basket, nor the
  reverse, and a plan, status, positions or holdings call naming a broker of the other side is refused (409
  `MODE_MISMATCH`). `/api/paper/**` is always paper. A client may send `X-Trading-Mode: PAPER` or `LIVE` (the side
  its screen shows); when the user has switched elsewhere since, nothing runs (409 `MODE_CHANGED`, reload). Without
  the header the switch decides; `app.trading.mode.header-required: true` makes it compulsory once every client sends
  it. Switching never touches running trades: live stops, GTTs and intraday exits go on while you are on paper, and
  the reverse. Ids are counted per side (paper plan 5 and live plan 5 are different plans). The kill switch and
  `/api/trading/mode` work across both sides.
- **Broker isolation:** a Zerodha account uses only Zerodha data, end to end: its prices, funds, positions,
  holdings, instrument list and margins come from Zerodha with your own login, and nothing else stands in. Paper code
  and each broker's code reach each other only through the broker-neutral interfaces; `BrokerIsolationTest`
  (ArchUnit plus a source scan) fails the build if code crosses that line or wires a broker in by its code.
- **Paper on live prices:** paper trades on the market's real prices, read from `app.paper.price-feed` (Zerodha)
  with each trader's own login; open paper orders are checked against them every 2 s (`app.paper.feed-every`) and
  fill on their own. Not logged in: the screen says so (`loginNeeded`), and a typed price
  (`PUT /api/paper/prices`) stands in, marked `TYPED`. A typed price is refused while the feed gives one (409
  `LIVE_PRICE`), so paper results stay honest. Prices are per trader: one trader's prices, live or typed, never
  move another's paper.
- **Charges:** one engine for paper and live. When an order fills, its brokerage, STT, exchange fee, SEBI fee, stamp
  duty, IPFT, DP and GST are worked out with the rates in force at the fill and saved with it, once (never
  recalculated): `GET /api/trading/plans/{id}/charges`. A live fill takes its broker's rates; a paper fill takes the
  rates of paper's feed broker (Zerodha), so paper costs what the same trade would live, and the charges come off the
  paper cash. A plan shows `charges` and `netPnl` (profit after charges); a fill no rate covers is kept as not
  recorded, with why, and its plan's `charges` and `netPnl` are then null, never guessed. Plans from before SQL 17
  show null. Loss limits still count profit before charges.
- **Same-day delivery trades:** shares bought and sold on the same day (CNC or MTF) are not delivered, so, as on a
  contract note, they pay intraday charges (STT on the sell only, intraday brokerage and stamp duty, no DP). Each
  delivery fill meets the day's earlier opposite delivery fills of the scrip on that account, oldest first: the
  quantity it meets is charged as intraday (`intradayQuantity`), the rest as delivery. The earlier fills keep their
  rows; each gets a correction (`adjustments` in `/plans/{id}/charges`, journal entry `CHARGES_ADJUSTED`): intraday
  minus the delivery charges it paid, at the rates of its own time, added to its own plan and, on paper, to the cash.
  DP is charged once per scrip a day, on a sell that takes shares out of the demat, and given back when the day's
  buys meet every such sell. MIS fills are intraday already and are not netted with CNC ones.
- **Charges before placing:** `GET /api/trading/charges/estimate` (`broker`, `instrument`, `side` of the entry,
  `quantity`, `entry`; optional `exit`, `product`, `sameDay`, `settle`) prices both legs with the same rates and
  calculator as a fill: the entry on its side, the exit on the other, the total, the breakeven exit price and, with an
  exit price, the P&L before and after charges. Paper uses its feed broker's rates. CNC or MTF closed the same day is
  charged as intraday with no DP; held overnight, the sell pays DP. MCX and currency values count the contract
  multiplier (none kept: 409 `NO_MULTIPLIER`). `settle` (an NFO or BFO option held to expiry, the underlying's
  settlement price): a bought option in the money is exercised and pays STT on its intrinsic value (`OPT_EXERCISE`),
  a sold one pays nothing more, one out of the money expires worthless; the breakeven is then a settlement price.
  With product MTF, `days` (nights held) and `ownMoney` (the margin paid) add the interest and pledge charges.
  Not included: the extra flat brokerage of an order that fills in parts. No rates for the segment:
  409 `NO_CHARGE_RATES`.
- **MTF interest and pledging:** shares held with MTF are charged as they are held, on paper and live: interest for every
  day from the day after the buy to the day of the sale, on what the broker funded, and the pledge and unpledge charges.
  They are written once a day (`app.reports.holding-costs-cron`; days missed are made up), added to the plan's charges and,
  on paper, taken from the cash; `holding` in `/plans/{id}/charges` lists them. Zerodha publishes the rate and no more about
  the days it counts, and pledges per stock, not per plan, so a contract note may differ slightly.
- **Margin calculator:** `GET /api/trading/margins?instrument=&side=&quantity=&price=` (no quantity: one lot; no price: the
  last one): for every product the instrument has, the margin, the leverage, the most your money limits allow and the limit
  that stops it, and for MTF the loan and its interest a day. The same margins and limits a plan is judged with.
- **What the account is worth:** read on weekdays at 15:40 and 23:40 IST (`app.reports.account-value-cron`; the day's last
  reading stays) from the cash, the margin in use, the P&L of open positions and the holdings:
  `GET /api/trading/account-values?from=&to=`. A day without a login or a price has no value; none is made up. Positions
  made outside AlgoTrade are not counted.
- **Reports:** `GET /api/trading/reports/trades?from=&to=` gives every closed trade with its P&L before and after charges and,
  for a tax return, the totals by kind: intraday, short term, long term (held more than 12 months) and futures and options
  with their turnover. `GET /api/trading/reports/tradebook?from=&to=` gives every fill with its charges. Only trades placed
  through AlgoTrade are in them; check the broker's own tax statement before filing.
- **Live order updates:** `GET /api/trading/stream` (Server-Sent Events) says which of your plans and orders changed, on
  your side, as soon as it is saved (`changes`; `alerts`: price alerts just crossed; `ready` first, `status` when quiet). The screen then reads them again.
  `app.trading.stream`: `timeout` (30m), `keep-alive` (20s), `max-per-user` (10).
- **Contract multipliers and freeze limits** (`/api/admin/contracts`, scope `settings:defaults`): Kite counts MCX,
  CDS and BCD quantities in contracts (CRUDEOIL: 100 barrels each) and its instrument list does not carry the
  multiplier (Fyers's list does: with no row of the admin's, it is used), and no broker API gives the exchange's freeze quantity, so the admin keeps both, effective-dated like
  charge rates, per broker, exchange and underlying (the list's `name`: CRUDEOIL, NIFTY; a freeze limit may be `*`
  for every underlying of the exchange). Every rupee figure of a plan (risk, value, funds, P&L, charges, paper cash)
  is price x quantity x multiplier, kept for the broker the prices come from (paper: the trader's own login, or any
  broker that knows it); an MCX, CDS or BCD plan with no multiplier known fails `MULTIPLIER`, never a guess.
  A plan above the freeze limit fails `FREEZE_QUANTITY` and sizing stops at it, so every stop, target and exit goes
  out as one order (Kite's `autoslice` is not used: it refuses orders under the limit and splits one order into
  many). No limit kept: none is checked. The positions screen warns (`warnings`) when Zerodha shows a different
  multiplier for a position than its plan was decided with.
- **Charge rates:** brokers publish no rates API, so the admin keeps them (`/api/admin/charge-rates`, scope
  `settings:defaults`). A change is a new row from its start (now or later, never back-dated), so fills already
  priced keep what they had; the list marks each row `inForce` or not. Rates, multipliers and freeze limits are held in memory and
  read again at once after an admin change (a change made by hand in the database shows within 5 minutes). Not
  modelled: agri commodity rates.
- **Paper slippage:** off by default. `PUT /api/paper/slippage` (0 to 1%) makes paper MARKET and SL-M fills that much
  worse (a buy higher, a sell lower, to the paisa); LIMIT and SL fills stay at their price. Each paper order keeps
  the market price it filled on.
- **Paper periods:** a paper reset ends the current period, freezing its trades, wins, profit before and after
  charges and ending cash, and starts the next with the new money; nothing of the old run is lost
  (`GET /api/paper/periods`).
- **Daily snapshots:** each finished day's results per trader and account (trades, wins, losses, profit before and
  after charges, fills; paper's end-of-day cash when written before 09:00 IST) are written once, on their own side,
  at :05 past every hour for the last 7 days (`app.reports.snapshot-cron`), so a day missed while the service was
  down is caught up: `GET /api/trading/snapshots?from=&to=` (days, at most 366; by default the last 30).
- **Kill switches per account:** `scope=PAPER`, `scope=ZERODHA` (a live broker switched on here) or `scope=ALL`
  (the default: stop everything). Each cancels the entries still waiting on what it covers. Releasing PAPER is
  immediate; a live account or ALL waits until midnight IST when pre-commitment is on. The admin's platform switch
  stops everyone on both sides.
- **Orders:** a plan's entry chooses, under "More" on the ticket (`GET /api/trading/brokers/{code}/choices` lists what
  that broker offers):
  - product: CNC (delivery; the default on NSE and BSE), MTF (margin) or NRML (futures, options, currency, commodity;
    their default) or MIS (intraday). Zerodha squares MIS off at 15:25 (equity), 15:26 (F&O) and, by default here,
    23:30 (MCX), and cancels the plan's stop and target with it; so AlgoTrade closes an open MIS position
    at market 10 minutes earlier (15:15 for equity) and cancels a waiting MIS entry, and new MIS entries stop 15
    minutes before that (the engine's `MIS_CUTOFF` check: 15:00 for equity). Paper does the same. The times are
    `app.trading.intraday.square-off.<EXCHANGE>` (e.g. `NSE: "15:25"`), `exit-before` (10m) and `entries-stop` (15m):
    Zerodha may move them on volatile days, so set them when its bulletin does. Converting a position between MIS and
    CNC is on the positions screen.
  - variety: regular, AMO (sent now, placed when the market opens; cancelled as AMO until it reaches the exchange,
    then as regular), iceberg (2 to 50 legs) or GTT (Zerodha only: the entry waits at Zerodha, for up to a year,
    until the price reaches it, then a limit order at that price is placed for the day; a LIMIT entry, not MIS,
    validity DAY; the price band does not apply to it).
  - validity: DAY, IOC, or TTL (1 to 375 minutes).

  **Order rate.** Orders go to a broker no faster than its limit for one login (Zerodha: 10 a second), counted per
  user: a burst up to the limit goes at once, the next ones wait their turn, and one that would wait longer than
  `app.trading.order-rate.max-wait` (5 s) is refused (`RATE_LIMITED`) without being sent, so the broker never
  answers 429.

  **Stop and target.** A position held overnight (CNC, NRML, MTF) at Zerodha gets its stop and target as one
  two-leg GTT (OCO: when one fires, the other stops), so they last past the close, where day orders would be
  cancelled. A GTT places limit orders only, so the stop leg's limit is `app.trading.protection.limit-percent` (1%)
  beyond the stop, rounded to the tick; a gap past even that leaves it unfilled, and after `fill-wait` (30 s)
  AlgoTrade cancels it and closes at the price of then. An intraday (MIS) position, or one at a broker without GTTs
  (paper), gets a regular stop and LIMIT target for the day: SL-M, or SL with that same limit where the exchange takes
  no SL-M (every option, and everything on BSE, BFO and BCD). A market exit the broker refuses (stock and commodity
  options) goes again as a limit order beyond the last price. If the GTT is refused, the day orders go instead; if it ends
  at the broker without firing, it is placed again. Each GTT is stored before it is sent and never re-sent: with no
  answer it is looked for in Zerodha's GTT list at 2, 5, 15 and 30 s. An active one is read every
  `gtt-check-every` (5 s); when it fires, the order it placed is followed by Zerodha's order id. Changing the stop or
  target of such a position changes the GTT; an exit deletes it before the market order goes. `GET /api/trading/gtts`
  lists your GTTs; the trading page shows them under GTT.

  **Order book.** `GET /api/trading/orders` lists today's orders (midnight IST on) and older ones still live, newest
  first, with their plan; `GET /api/trading/orders/{id}/events` is one order's journal. The trading page shows them
  under Orders, refreshed every 3 s with the data's age: filter by status; change or cancel a waiting entry, change
  a stop or target, exit the position (a stop or target is never cancelled on its own), or repeat a plan's ticket.

  **Price alerts.** `/api/trading/alerts` keeps the prices you want to be told of, on paper and live apart: GET lists them,
  POST `{"instrument":"NSE:INFY","price":1500}` creates one (an index too), PUT `.../{id}` with `{"price":...}` or
  `{"active":false}` moves it or turns it off, DELETE removes it. An alert tells once, when a fresh price is on the other
  side of it than before: at once over `/api/trading/stream` (event `alerts`), and by email. It is off then; turning it on
  or moving it watches again. The same instrument and price is one alert, and you keep up to 100. It never places an order.
  Settings under `app.price-alerts`. Without a price feed nothing is crossed.

  **Positions and holdings.** `GET /api/trading/positions?broker=` lists AlgoTrade's open positions (its open
  plans) valued at the last price, with how each is protected (GTT, day orders, none) and what it can be converted
  to; at a live broker it also lists the broker's own positions, each marked as managed here or placed outside
  AlgoTrade. Those outside are only shown: every order here goes through a plan. `GET /api/trading/holdings?broker=`
  is the demat account (a live broker only). `POST /api/trading/plans/{id}/convert` with `{"product":"CNC"}`
  converts an open position: intraday (MIS) to the product it is held overnight in (CNC for shares, NRML for
  futures and options), or back to MIS on the day it opened, before intraday entries close. What the new product needs beyond the margin
  already set aside must fit in the available margin (409 `INSUFFICIENT_MARGIN`), and is set aside once converted. Its stop and target
  come off first, so none is left working in the old product; the conversion goes once (Zerodha: `PUT
  /portfolio/positions`), then they are placed again in the new product (a GTT when held overnight), or in the old
  one if the broker refuses. An unanswered conversion is never re-sent: the broker's positions are read 2, 5, 15 and
  30 s later to settle it. An exit asked for meanwhile drops a conversion not yet sent, or waits for one that was.
  The trading page shows all of this under Positions.

  **Baskets.** `/api/trading/baskets` keeps your saved baskets: a name, a broker, and up to 20 plans in order (GET
  lists them, POST creates, PUT saves one whole, DELETE removes it; plans it placed stay). `POST .../{id}/check`
  places nothing: each item is decided alone, as the engine would now, and those it would take are priced together
  (Zerodha: `POST /margins/basket`, counting open positions, so a hedge shows its benefit; paper: each entry's
  own margin, its feed broker's or else its full value, with no hedge benefit) against your available margin. `POST .../{id}/place` with `{"clientKey":"..."}` places the items in order, each
  a plan of its own under every rule (Kite has no endpoint that places a basket), and stops at the first one
  refused or failed: the rest are not sent, so a hedge is never left half placed without you seeing it. An item
  whose plan from an earlier placing is still waiting or open is skipped; the same key again places nothing twice.
  The trading page shows them under Baskets, with the same ticket as a single plan to add items.

  **Option strategies.** `/api/trading/strategies` takes up to 10 options on one underlying as one trade:
  `{"name","legs":[{"instrument","side","quantity"}],"product","stopLoss","target","clientKey"}`, the stop-loss and target
  in rupees on the combined profit. `POST .../check` decides it and places nothing. The engine judges it whole: the margin
  of all legs together (`POST /margins/basket`; paper: its feed broker's), its largest loss at expiry from the limits its
  legs go out with, and the money rules of a single plan. Reward to risk is not asked for. The stop-loss may be left out
  only when every option sold is covered by one bought; otherwise `strategy.undefinedRisk.allowed` must be on and a
  stop-loss given. It counts as one entry and one open position, and wins or loses as a whole.
  `POST /api/trading/strategies` places it: the bought legs first, the sold ones once those have filled, each as a limit
  order `entry-limit-percent` beyond its last price. If a leg is refused, or not every leg has filled within
  `fill-wait`, what had filled is closed again (`FAILED`, alert `STRATEGY_FAILED`). Closing (`POST .../{id}/exit`) buys
  the sold legs back first. `PUT .../{id}/exits` changes the stop-loss and target, never to a higher risk.
  **No exchange or broker holds that stop-loss**: order-service watches the combined profit every `check-every` while the
  exchange is open, so nothing closes the strategy while the service is down. When live prices are missing for
  `unwatched-after`, you are told (`STRATEGY_UNWATCHED`). The intraday square-off, the kill switch (while it is being
  placed) and cancelling one leg act on the whole strategy; settings under `app.trading.strategies`.

  **Expiry.** A future or option plan saves an instrument snapshot when it is made, from its broker's list (paper:
  its feed's): underlying, CE/PE/FUT, expiry, strike, lot size, and how it settles (CASH or PHYSICAL, and the NSE or
  BSE instrument whose close it settles on). A contract not on the list here takes no plan (409
  `INSTRUMENT_UNKNOWN`): it could not be settled. Settlement reads only the snapshot, never the list of the day,
  which drops a contract once it has expired. Once the contract stops trading (`app.trading.expiry.close`: NFO and
  BFO 15:30, CDS and BCD 12:30, MCX 23:30) nothing more is sent for it, an exit is refused (409
  `CONTRACT_EXPIRED`), and an entry still waiting is cancelled. An open position with a settlement spot is settled
  by AlgoTrade the day after expiry, on both sides, on the verified close of that spot on the expiry day (Kite's
  day close, from market-data-service; never a live tick): an option at its intrinsic value (0 out of the money), a
  future at the price; cash or delivery as the snapshot says. It closes with exit reason `EXPIRED`, no order; its
  stop and target are cancelled. Charges: a bought index option in the money pays the exercise STT
  (`OPT_EXERCISE`); worthless, assigned or cash-settled ones pay nothing more; a stock contract delivers shares (an
  alert says so and `GET /api/trading/deliveries` lists them; its delivery charges are not modelled). MCX, CDS and BCD contracts, and any whose close cannot be
  read or is not out by the second day, get an alert once a day: settle them with `POST
  /api/trading/plans/{id}/settle` `{"price":6100.5}` (`delivered` only for a contract whose snapshot has no rule;
  one that contradicts it is 400 `CONTRACT_INVALID`). `GET /plans/{id}/charges` shows the settlement and its audit.

  **Entry types.** MARKET, LIMIT, SL (`entryTrigger` and `entryPrice`) and SL_M (`entryTrigger`): an entry that waits
  for its trigger, a buy above the price and a sell below it. Zerodha takes no SL_M for options or on BSE, BFO and BCD:
  the check says so and offers SL. An entry partly filled when it is cancelled is an alert, not a position here.

  The exit is a market order in the plan's product. A plan that Zerodha would refuse (CNC on
  NFO, NRML on NSE, TTL without minutes, ...) is refused before anything is decided. Cover and auction orders are not
  offered.
  Paper simulates regular DAY orders only. MARKET and SL-M orders are sent with `market_protection`, which Kite
  requires for API orders.

**Market data (market-data-service, 8084) is off until the Kite Connect data subscription is active.** It is built
and tested against a simulated Kite (ticker packets, `/quote`, `/instruments`, historical candles). Switch it on
with `ZERODHA_DATA_ENABLED=true` and the same `INTERNAL_API_KEY` as broker-service; each user's own Zerodha login of
the day is used, never another user's. Off, data calls answer 503 `MARKET_DATA_OFF` (`/status` says so); not logged in, 409
`BROKER_LOGIN_NEEDED`. Every endpoint needs `broker:read` and places nothing. Add `market-data-service` to
auth-service's `app.jwt.audiences` (done in `application.yml`) so user tokens are valid there.

- **Live prices:** one Kite ticker WebSocket per user, opened when something is watched and closed 30 s after the
  last viewer leaves; only the instruments being watched are subscribed (at most 3,000 a socket), each in the
  richest mode asked (`ltp`, `quote`, `full` with 5-level depth). A socket that goes silent for 10 s is reopened
  (2 s, doubling to 60 s). `/quotes` answers from the ticker when the instrument is live there, otherwise from
  Kite's `/quote` (at most one request a second, 500 instruments).
- **Streaming to the browser:** `/stream` and `/option-chain/stream` are Server-Sent Events: a `snapshot`, then
  `ticks` (only what changed, at most every 250 ms), `candles` (the forming candle), `chain` (once a second) and
  `status`. At most 200 instruments a stream and 5 streams a user. `depth=NSE:INFY` (up to 5) adds the whole order book
  of an instrument: 5 levels a side, and from Fyers 20 for NSE shares, futures and options (`app.fyers.depth-levels`;
  its tick-by-tick socket, `app.fyers.depth-url`), for as many instruments at a time as the plan allows
  (`app.fyers.standard.deep-books` 1, `prime.deep-books` 5); the others, and MCX and BSE, stay at 5.
- **Commodities:** `MCX:CRUDEOIL` stands for a commodity like an index: the price, candles and order book of its future
  next to expire (the day after the expiry, the following one), named in `contract` with its `contractSize`. It can be on
  a watchlist and a chart, and its option chain is priced on it. Orders name the contract itself.
- **Candles:** `/candles?i=&interval=&from=&to=&continuous=` (`minute`, `3minute` ... `60minute`, `day`). Past days
  are fetched from Kite once, in Kite's chunk sizes and at most 3 requests a second, and kept in
  `algotrade_market_db` (`candles`, `candle_days`; a day with no trading is kept as empty, so it is not asked
  again). Today comes from Kite (kept 30 s) merged with the candles built from live ticks. `continuous` is for
  futures only.
- **Option chain:** `/option-chain?underlying=NIFTY&expiry=&strikes=15` (NFO, BFO, MCX, CDS, BCD): every strike's
  call and put with price, change, bid/ask, volume, OI, IV and Greeks (delta, gamma, theta a day, vega a vol point),
  the ATM strike, PCR and max pain of the strikes shown. Pricing is Black-76: for index and stock options the
  forward comes from put-call parity at the ATM strike, for MCX and currency options from the underlying future.
  IV is from the bid/ask mid when both are quoted, else the last price. Each leg also has `previousOi` (the open
  interest at the last close, from Kite's daily candles, read once in the background and kept) and `oiChange`; the
  chain has `callOiChange` and `putOiChange` once every leg's is known. Each leg's `instrument` is the order-service
  instrument name, so an order from the chain is an ordinary plan (`POST /api/trading/plans`) with every product,
  variety and validity the broker allows (`/api/trading/brokers/ZERODHA/choices`), and
  `/api/trading/charges/estimate` prices it before it is placed.
  `/option-chain/underlyings` lists everything with options (exchange, name, INDEX/STOCK/COMMODITY/CURRENCY, and the
  instrument it is priced on); `exchange` left out: every exchange.
- **A chain's history:** `/option-chain/history` (same parameters as the chain) gives the last session every five
  minutes: call and put OI in total and by strike, PCR, max pain, at-the-money IV, and the premium of the straddle and
  of a strangle two strikes away. Kite has no such history, so it is put together from the candles of each contract,
  read in the background (three requests a second; a chain of 15 strikes a side takes about 20 s). The answer says how
  far it is (`loading`, `read`, `of`); ask again until it is done. It is read again after `history-for` (3 min).
- **F&O scanner:** `/option-scan` puts every NSE underlying side by side on its near-month contracts: price,
  at-the-money IV and its percentile, the move the straddle prices in, the change in futures OI and what it means with
  the price (long or short build-up, short covering, long unwinding). Two quote requests, kept for `scan-for` (1 min).
  The day's IVs are kept in `option_iv_days` whenever it is read, and at 15:20 with the login of someone connected;
  the IV percentile appears once 30 days are there.
- **order-service's prices:** with `MARKET_DATA_URL` set, order-service reads Zerodha prices (the watchlist, the
  engine's last price, positions) from `GET /internal/v1/quotes?userId=&i=&mode=` here, with the service key
  (`X-Internal-Key`, the same `INTERNAL_API_KEY`; no key: the internal API answers 404). Asking keeps the instruments
  on the ticker, so polling every 2 s reads the stream, not Kite's one-quote-a-second API. This is order-service's
  only price path: when this service cannot answer, order-service has no price (UNAVAILABLE) and decides nothing on
  it; no login is no login.
  Each instrument it lists carries its settlement rule (`settlement` CASH or PHYSICAL, `settlementSpot`): an NFO or
  BFO index contract settles in cash on its `spots` entry, a stock contract by delivery on `NSE:` or `BSE:` and
  its name; CDS and BCD in cash with no spot here; MCX none. Settlement prices come from
  `GET /internal/v1/settlement-prices?userId=&instrument=&day=`: the NSE or BSE instrument's day close from Kite,
  `known` and `verified` only once that day is over; anything else answers 400.
- **order-service's instrument lists:** `GET /internal/v1/instruments/search`, `/groups`, `/find`, `/status` and
  `POST /refresh`, with the same key.

**Execution gateway (8085).** Zerodha takes orders only from the static IP registered with it. With `EXECUTION_GATEWAY_URLS`
set, order-service sends every order, GTT, funds, positions and margins call to
`/internal/v1/brokers/ZERODHA/...` there, and the gateway makes it from its own address with the user's session (which it
reads from broker-service). It passes only the calls listed in its `application.yaml` (`allow`), at most 10 orders a
second per login, and never repeats one. No answer from the broker
is `UNKNOWN`: order-service looks the order up, never sends it again. Two instances on two whitelisted IPs: the second
is asked only when no connection to the first could be made (so nothing was sent). The order stream (WebSocket) stays in
order-service. The two talk plain HTTP with the service key: keep them on one host or a private network.

**News (news-service, 8087).** Each source in `application.yaml` (`app.feeds`, `app.nse`, `app.marketaux`) is read at its
own pace; the last reading is kept in the database, so a plan's limit of requests a day holds across restarts. Any other
plain RSS feed is added there without code. What a source publishes twice is kept once. API (scope `broker:read`):
`GET /api/news?topic=&symbols=&before=&limit=`, `/api/news/calendar?from=&until=`, `/api/news/sources` (when each source
last worked, and why not). The web app finds it at `NEWS_SERVICE_URL` (default `http://localhost:8087`).

**The market as a whole (market-data-service).** `GET /api/market-data/market-scan?group=NIFTY_50` puts the shares of an
index side by side (change, volume against the average, 52-week high and low; the last three are read in the background
the first time each day); `GET /api/market-data/participants` gives the open index positions of FII, DII, brokers and
clients from NSE's end-of-day file.

**Emails about trading (notification-service, 8086).** It reads figures from order-service and addresses from auth-service
(internal APIs) and keeps neither. Every email is a row of `email_messages` first, so none is lost or sent twice; a failed one
is tried again after 1, 5 and 30 minutes, 2, 6 and 12 hours, then it is `FAILED` and an admin can resend it.

- **Audits:** daily (07:30, about the day before) and weekly (Saturday 08:00, the seven days before), one email per side
  (live, paper) with trades in it: trades closed, success rate, result before and after charges and taxes, what share of
  the winnings went to losing trades, charges and taxes, the change against the earlier period, each instrument, each losing
  trade, and every charge. Reports missed while a service was down are sent afterwards (the latest three). The same
  figures as JSON, for the screens: `GET /api/trading/audit?from=&to=` in order-service (your side, at most 366 days).
- **GTT alerts:** fired, refused, unfilled, ended or changed at the broker, within about 20 s. Which journal lines raise an
  alert, and the template used, is configuration (`app.alerts.events`). Paper has no GTTs.
- **Price alerts:** each crossing is one email, within about 20 s (`PRICE_ALERT_EMAILS=false`: only on screen).
- **Admin API** (scope `notifications:manage`): `/api/admin/email-templates` (list, read, create, `PUT` with the `version` it
  was read at, delete, `/preview`, `/{code}/test`; the same API in auth-service for its sign-in emails, which stay there so
  that signing in never depends on this service), `/api/admin/emails` (what was sent, waits or failed; `/{id}/resend`),
  `/api/admin/email-suppressions` (addresses nothing is sent to), `/api/admin/reports/runs` and `/send` (an audit now).
  A template is plain HTML with `{{value}}` and `{{#section}}...{{/section}}`; an edit that would break the real email is refused.
- **Users** (scope `profile`): `GET /api/notifications/preferences`, `PUT /api/notifications/preferences/{code}`
  `{"enabled":false}`, or the link in an email (with `NOTIFICATION_PUBLIC_URL` set).

### When something is down

| What | What happens |
| --- | --- |
| Kill switch | waiting entries are cancelled side by side, and a new plan is refused at once (409 `KILL_SWITCH`), stored nowhere |
| Database | requests answer 503 `TEMPORARILY_UNAVAILABLE` within about 5 s, readiness is DOWN, the service recovers by itself. Send a plan again with the same `clientKey`: it is never placed twice |
| Redis | trading goes on; signing in answers 503 |
| Gateway or broker | an order not sent is refused; one with no answer is `UNKNOWN` and looked up |
| news-service | the Markets page has no news and no calendar; trading is not affected |
| notification-service, or mail | emails wait and are sent later |

**Backups:** `scripts/db-backup.sh` (every database, to a folder and S3; run it nightly) and `scripts/db-restore-check.sh`
(restores a backup into a database of its own, compares it with the live one, drops it).

### Code structure

The same shape in every service; the rules are checked by tests, so the build fails when one is broken.

- **One owner per broker API area.** Each Kite endpoint is called from one service only: logins and sessions from
  broker-service, market data and the instrument list from market-data-service, orders, GTTs, funds, positions and
  margins from order-service. The others ask the owner over its internal API (`/internal/v1/...`, header
  `X-Internal-Key`; the filter is in `algotrade-security-starter`, settings `app.internal.*`).
- **Ports and adapters.** Shared code depends only on interfaces; each broker sits behind them in a package of its own
  and never leaks its JSON, names or errors upward.
  - order-service: `broker/port` (`BrokerOrders`, `BrokerPrices`, `BrokerAccount`, `BrokerRules`, `OrderUpdates`, and
    the optional `GttOrders` and `PositionConversion`), tied together by a `Broker` record and found by code in
    `BrokerRegistry`. A broker states its facts in its `BrokerProfile` (order types, products, varieties, validities,
    changes per order, orders a second, freeze handling, square-off times). `zerodha/` and `paper/` are the adapters:
    paper is a broker like any other (`simulated = true`).
  - market-data-service: `port` (`TickStream`, `CandleHistory`, `InstrumentCatalog`, `QuoteSnapshot`), with Zerodha in
    `kite/`.
  - broker-service: `broker/BrokerLogin` (login URL, token exchange, logout, when the session ends), with Zerodha in
    `zerodha/`; `BrokerLogins` finds one by code.
- **Adding a broker:** a package with its profile and ports, one bean that builds its `Broker`, its settings under
  `app.brokers.<code>.*`, and the broker contract tests (`BrokerContract`; paper and Zerodha pass it); then the same
  in market-data-service (data ports) and broker-service (`BrokerLogin`). No shared class changes.
- **Closed sets are enums** (error codes, check codes, exchanges, segments, order fields); plan and order states move
  only along one transition table each (`PlanStatus`, `OrderStatus`).
- **Hot paths.** What changes a few times a year (charge rates, contract multipliers, freeze limits, trading rules) is
  held in memory and read again after a change, so a plan check makes no query for it; the rate or limit in force at a
  time is one lookup (`EffectiveIndex`). Broker reads kept a few seconds go through one cache (`TtlCache`) that asks
  the broker once however many callers miss together. The option chain finds the strike nearest the spot by binary
  search.

## 5. Manual test

### In the browser (http://localhost:3000)

1. **Register:** enter an email. With `EMAIL_PROVIDER=mock` the code is in the auth-service console:
   `MOCK EMAIL (not sent) | to: you@example.com | subject: Your AlgoTrade verification code | text: ... 202206 ...`
2. Enter the code and a password (at least 8 characters, not a weak one) → registration succeeds.
3. **Log in** → the dashboard opens. Reload the page: you stay logged in (refresh cookie).
4. **Connect Zerodha:** save an API key and secret from your Kite Connect app, then log in at Zerodha. Zerodha returns to `http://localhost:3000/ZERODHA/callback`, which must be the redirect URL set in the Kite app.
5. **Log out** → protected pages send you back to login.
6. **Forgot password:** request a code (logged like step 1), set a new password, log in with it.

### With curl (Git Bash)

```bash
curl -s localhost:8081/.well-known/jwks.json                       # public key(s), no private parts

curl -s -H 'Content-Type: application/json' -d '{"email":"me@example.com"}' \
     localhost:8081/api/auth/register/initiate                     # then read the code in the auth log
curl -s localhost:8081/api/auth/register/roles                     # roles a new user may choose (never Admin)
curl -s -H 'Content-Type: application/json' \
     -d '{"email":"me@example.com","otp":"<code>","password":"<password>","role":"ROLE_TRADER"}' \
     localhost:8081/api/auth/register/complete                     # role is optional: absent = the default role

TOKEN=$(curl -s -c cookies.txt -H 'Content-Type: application/json' \
     -d '{"email":"me@example.com","password":"<password>"}' localhost:8081/api/auth/login \
     | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')

curl -s -H "Authorization: Bearer $TOKEN" localhost:8081/api/users/me
curl -s -H "Authorization: Bearer $TOKEN" localhost:8082/api/v1/brokers
curl -s -H "Authorization: Bearer $TOKEN" localhost:8082/api/v1/broker/accounts
curl -s -H "Authorization: Bearer $TOKEN" localhost:8081/api/auth/sessions             # signed-in browsers
curl -s -X DELETE -H "Authorization: Bearer $TOKEN" localhost:8081/api/auth/sessions/<sessionId>
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" "localhost:8083/api/admin/settings?role=ROLE_TRADER"  # admin: one role's rules (empty until set)
curl -s -X PUT -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' -d '{"value":"2"}' \
     "localhost:8083/api/admin/settings/risk.perTrade.percent?role=ROLE_TRADER"          # admin: set it for the role, at once
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8083/api/settings/me?brokers=ZERODHA,FYERS"  # trading rules that apply to you (on your side: paper or live)
curl -s -X PUT -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' -d '{"reason":"losing with high risk"}' \
     "localhost:8083/api/admin/settings/risk.perTrade.percent/lock?userId=<id>"         # admin: lock it on live to the role's default ({"value":"1"}: to 1); ?role=ROLE_TRADER for a role
curl -s -X DELETE -H "Authorization: Bearer $ADMIN_TOKEN" "localhost:8083/api/admin/settings/risk.perTrade.percent/lock?userId=<id>"  # release it
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" "localhost:8083/api/admin/settings/locks?userId=<id>"  # locks in force (locks/history: every lock and release)
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8083/api/instruments/search?q=nifty%2024000%20ce"  # search the instrument list of your side's broker (?broker=ZERODHA)
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8083/api/instruments/search?group=BANK_NIFTY"  # everything on a ready-made list (kind=ETF: every ETF)
curl -s -H "Authorization: Bearer $TOKEN" localhost:8083/api/instruments/status            # when the list was loaded, or why it was not
curl -s -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/brokers/ZERODHA/choices  # products, varieties and validities a plan can choose there
curl -s -X PUT -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -d '{"prices":[{"instrument":"NSE:INFY","price":1500}]}' localhost:8083/api/paper/prices   # type a paper price (only when no live price comes)
curl -s -H "Authorization: Bearer $TOKEN" localhost:8083/api/paper/prices                   # your paper prices, each with its source (ZERODHA or TYPED)
curl -s -X PUT -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"percent":0.05}' \
     localhost:8083/api/paper/slippage             # paper market fills 0.05% worse (0: off, the default)
curl -s -H "Authorization: Bearer $TOKEN" localhost:8083/api/paper/periods                  # each run of your paper account, the current first
curl -s -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/plans/<id>/charges     # each fill's charges, item by item, the rates used, and same-day corrections
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8083/api/trading/snapshots?from=2026-12-01&to=2026-12-31"  # your daily results on this side
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" "localhost:8083/api/admin/charge-rates?broker=ZERODHA"  # admin: the rate table, each row in force or not
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
     -d '{"brokerCode":"ZERODHA","segment":"EQ_INTRADAY","component":"STT","side":"SELL","percent":0.03,"effectiveFrom":"2027-04-01T00:00:00+05:30","note":"budget"}' \
     localhost:8083/api/admin/charge-rates         # admin: a new rate from its date (exchange: * or NSE; flat, cap: rupees)
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" "localhost:8083/api/admin/contracts?broker=ZERODHA"  # admin: multipliers and freeze limits, each in force or not
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
     -d '{"brokerCode":"ZERODHA","exchange":"MCX","underlying":"CRUDEOIL","multiplier":100,"note":"Kite positions"}' \
     localhost:8083/api/admin/contracts/multipliers   # admin: units per quantity (MCX, CDS, BCD), from now or effectiveFrom
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
     -d '{"brokerCode":"ZERODHA","exchange":"NFO","underlying":"NIFTY","maxQuantity":1800,"note":"NSE circular"}' \
     localhost:8083/api/admin/contracts/freeze-limits # admin: the most one order may hold (underlying * : the whole exchange)
PLAN='{"instrument":"NSE:INFY","side":"LONG","entryType":"MARKET","stopPrice":1490,"targetPrice":1530,"clientKey":"ticket-0001"}'
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d "$PLAN" \
     localhost:8083/api/trading/plans/check        # every discipline check, and the quantity sized to your tightest limit
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d "$PLAN" \
     localhost:8083/api/trading/plans              # place it: fills on paper, then the stop and target wait (same clientKey again: the same plan, nothing placed)
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8083/api/trading/plans?view=OPEN"   # OPEN, TODAY or RECENT
curl -s -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/status              # limits left today, why trading is stopped
curl -s -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/plans/<id>/events   # the plan's journal
curl -s -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/plans/<id>/journal-check  # rebuild the plan from its journal and compare
curl -s -X POST -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/plans/<id>/exit   # close at the last price (cancel: /cancel)
curl -s -X POST -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/positions/exit-all   # square off every position, those sold first; each answered on its own
curl -s -X POST -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/orders/cancel-all    # cancel every entry still waiting (stops and targets stay)
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8083/api/trading/margins?instrument=NSE:INFY&quantity=10"  # margin, leverage and the most you can take, per product
curl -s -N -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/stream            # live: which plans and orders just changed
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"stopPrice":1492.5,"clientKey":"chg-0001abcd"}' \
     localhost:8083/api/trading/plans/<id>/change # move the stop closer (entryPrice, targetPrice the same way)
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"reason":"three losses"}' \
     localhost:8083/api/trading/kill-switch        # your kill switch: no new entries, waiting entries cancelled
curl -s -X DELETE -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/kill-switch  # release (from tomorrow with pre-commitment on)
curl -s -X POST -H "Authorization: Bearer $TOKEN" 'localhost:8083/api/trading/kill-switch?scope=PAPER'  # stop paper only (ZERODHA: that account; ALL: everything)
curl -s -X PUT -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"mode":"LIVE"}' \
     localhost:8083/api/trading/mode               # work on live from now on (PAPER to go back); trades already running go on
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' -d '{"reason":"exchange glitch"}' \
     localhost:8083/api/admin/trading/kill-switch  # admin: stop entries for everyone (DELETE releases at once)
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8083/api/trading/charges/estimate?broker=ZERODHA&instrument=NFO:NIFTY26D3124100CE&side=BUY&quantity=75&entry=120.5&exit=135"  # charges before placing: both legs, total, breakeven, net P&L
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8083/api/trading/charges/estimate?broker=ZERODHA&instrument=NFO:NIFTY26D3124100CE&side=BUY&quantity=75&entry=120.5&settle=24250"  # held to expiry: exercise STT if it ends in the money
curl -s -H "Authorization: Bearer $TOKEN" localhost:8084/api/market-data/status           # Zerodha data on or off, logged in, instruments, ticker
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8084/api/market-data/quotes?i=NSE:INFY&i=NSE:NIFTY%2050&mode=FULL"  # ltp, quote or full (depth)
curl -s -N -H "Authorization: Bearer $TOKEN" "localhost:8084/api/market-data/stream?i=NSE:INFY&mode=FULL&candles=5minute"  # live: snapshot, then ticks and the forming candle (candles=NSE:INFY@5minute&candles=NSE:TCS@15minute: per instrument)
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8084/api/market-data/candles?i=NSE:INFY&interval=5minute&from=2026-12-01"  # history + today
curl -s -H "Authorization: Bearer $TOKEN" localhost:8084/api/market-data/option-chain/underlyings  # NIFTY, BANKNIFTY, stocks, MCX, ... and what each is priced on
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8084/api/market-data/option-chain/history?underlying=NIFTY"  # the session every 5 min; ask again while loading is true
curl -s -H "Authorization: Bearer $TOKEN" localhost:8084/api/market-data/option-scan  # every F&O underlying side by side
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8084/api/market-data/option-chain?underlying=NIFTY&strikes=10"  # nearest expiry; &expiry=2026-12-31
curl -s -N -H "Authorization: Bearer $TOKEN" "localhost:8084/api/market-data/option-chain/stream?underlying=NIFTY&strikes=10"  # the chain once a second
curl -s localhost:8081/v3/api-docs; curl -s localhost:8082/v3/api-docs              # OpenAPI specs (dev profile only)
curl -s -b cookies.txt -c cookies.txt -X POST localhost:8081/api/auth/refresh   # new access token
curl -s -b cookies.txt -X POST localhost:8081/api/auth/logout
```

### What to expect

| Check | Expected |
| --- | --- |
| Call without a token | 401, `"code":"AUTHENTICATION_REQUIRED"`, header `WWW-Authenticate: Bearer` |
| Expired or tampered token | 401, `"code":"INVALID_TOKEN"` |
| Wrong password | 401, `"code":"INVALID_CREDENTIALS"`. 5 failures from one IP lock that IP out of the account for 15 minutes; 20 from any IPs lock the account |
| Sign-up with an email that has an account | 409, `"code":"EMAIL_ALREADY_REGISTERED"`, from `/api/auth/register/check` and `/initiate`; no code or email is sent. The website goes to the sign-in page, where an unfinished authenticator setup goes on |
| Too many requests | 429, `"code":"TOO_MANY_REQUESTS"`, `Retry-After` header |
| Any error | `application/problem+json` with `code`, `detail`, `requestId`; the same id is in the `X-Request-Id` header and in the service log line, e.g. `[8e484734-...]` |
| No broker connected yet | `GET /api/v1/broker/accounts` → `[]` (the frontend shows the connect form) |
| Broker login callback with a missing, reused or foreign `state` | 400, `"code":"BROKER_LOGIN_STATE_INVALID"` (start the broker login again) |
| Trade plan that breaks a rule | 200 with `"status":"REJECTED"` and the failed checks; the rejected plan stays in the journal |
| Paper plan with no price yet (not logged in to Zerodha, none typed) | the `PRICE_AVAILABLE` check fails; log in to Zerodha, or type one with `PUT /api/paper/prices` |
| Typing a paper price while Zerodha's live price comes | 409, `"code":"LIVE_PRICE"`; nothing set |
| A paper CNC trade held overnight (10 INFY bought at 1500.75, sold the next day at 1530) | each fill has its delivery charges (17.83 and 31.22, with DP on the sell); the plan shows `"charges":49.05,"netPnl":243.45`; the paper cash is down by the charges; journal entries `CHARGES` |
| The same CNC trade closed the same day (bought at 1500, sold at 1530) | the buy paid delivery (17.82); the sell is intraday (`"intradayQuantity":10`, 9.82, no DP); the buy's correction is -11.49 (`CHARGES_ADJUSTED`); the plan shows `"charges":16.15`, what MIS would pay |
| A fill with no rates for its segment (or a plan from before SQL 17) | its charges are not recorded (`total` null, `note` says why); the plan's `charges` and `netPnl` are null |
| Admin rate starting in the past, or for PAPER | 400, `"code":"RATE_BACKDATED"` or `"RATE_INVALID"` |
| Paper slippage above 1% | 400, `"code":"VALIDATION_FAILED"` |
| Paper controls (`/api/paper/**`) sent as live (`X-Trading-Mode: LIVE`) | 409, `"code":"MODE_MISMATCH"` |
| Snapshots range longer than 366 days, or `from` after `to` | 400, `"code":"INVALID_RANGE"` |
| Watchlist on live without a Zerodha login | no prices, `"loginNeeded":true`; never paper or typed prices |
| Prices or the instrument list of the other side (`?broker=ZERODHA` on paper) | 409, `"code":"MODE_MISMATCH"` |
| Plan or status while the admin has not set every rule for your role | 409, `"code":"RULES_NOT_SET"`, naming the rules still empty |
| Admin value outside the guard rail (e.g. risk per trade 0.5%) | 400, `"code":"OUTSIDE_GUARD_RAIL"`; a trader's own value may go lower |
| Plan for a live broker that is not switched on (e.g. `"brokerCode":"FYERS"`) | 400, `"code":"BROKER_NOT_AVAILABLE"` |
| Plan whose orders the broker would refuse (CNC on NFO, NRML on NSE, IOC or AMO on Paper, an iceberg at market or on MCX/BCD, an AMO with TTL minutes) | 400, `"code":"NOT_SUPPORTED_BY_BROKER"` with the reason; nothing decided |
| Zerodha iceberg entry worth under Rs 1,00,000 (equity) | the entry is not sent (`Not sent: an equity iceberg order is worth at least Rs 1,00,000 ...`); F&O's 5-lot minimum is left to Zerodha, which refuses it |
| Plan entry as a cover or auction order | 400, `"code":"VARIETY_NOT_FOR_PLANS"` |
| GTT entry at market, as MIS, or not DAY | 400, `"code":"GTT_NEEDS_LIMIT"`, `"GTT_NOT_INTRADAY"` or `"INVALID_CHOICES"`; on Paper `"NOT_SUPPORTED_BY_BROKER"` |
| Change of a position whose GTT has fired (its order is at the exchange) | 409, `"code":"GTT_FIRED"`; exit instead |
| Convert between two holding products (CNC to NRML), to the wrong one (NRML for shares), or to MIS for a position from an earlier day | 400, `"code":"CONVERT_NOT_ALLOWED"` |
| Convert to MIS after intraday entries close, or from MIS once AlgoTrade is squaring it off | 400, `"code":"CONVERT_TOO_LATE"` |
| Basket name already used (any case), more than 50 baskets, or an item id the basket does not have | 409 `"NAME_TAKEN"`, 409 `"BASKET_LIMIT"`, 400 `"ITEM_NOT_FOUND"` |
| Change or convert one leg of an option strategy | 409, `"code":"STRATEGY_LEG"`: change the strategy instead |
| A strategy with a future or share in it, the same option twice, or options on more than one underlying | 400, `"code":"INVALID_CHOICES"` |
| New exits for a strategy that would raise its risk, or leave one without a limited loss unprotected | 409, `"code":"CHANGE_REFUSED"` |
| Convert or change a position already being converted | 409, `"code":"CONVERT_IN_PROGRESS"`; a stop or target whose GTT fired: `"GTT_FIRED"` |
| MIS plan after intraday entries close (15:00 for equity), or on an exchange with no square-off time set | the `MIS_CUTOFF` check fails |
| TTL without minutes, minutes without TTL, iceberg without legs | 400, `"code":"INVALID_CHOICES"` |
| Iceberg with fewer units than legs | 400, `"code":"ICEBERG_TOO_SMALL"` (a quantity sized by the engine: the `ICEBERG_LEGS` check fails) |
| ZERODHA plan for a symbol not on today's list, or an expired contract | the `LISTED` check fails |
| Plan, or exit, on a contract that has stopped trading at its expiry | 409, `"code":"CONTRACT_EXPIRED"`; the position is settled instead |
| Future or option plan for a contract not on the broker's list here (no snapshot can be taken) | 409, `"code":"INSTRUMENT_UNKNOWN"`; nothing decided or placed |
| Settle by hand a contract that still trades, a plan with no snapshot, or cash/delivery against the snapshot | 409 `"CONTRACT_NOT_EXPIRED"`, 400 `"CONTRACT_INVALID"` |
| ZERODHA plan with a price off the tick, or a quantity that is not whole lots | the `TICK_SIZE` or `QUANTITY` check fails |
| ZERODHA plan without today's Zerodha login | 409, `"code":"BROKER_LOGIN_REQUIRED"`; nothing decided or placed |
| ZERODHA plan while Kite or broker-service does not answer | 503, `"code":"BROKER_DATA_UNAVAILABLE"`; nothing decided or placed |
| ZERODHA plan for a symbol Kite does not know | the `PRICE_AVAILABLE` check fails |
| Change that raises the risk or the money set aside, widens a position's stop, or breaks reward to risk or the band | 409, `"code":"CHANGE_REFUSED"`, naming the checks that failed |
| Change while one is on its way, or the order is not yet open at the broker or is being cancelled | 409, `CHANGE_IN_PROGRESS`, `ORDER_NOT_SETTLED` or `ORDER_CANCELLING` |
| Change of an order already changed 25 times, or of an iceberg entry | 409, `MODIFY_LIMIT` or `ICEBERG_NOT_CHANGEABLE` |
| Change of a closed plan; entry price of a filled or market entry; the same prices again | 409 `NOT_CHANGEABLE`; 400 `ENTRY_FILLED`, `MARKET_ENTRY` or `NOTHING_TO_CHANGE` |
| Price gaps through a stop | the stop fills at the new price, not the stop price: the loss is larger, as it is in the market |
| Reset the paper account with plans open | 409, `"code":"POSITIONS_OPEN"` |
| Same `clientKey` sent twice (double click, retry) | the first plan again; nothing placed twice. A key must be 8-64 of `A-Z a-z 0-9 _ -`, else 400 |
| Order call right after order-service starts | 503, `"code":"STARTING"` while it settles orders left from before the restart (a few seconds) |
| Broker does not answer a send | the order is `UNKNOWN` ("Checking with broker"), never sent again; it is looked up by its tag at 2, 5, 15 and 30 s. Not found: `REJECTED`, and the plan `FAILED` (an entry) or the order placed again (a stop, target or exit) |
| Kill switch on | new plans fail the `KILL_SWITCH` check; exits still work, open positions keep their stops |
| Trader releases the kill switch with pre-commitment on | it stays on until midnight IST (`releaseAt`); an admin's release is immediate |
| Trader changes a rule the admin locked (live) | 403, `"code":"LOCKED_BY_ADMIN"`; the same rule can still be changed on paper |
| Trader changes a rule on paper | applies at once, on paper only; live keeps its own value |
| Kill switch on one account (`scope=PAPER`) | paper entries stop; Zerodha entries go on (and the reverse). `scope=ALL` stops both |
| On paper, a ZERODHA plan (or in live, a PAPER one) | 409, `"code":"MODE_MISMATCH"`; nothing decided, Zerodha not asked |
| Switched to live in one tab, the paper tab sends `X-Trading-Mode: PAPER` | 409, `"code":"MODE_CHANGED"`; nothing done (reload the screen) |
| Live, with no live broker switched on | `GET /api/trading/brokers` is empty; status without a broker is 400 `BROKER_NOT_AVAILABLE` |
| Exit asked for twice, or while one is under way | 409, `"code":"EXIT_IN_PROGRESS"` (or `NOT_OPEN` once closed) |
| A stop the broker refuses or cancels | the position is closed at market (`exitReason` `NO_STOP`): a position is never left without a stop |
| `journal-check` | `"consistent":true`: the journal alone rebuilds the plan and its orders |

Access tokens last 15 minutes, refresh tokens 7 days, registration and reset codes 5 minutes.

## 6. Troubleshooting

| Symptom | Cause and fix |
| --- | --- |
| `Could not resolve placeholder 'AUTH_DB_PASSWORD'` (or another variable) | `.env` missing or the service was started from another folder: start it from its own folder |
| `Schema-validation: missing table/column` | Database is older than the code: re-run the SQL script (step 2.2) |
| `password authentication failed for user "postgres"` | Wrong `*_DB_PASSWORD` in `.env` |
| `Unable to connect to Redis` | Redis not running: start it, check `redis-cli ping` |
| auth-service fails on the JWT key | Run `scripts/generate-jwt-keys.sh`; check `JWT_PRIVATE_KEY_PATH` |
| broker-service 401 `INVALID_TOKEN` for every call | auth-service not running (its keys cannot be fetched), or a token issued before a restart with new keys: log in again |
| broker-service fails on `CREDENTIALS_ENCRYPTION_KEY` | Missing, or not a base64 32-byte key: `openssl rand -base64 32` |
| Browser shows a CORS error | Frontend not on `http://localhost:3000`: set `CORS_ALLOWED_ORIGINS` in both `.env` files |
| `Port 8081 was already in use` | An old instance is still running: stop it (`netstat -ano \| findstr :8081`, then `taskkill /PID <pid> /F`) |
| `Could not find artifact com.algotrade:...` | Shared libraries not installed: run the build script (step 3) |
| SMTP login error at startup | Wrong Gmail app password, or use `EMAIL_PROVIDER=mock` locally |
| 429 `TOO_MANY_REQUESTS` while testing login | Too many wrong passwords. Wait 15 minutes, or clear all login locks (Git Bash): `redis-cli keys 'auth:rl:login:*' \| tr -d '\r' \| xargs -r redis-cli del`. Keys name accounts by a fingerprint, not the email |
| `Binding to target ...AlgoTradeSecurityProperties failed`, value `${CORS_ALLOWED_ORIGINS}` | `prod` profile without `CORS_ALLOWED_ORIGINS`: set it, or unset `SPRING_PROFILES_ACTIVE` locally |
