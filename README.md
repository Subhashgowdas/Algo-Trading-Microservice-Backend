# AlgoTrade backend

Spring Boot 4 / Java 25 microservices. This page takes a fresh checkout to a running system you can test by hand.

| Module | What it is | Port |
| --- | --- | --- |
| `auth-service` | Users, login, registration, access and refresh tokens; publishes its token keys | 8081 |
| `broker-service` | Broker accounts (Zerodha), encrypted broker credentials, orders and market data | 8082 |
| `order-service` | Trading settings (platform defaults and each trader's own rules), the discipline engine ("no plan, no order"), the order manager (broker-neutral order lifecycle, never-resend recovery, kill switches, a replayable journal) and the paper broker; live brokers come next | 8083 |
| `algotrade-security-starter` | Shared library: token checks, ProblemDetail errors, request ids, CORS | – |
| `algotrade-email-starter` | Shared library: email with provider failover (Gmail, Brevo, SES), templates, health (`algotrade.email.*`) | – |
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
```

**A change to a table** (a new column, a new table, a fix) is a new file in the same folder, never an edit to an
existing one: the next number, the date (dd-mm-yy) and what it does, with the same in its first line.

```
order-service/scripts/SQL scripts/04_19-12-26_add_product_to_orders.sql

-- 19/12/26 · order-service · add product (CNC/MIS) to broker_orders
ALTER TABLE broker_orders ADD COLUMN product VARCHAR(10);
```

Run it on your database the same way. The services do not change tables themselves: at startup JPA checks the
entities against the tables (`ddl-auto: validate`) and the service stops if a file was not run.

**2.3 Env files.** Copy each template and fill in the REQUIRED values. `.env` files are git-ignored; never commit them.

```bash
cp auth-service/.env.example auth-service/.env
cp broker-service/.env.example broker-service/.env
cp order-service/.env.example order-service/.env
openssl rand -base64 32        # paste into broker-service/.env as CREDENTIALS_ENCRYPTION_KEY
```

| Variable | Service | Required | Value for local use |
| --- | --- | --- | --- |
| `AUTH_DB_PASSWORD` | auth | yes | your PostgreSQL password |
| `JWT_PRIVATE_KEY_PATH` | auth | yes | `file:../.secrets/jwt/private_pkcs8.pem` (from step 2.1) |
| `EMAIL_PROVIDER` | auth | no (dev: `mock`, prod: `smtp`) | `mock`: codes are logged instead of emailed |
| `MAIL_USERNAME`, `MAIL_PASSWORD` | auth | only when `EMAIL_PROVIDER=smtp` | Gmail address + Gmail app password |
| `AUTH_COOKIE_SECURE` | auth | no (default `true`) | leave unset; `Secure` cookies also work on `http://localhost` |
| `BROKER_DB_PASSWORD` | broker | yes | your PostgreSQL password |
| `ORDER_DB_PASSWORD` | order | yes | your PostgreSQL password |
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

Result: `auth-service/target/auth-service-0.0.1-SNAPSHOT.jar`, `broker-service/target/broker-service-1.0.0-SNAPSHOT.jar`
and `order-service/target/order-service-1.0.0-SNAPSHOT.jar`.
After changing `common-cache-infrastructure` or `algotrade-security-starter`, rebuild them before the services.

## 4. Run

Start in this order, each in its own terminal and **from the service's own folder** (so its `.env` and key path resolve):

```bash
cd auth-service   && java -jar target/auth-service-0.0.1-SNAPSHOT.jar     # 1st: broker-service checks tokens against it
cd broker-service && java -jar target/broker-service-1.0.0-SNAPSHOT.jar
cd order-service  && java -jar target/order-service-1.0.0-SNAPSHOT.jar
cd ../Algo-Trading-Microservice-Frontend && pnpm dev                 # http://localhost:3000
```

From an IDE, run `AuthServiceApplication` / `BrokerServiceApplication` / `OrderServiceApplication` with the working directory set to the service folder.
Ready when each returns `{"status":"UP"}`: http://localhost:8081/actuator/health, :8082/actuator/health and :8083/actuator/health.
For load balancers and containers: `/actuator/health/liveness` (the process is alive) and `/actuator/health/readiness`
(also checks the database and Redis; DOWN means: send no traffic).

**Zerodha orders are not live yet.** order-service has the Zerodha (Kite Connect v3) adapter and Kite's order stream, tested
against a simulated Kite and broker-service (`ZerodhaContractTest`, `ZerodhaOrderFlowTest`, `KiteOrderStreamTest`). They are off
(`app.brokers.zerodha.enabled: false`); switched on, plans with `"brokerCode":"ZERODHA"` are placed at Zerodha.

- **Sessions:** order-service reads the day's Kite session from broker-service's internal API,
  `GET /internal/v1/broker-sessions/ZERODHA/users/{id}`, with the header `X-Internal-Key`. Set the same
  `INTERNAL_API_KEY` (at least 32 characters, `openssl rand -base64 32`) in `broker-service/.env` and `order-service/.env`.
  Without it the internal API answers 404, and order-service refuses to start with Zerodha enabled.
- **Order updates:** one Kite WebSocket per user while they have an order live at Zerodha, reopened after a drop
  (5 s, doubling to 60 s). The order book is read after every reconnect and every 30 s, so a missed message is
  caught. Run a single order-service instance: Kite allows 3 sockets per API key.
- **Discipline on live data:** a ZERODHA plan is judged on Kite's last traded price (`/quote/ltp`, kept 1 s:
  Kite allows one quote request a second) and the funds free at Zerodha (`/user/margins`, the segment's `net`, kept 2 s),
  never on the paper book or account. Capital, open positions and open risk count per broker; entries, losing streaks,
  cooldowns and re-entry waits count across brokers. `GET /api/trading/status?broker=ZERODHA` shows the limits on Zerodha's funds.
  `GET /api/trading/brokers` lists where plans can go: `PAPER`, then each live broker switched on here; the
  trading screen offers exactly these.
- **Orders:** CNC (delivery) only. MARKET and SL-M orders are sent with `market_protection`, which Kite requires for API orders.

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
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8083/api/settings/me?brokers=ZERODHA,FYERS"  # trading rules that apply to you
curl -s -X PUT -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -d '{"prices":[{"instrument":"NSE:INFY","price":1500}]}' localhost:8083/api/paper/prices   # set a simulated price
PLAN='{"instrument":"NSE:INFY","side":"LONG","entryType":"MARKET","stopPrice":1490,"targetPrice":1530,"reason":"breakout above range","clientKey":"ticket-0001"}'
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d "$PLAN" \
     localhost:8083/api/trading/plans/check        # every discipline check, and the quantity sized to your tightest limit
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d "$PLAN" \
     localhost:8083/api/trading/plans              # place it: fills on paper, then the stop and target wait (same clientKey again: the same plan, nothing placed)
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8083/api/trading/plans?view=OPEN"   # OPEN, TODAY or RECENT
curl -s -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/status              # limits left today, why trading is stopped
curl -s -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/plans/<id>/events   # the plan's journal
curl -s -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/plans/<id>/journal-check  # rebuild the plan from its journal and compare
curl -s -X POST -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/plans/<id>/exit   # close at the last price (cancel: /cancel)
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"reason":"three losses"}' \
     localhost:8083/api/trading/kill-switch        # your kill switch: no new entries, waiting entries cancelled
