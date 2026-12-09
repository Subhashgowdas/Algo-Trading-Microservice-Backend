# AlgoTrade backend

Spring Boot 4 / Java 25 microservices. This page takes a fresh checkout to a running system you can test by hand.

| Module | What it is | Port |
| --- | --- | --- |
| `auth-service` | Users, login, registration, access and refresh tokens; publishes its token keys | 8081 |
| `broker-service` | Broker accounts (Zerodha), encrypted broker credentials, orders and market data | 8082 |
| `algotrade-security-starter` | Shared library: token checks, ProblemDetail errors, request ids, CORS | – |
| `common-cache-infrastructure` | Shared library: Redis cache, email interface | – |
| Frontend (`../Algo-Trading-Microservice-Frontend/auth-frontend`) | React (Vite) app | 3000 |

## 1. Prerequisites

| Tool | Version | Check |
| --- | --- | --- |
| JDK | 25 | `java -version` |
| PostgreSQL (with `psql`) | 17 or newer (local: 18) | `psql --version` |
| Redis | any recent, on `localhost:6379` | `redis-cli ping` → `PONG` |
| Node.js + npm | 22+ | `node -v` |
| Git Bash (Windows) | for the `.sh` scripts and `openssl` | `openssl version` |

Maven is not needed: each project has the Maven wrapper (`mvnw` / `mvnw.cmd`).

## 2. One-time setup

Run these from the `Algo-Trading-Microservice-Backend` folder (Git Bash).

**2.1 Token signing key** (auth-service signs access tokens with it). Writes `.secrets/jwt/` (git-ignored):

```bash
scripts/generate-jwt-keys.sh
```

**2.2 Databases.** Each script drops and recreates its database. All data in it is lost.

```bash
psql -h localhost -U postgres -f "auth-service/scripts/SQL scripts/auth_service_db.sql"
psql -h localhost -U postgres -f "broker-service/scripts/SQL scripts/broker_service_db.sql"
```

Re-run a script whenever its schema changes (the services start with `ddl-auto: validate` and stop
on a mismatch). Latest change: `refresh_tokens` got `session_id`, `session_started_at`,
`user_agent`, `ip_address` and `revoked_reason` (auth-service sessions API).

The services check the schema at startup (`ddl-auto: validate`). After an entity change, re-run the script.

**2.3 Env files.** Copy each template and fill in the REQUIRED values. `.env` files are git-ignored; never commit them.

```bash
cp auth-service/.env.example auth-service/.env
cp broker-service/.env.example broker-service/.env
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
| `CREDENTIALS_ENCRYPTION_KEY` | broker | yes | `openssl rand -base64 32`; never change it once credentials are saved |
| `AUTH_DB_URL`, `BROKER_DB_URL`, `*_DB_USERNAME` | both | no | defaults: `localhost:5432`, user `postgres` |
| `REDIS_HOST`, `REDIS_PORT` | both | no | defaults: `localhost`, `6379` |
| `CORS_ALLOWED_ORIGINS` | both | prod only | dev default `http://localhost:3000`; prod: e.g. `https://app.example.com` |
| `AUTH_JWKS_URI` | broker | no | default `http://localhost:8081/.well-known/jwks.json` |
| `FRONTEND_BASE_URL` | broker | prod only | dev default `http://localhost:3000` (Zerodha login returns to `<this>/ZERODHA/callback`) |
| `JWT_PREVIOUS_PUBLIC_KEY_PATHS` | auth | only while rotating keys | printed by `scripts/generate-jwt-keys.sh --rotate` |

| `SPRING_PROFILES_ACTIVE` | both | deployments only | leave unset locally (= `dev`); `prod` in every deployment |

A real environment variable overrides the same name in `.env`. Each service reads `.env` from the folder it is started in.

**Profiles.** With no `SPRING_PROFILES_ACTIVE`, both services run the `dev` profile (`application-dev.yml`): mock email,
localhost CORS and frontend URL, every SQL statement in the log. A deployment sets
`SPRING_PROFILES_ACTIVE=prod`, which leaves only the strict settings of `application.yml`; the service then refuses to start
until `CORS_ALLOWED_ORIGINS` (both) and `FRONTEND_BASE_URL` (broker) are set.

**2.4 Frontend packages:**

```bash
cd ../Algo-Trading-Microservice-Frontend/auth-frontend && npm install
```

## 3. Build

Builds the shared libraries first (installed into `~/.m2`), then both services, with all tests:

```powershell
.\scripts\build-all.ps1              # PowerShell; add -SkipTests for a quick rebuild
```
```bash
scripts/build-all.sh                 # Git Bash;   add --skip-tests for a quick rebuild
```

Result: `auth-service/target/auth-service-0.0.1-SNAPSHOT.jar` and `broker-service/target/broker-service-1.0.0-SNAPSHOT.jar`.
After changing `common-cache-infrastructure` or `algotrade-security-starter`, rebuild them before the services.

## 4. Run

Start in this order, each in its own terminal and **from the service's own folder** (so its `.env` and key path resolve):

```bash
cd auth-service   && java -jar target/auth-service-0.0.1-SNAPSHOT.jar     # 1st: broker-service checks tokens against it
cd broker-service && java -jar target/broker-service-1.0.0-SNAPSHOT.jar
cd ../Algo-Trading-Microservice-Frontend/auth-frontend && npm run dev   # http://localhost:3000
```

From an IDE, run `AuthServiceApplication` / `BrokerServiceApplication` with the working directory set to the service folder.
Ready when both return `{"status":"UP"}`: http://localhost:8081/actuator/health and http://localhost:8082/actuator/health.
For load balancers and containers: `/actuator/health/liveness` (the process is alive) and `/actuator/health/readiness`
(also checks the database and Redis; DOWN means: send no traffic).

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
curl -s -H 'Content-Type: application/json' \
     -d '{"email":"me@example.com","otp":"<code>","password":"<password>"}' \
     localhost:8081/api/auth/register/complete

TOKEN=$(curl -s -c cookies.txt -H 'Content-Type: application/json' \
     -d '{"email":"me@example.com","password":"<password>"}' localhost:8081/api/auth/login \
     | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')

curl -s -H "Authorization: Bearer $TOKEN" localhost:8081/api/users/me
curl -s -H "Authorization: Bearer $TOKEN" localhost:8082/api/v1/brokers
curl -s -H "Authorization: Bearer $TOKEN" localhost:8082/api/v1/broker/accounts
curl -s -H "Authorization: Bearer $TOKEN" localhost:8081/api/auth/sessions             # signed-in browsers
curl -s -X DELETE -H "Authorization: Bearer $TOKEN" localhost:8081/api/auth/sessions/<sessionId>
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