curl -s -X DELETE -H "Authorization: Bearer $TOKEN" localhost:8083/api/trading/kill-switch  # release (from tomorrow with pre-commitment on)
curl -s -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' -d '{"reason":"exchange glitch"}' \
     localhost:8083/api/admin/trading/kill-switch  # admin: stop entries for everyone (DELETE releases at once)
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
| Email already registered | 409, `"code":"EMAIL_ALREADY_REGISTERED"` |
| Too many requests | 429, `"code":"TOO_MANY_REQUESTS"`, `Retry-After` header |
| Any error | `application/problem+json` with `code`, `detail`, `requestId`; the same id is in the `X-Request-Id` header and in the service log line, e.g. `[8e484734-...]` |
| No broker connected yet | `GET /api/v1/broker/accounts` → `[]` (the frontend shows the connect form) |
| Broker login callback with a missing, reused or foreign `state` | 400, `"code":"BROKER_LOGIN_STATE_INVALID"` (start the broker login again) |
| Trade plan that breaks a rule | 200 with `"status":"REJECTED"` and the failed checks; the rejected plan stays in the journal |
| Plan with no simulated price yet | the `PRICE_AVAILABLE` check fails (set one with `PUT /api/paper/prices`) |
| Plan for a live broker that is not switched on (e.g. `"brokerCode":"FYERS"`) | 400, `"code":"BROKER_NOT_AVAILABLE"` |
| ZERODHA plan without today's Zerodha login | 409, `"code":"BROKER_LOGIN_REQUIRED"`; nothing decided or placed |
| ZERODHA plan while Kite or broker-service does not answer | 503, `"code":"BROKER_DATA_UNAVAILABLE"`; nothing decided or placed |
| ZERODHA plan for a symbol Kite does not know | the `PRICE_AVAILABLE` check fails |
| Price gaps through a stop | the stop fills at the new price, not the stop price: the loss is larger, as it is in the market |
| Reset the paper account with plans open | 409, `"code":"POSITIONS_OPEN"` |
| Same `clientKey` sent twice (double click, retry) | the first plan again; nothing placed twice. A key must be 8-64 of `A-Z a-z 0-9 _ -`, else 400 |
| Order call right after order-service starts | 503, `"code":"STARTING"` while it settles orders left from before the restart (a few seconds) |
| Broker does not answer a send | the order is `UNKNOWN` ("Checking with broker"), never sent again; it is looked up by its tag at 2, 5, 15 and 30 s. Not found: `REJECTED`, and the plan `FAILED` (an entry) or the order placed again (a stop, target or exit) |
| Kill switch on | new plans fail the `KILL_SWITCH` check; exits still work, open positions keep their stops |
| Trader releases the kill switch with pre-commitment on | it stays on until midnight IST (`releaseAt`); an admin's release is immediate |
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
