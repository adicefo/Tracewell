# Tracewell

[![CI](https://github.com/adicefo/Tracewell/actions/workflows/ci.yml/badge.svg)](https://github.com/adicefo/Tracewell/actions/workflows/ci.yml)
![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)

Lightweight, self-hosted log collection and monitoring for your apps, inspired by Azure Application Insights.

Create a project, get an API key, point your app at Tracewell (over plain HTTP or with the Logback appender), then search and filter your logs in a web UI.

> **Status: early development (Phase 4 done).** Accounts, login, projects, API keys, log ingestion and log queries work over the API. The Logback appender and the web UI are next. See [Roadmap](#roadmap).

---

## Contents

- [Features](#features)
- [Architecture](#architecture)
- [Tech stack](#tech-stack)
- [Getting started](#getting-started)
- [Configuration](#configuration)
- [Using the API](#using-the-api)
- [Sending logs](#sending-logs)
- [Querying logs](#querying-logs)
- [Project structure](#project-structure)
- [Development](#development)
- [Design decisions and trade-offs](#design-decisions-and-trade-offs)
- [Privacy and security](#privacy-and-security)
- [Roadmap](#roadmap)
- [Future work](#future-work)
- [License](#license)

## Features

MVP (`v0.1.0`):

- **Projects and API keys.** Each project gets its own keys. A key is shown once and stored only as a hash.
- **Batch ingestion over HTTP.** `POST /api/ingest` takes a JSON batch and returns `202 Accepted` right away.
- **Logback appender.** A small Java library (no Spring dependency) that batches log events in the background and never blocks or crashes your app.
- **Log explorer.** Filter by time range, level, service, full-text search and one custom property (`key=value`), with keyset pagination.
- **Email/password login** with short-lived JWTs.

After the MVP:

- **Error grouping** (`v0.2.0`). Similar exceptions are grouped by a fingerprint, with a group list and drill-down.
- **Live tail** (`v0.3.0`). Watch logs arrive in real time (Server-Sent Events), with pause/resume and a level filter.

## Architecture

```mermaid
flowchart LR
    subgraph Clients
        A[Your app<br/>+ Logback appender]
        B[Any HTTP client<br/>curl, scripts]
    end

    subgraph Backend[Spring Boot backend]
        I[POST /api/ingest<br/>API key auth, validation, rate limit]
        Q[(Bounded in-memory queue)]
        W[Batch writer]
        R[Query API<br/>GET /api/projects/id/logs]
        AU[Auth, projects, keys<br/>JWT]
    end

    DB[(PostgreSQL)]
    UI[Angular web UI]

    A -- X-API-Key --> I
    B -- X-API-Key --> I
    I -- 202 Accepted --> Q
    Q --> W
    W -- batched INSERT --> DB
    UI -- Bearer JWT --> R
    UI -- Bearer JWT --> AU
    R --> DB
    AU --> DB
```

**Ingestion.** A client sends a batch with an `X-API-Key` header. The backend looks the key up by its prefix, compares the SHA-256 hash, validates the payload and checks a per-key rate limit. Valid entries go onto a bounded in-memory queue, and the request returns `202 Accepted` without waiting for the database. A background writer flushes the queue to PostgreSQL every *N* entries or *T* milliseconds. If the queue is full, the API returns `429 Too Many Requests` with `Retry-After` rather than blocking.

**Querying.** The web UI calls `GET /api/projects/{id}/logs` with filters. Results come back newest first and use keyset (cursor) pagination, so deep pages stay fast and no rows are duplicated or skipped while new logs arrive.

**Isolation.** Every query on logs, keys and error groups is scoped to a project, and the backend checks that the project belongs to the signed-in user.

## Tech stack

| Area | Choice |
|---|---|
| Backend | Java 21 (LTS), Spring Boot 4.2, Maven (multi-module, wrapper included) |
| Database | PostgreSQL 18, Flyway migrations, Spring Data JPA and JdbcTemplate |
| Frontend | Angular 22 (standalone components, signals), Angular Material |
| Auth | Spring Security, stateless JWT (web UI), API key header (ingestion) |
| Rate limiting | Bucket4j, in memory, per API key |
| Tests | JUnit 5, Testcontainers (real PostgreSQL), Vitest (Angular) |
| Infra | Docker Compose (local), GitHub Actions (CI) |

## Getting started

### Prerequisites

- **JDK 21** or newer (the build targets Java 21)
- **Node.js 24** (see `frontend/.nvmrc`; Angular 22 needs Node `^22.22.3` or `^24.15`)
- **Docker** with Docker Compose (for PostgreSQL, and for Testcontainers in the tests)

Maven is not required. Use the included wrapper (`./mvnw`, or `mvnw.cmd` on Windows).

### Run it locally

```bash
# 1. Configure: copy the template and set your own passwords
cp .env.example .env

# 2. Start PostgreSQL
docker compose up -d db

# 3. Start the backend on http://localhost:8080
./mvnw -pl backend spring-boot:run

# 4. In another terminal, start the web UI on http://localhost:4200
cd frontend
npm ci
npm start
```

The Angular dev server proxies `/api/*` to the backend (`frontend/proxy.conf.json`), so the browser talks to one origin.

**No Docker Compose?** `./mvnw -pl backend spring-boot:test-run` starts the backend against a throwaway PostgreSQL container from Testcontainers (Docker is still needed).

## Configuration

Settings come from environment variables. Both Docker Compose and the backend also read the repo-root `.env` file if it exists, so one file configures the whole local stack, and real environment variables take precedence over it. Without either, the local-development defaults in `backend/src/main/resources/application.yml` apply. App-specific settings live under the `tracewell.*` prefix. The full list is in [`.env.example`](.env.example).

> If you change `POSTGRES_PASSWORD` after the database container was first created, Postgres keeps the old password (it is only applied on first start). Either run `ALTER USER` inside the container or recreate the volume with `docker compose down -v` (this deletes local data).

| Variable | Default | Purpose |
|---|---|---|
| `TRACEWELL_DB_URL` | `jdbc:postgresql://localhost:15432/tracewell` | JDBC URL of the database |
| `TRACEWELL_DB_USERNAME` | `tracewell` | Database user |
| `TRACEWELL_DB_PASSWORD` | `tracewell` | Database password (**change outside local dev**) |
| `TRACEWELL_PORT` | `8080` | Backend HTTP port |
| `TRACEWELL_JWT_SECRET` | *(empty)* | Base64 key for signing login tokens, at least 32 bytes decoded (`openssl rand -base64 48`). **Set it outside local dev:** when empty, a random key is generated on each start, so every login ends when the server restarts. |
| `TRACEWELL_JWT_TTL` | `1h` | How long a login token stays valid (`15m`, `1h`, ...). There are no refresh tokens; the UI logs in again. |
| `TRACEWELL_CORS_ALLOWED_ORIGINS` | *(empty)* | Comma-separated browser origins allowed to call the API from another origin. Empty means same-origin only, which is all local dev needs. `*` is rejected at startup. |
| `TRACEWELL_INGEST_MAX_BODY_SIZE` | `1MB` | Larger ingestion requests get `413` |
| `TRACEWELL_INGEST_MAX_BATCH_SIZE` | `500` | Most entries per ingestion request |
| `TRACEWELL_INGEST_MAX_MESSAGE_LENGTH` | `32768` | Messages are cut to this many characters |
| `TRACEWELL_INGEST_MAX_STACK_TRACE_LENGTH` | `65536` | Stack traces are cut to this many characters |
| `TRACEWELL_INGEST_MAX_PROPERTIES` | `20` | Most custom properties per entry |
| `TRACEWELL_INGEST_QUEUE_CAPACITY` | `10000` | Entries accepted but not yet written. When full, ingestion returns `429`. Must be at least the max batch size. |
| `TRACEWELL_INGEST_FLUSH_SIZE` | `500` | The background writer inserts once this many entries are waiting... |
| `TRACEWELL_INGEST_FLUSH_INTERVAL` | `1s` | ...or this long after the oldest one arrived |
| `TRACEWELL_INGEST_RATE_LIMIT_CAPACITY` | `100` | Requests per API key allowed in a burst |
| `TRACEWELL_INGEST_RATE_LIMIT_REFILL_TOKENS` / `..._REFILL_PERIOD` | `20` / `1s` | Sustained rate per API key: this many requests per period |
| `POSTGRES_DB` / `POSTGRES_USER` / `POSTGRES_PASSWORD` / `POSTGRES_PORT` | `tracewell` / `tracewell` / `tracewell` / `15432` | Used by `docker-compose.yml` only |

More settings (retention) will be added and documented here in later phases.

## Using the API

All endpoints live under `/api` and speak JSON. Errors are [RFC 7807](https://www.rfc-editor.org/rfc/rfc7807) problem details (`application/problem+json`); validation errors add an `errors` object with one message per field. Timestamps are ISO-8601 UTC.

```bash
API=http://localhost:8080/api

# Create an account (emails are case-insensitive; passwords need 8 to 72 bytes)
curl -X POST $API/auth/register -H "Content-Type: application/json" \
  -d '{"email": "me@example.com", "password": "a long password"}'

# Log in: returns {"accessToken": "...", "tokenType": "Bearer", "expiresAt": "..."}
TOKEN=$(curl -s -X POST $API/auth/login -H "Content-Type: application/json" \
  -d '{"email": "me@example.com", "password": "a long password"}' | jq -r .accessToken)

# Create a project, then an API key for it
curl -X POST $API/projects -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"name": "checkout-service"}'
curl -X POST $API/projects/<projectId>/keys -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"name": "production"}'
```

The key-creation response is the **only** time the full key (`tw_...`) is returned. Store it somewhere safe; afterwards the API shows only its prefix.

| Method and path | Auth | Purpose |
|---|---|---|
| `POST /api/auth/register` | none | Create an account (`201`, `409` if the email is taken) |
| `POST /api/auth/login` | none | Get a JWT (`401` for a wrong email or password, same message for both) |
| `GET /api/projects` | JWT | Your projects, oldest first |
| `POST /api/projects` | JWT | Create a project (`201` with `Location`) |
| `GET /api/projects/{id}` | JWT | One project |
| `DELETE /api/projects/{id}` | JWT | Delete a project with all its keys and logs (`204`) |
| `GET /api/projects/{id}/keys` | JWT | The project's keys (prefix, created, last used, revoked; never the key) |
| `POST /api/projects/{id}/keys` | JWT | Create a key, returned once in full (`201`) |
| `DELETE /api/projects/{id}/keys/{keyId}` | JWT | Revoke a key (`204`; revoking twice is fine) |
| `POST /api/ingest` | `X-API-Key` | Send a batch of log entries (`202`; see [Sending logs](#sending-logs)) |
| `GET /api/projects/{id}/logs` | JWT | Search and filter the project's logs (see [Querying logs](#querying-logs)) |

A project that belongs to someone else answers `404`, exactly like one that doesn't exist.

## Sending logs

**HTTP.** Send a batch of entries with the project's API key in the `X-API-Key` header:

```bash
curl -X POST http://localhost:8080/api/ingest \
  -H "X-API-Key: $TRACEWELL_API_KEY" \
  -H "Content-Type: application/json" \
  -d '{
        "entries": [
          {
            "timestamp": "2026-01-01T12:00:00Z",
            "level": "ERROR",
            "service": "checkout",
            "logger": "com.example.CheckoutService",
            "message": "Payment failed",
            "exceptionClass": "java.lang.IllegalStateException",
            "stackTrace": "...",
            "properties": { "orderId": "1234" }
          }
        ]
      }'
# 202 {"accepted": 1}
```

| Field | Required | Notes |
|---|---|---|
| `level` | yes | `TRACE`, `DEBUG`, `INFO`, `WARN`, `ERROR` or `FATAL` (any case) |
| `message` | yes | Cut to 32,768 characters |
| `timestamp` | no | ISO-8601 event time; the server's receive time when missing |
| `service`, `logger`, `exceptionClass` | no | Up to 200, 500 and 500 characters |
| `stackTrace` | no | Cut to 65,536 characters |
| `properties` | no | Up to 20 string key/value pairs (keys up to 100 characters, values up to 1,024) |

The key decides the project; there is no project field. A batch is accepted or rejected as a whole:

| Status | Meaning |
|---|---|
| `202` | Queued. The entries are written within about a second (`flush-interval`). |
| `400` | Invalid JSON or entry, or more than 500 entries. `errors` names each bad field, e.g. `entries[3].level`. |
| `401` | Missing, unknown or revoked API key. A login token (JWT) does not work here. |
| `413` | Body over 1 MB. Send smaller batches. |
| `429` | Rate limit for this key reached, or the server's queue is full. Wait `Retry-After` seconds and resend the same batch. |

**Logback appender.** Add `tracewell-logback-appender` to your app and register the appender in `logback.xml` with your endpoint and API key. The `demo-app` module will show a complete working setup.

## Querying logs

`GET /api/projects/{id}/logs` returns the project's entries, newest first. It uses the login token, not the API key:

```bash
# Errors of one service that mention a payment, for one order
curl -G http://localhost:8080/api/projects/<projectId>/logs \
  -H "Authorization: Bearer $TOKEN" \
  -d level=ERROR,FATAL \
  -d service=checkout \
  -d from=2026-01-01T00:00:00Z \
  --data-urlencode 'q=payment failed' \
  --data-urlencode 'prop=orderId=1234'
```

```json
{
  "items": [
    {
      "id": 1,
      "timestamp": "2026-01-01T12:00:00Z",
      "receivedAt": "2026-01-01T12:00:00.412Z",
      "level": "ERROR",
      "service": "checkout",
      "logger": "com.example.CheckoutService",
      "message": "Payment failed",
      "exceptionClass": "java.lang.IllegalStateException",
      "stackTrace": "...",
      "properties": { "orderId": "1234" }
    }
  ],
  "nextCursor": null
}
```

All parameters are optional, and an entry must match every filter you set:

| Parameter | Notes |
|---|---|
| `from`, `to` | ISO-8601 event time. `from` is inclusive, `to` is exclusive. |
| `level` | One or more levels, any case: `level=ERROR,FATAL` |
| `service` | Exact match |
| `q` | Searches the message for whole words, any case. All words must appear; `"payment failed"` matches a phrase and `-timeout` excludes a word. |
| `prop` | One custom property as `key=value`, exact match |
| `limit` | Page size, 1 to 200 (default 50) |
| `cursor` | The previous page's `nextCursor`. Keep the other parameters the same. |

To load more, repeat the request with `cursor` until `nextCursor` is `null`. An invalid parameter returns `400` with an `errors` object naming it.

## Project structure

```
backend/               Spring Boot app: API, ingestion, query (package io.github.adicefo.tracewell)
sdk/logback-appender/  Logback appender library (no Spring dependency)
demo-app/              Demo Spring Boot app that sends logs through the appender
frontend/              Angular web UI
docs/                  Architecture notes, screenshots, demo GIF
docker-compose.yml     Local PostgreSQL
pom.xml                Maven parent (modules: backend, sdk/logback-appender, demo-app)
```

The backend is organized by feature rather than by layer: `auth`, `project`, `apikey`, `ingest`, `query`, `errorgroup`, `livetail`, `common`.

## Development

```bash
./mvnw verify                         # build + all backend and SDK tests (needs Docker)
./mvnw -pl backend spring-boot:run       # run the backend
cd frontend && npm test               # frontend unit tests (Vitest, single run)
cd frontend && npm run build          # production build of the UI
```

Tests run against a real PostgreSQL in Testcontainers. The database is never mocked.

CI (GitHub Actions) runs `./mvnw verify` and the frontend build and tests on every push to `main` and on every pull request.

## Design decisions and trade-offs

- **In-memory queue between the API and the database.** Ingestion stays fast and the request thread never waits on PostgreSQL. **Trade-off:** entries still in the queue are lost if the server crashes. The upgrade path is a durable buffer such as Redis Streams or Kafka. For a lightweight self-hosted tool, one service and one database matter more.
- **Write failures.** A batch the database refuses because of bad data is retried row by row, so one bad entry doesn't drop the others. A batch that fails because the database is down is dropped and logged (without the log content), like a crash. Nothing is logged that could contain user data.
- **Backpressure instead of blocking.** A full queue returns `429` with `Retry-After`, so clients (including the appender) can back off and slow traffic can't take the server down.
- **One PostgreSQL database for everything.** Full-text search uses a GIN index on `to_tsvector('simple', message)`, and custom properties are `jsonb` with a `jsonb_path_ops` GIN index. No separate search engine to run. **Trade-off:** search matches whole words, so `timeout` does not find `TimeoutException`.
- **Keyset pagination.** An `(project_id, timestamp DESC, id DESC)` index serves both the default view and the "load more" cursor. Offset pagination slows down on large tables and skips or repeats rows while new logs arrive. The cursor is only a position (timestamp and id); every page checks project ownership again, so a cursor grants no access.
- **Log pages include stack traces.** The UI can show an entry's details without a second request. **Trade-off:** a page of very large entries is a large response; a smaller `limit` helps.
- **API keys stored as a hash plus a prefix.** The short prefix allows a fast lookup, and the SHA-256 hash means a database leak doesn't expose usable keys. A fast hash is fine here (unlike for passwords) because a key is 32 random bytes: there is nothing to guess.
- **Stateless JWT login, signed with HS256.** The backend both issues and checks the tokens, so one shared secret is enough; RSA key pairs only pay off when other services must verify tokens. Tokens are short-lived and there is no refresh token or server-side session. **Trade-off:** a token can't be revoked before it expires, so a short TTL keeps that window small.
- **Someone else's project returns 404, not 403.** The API never confirms that a project id exists unless it is yours.

## Privacy and security

> **Logs often contain personal data** (emails, IP addresses, user IDs, tokens accidentally logged). Redact or mask sensitive fields **before** sending them to Tracewell, and make sure your use complies with applicable data protection rules (for example GDPR).

- Never commit real secrets. Copy `.env.example` to `.env` (git-ignored) and set strong values outside local development.
- API keys are shown once at creation, stored hashed, and can be revoked; a revoked key is refused on its next request.
- Each API key can write only to its own project, and is rate-limited separately.
- Passwords are hashed with BCrypt. Failed logins give the same answer, and take about the same time, whether or not the email has an account.
- Set `TRACEWELL_JWT_SECRET` in every real deployment and keep it secret: anyone who has it can sign valid login tokens.
- CORS is off unless you list origins in `TRACEWELL_CORS_ALLOWED_ORIGINS`; wildcards are refused.
- Log content is treated as untrusted and is never rendered as HTML in the UI.

## Roadmap

- [x] **Phase 0: Setup.** Maven multi-module skeleton, Angular app, Docker Compose, CI
- [x] **Phase 1: Data layer.** Flyway migrations and indexes, repository tests
- [x] **Phase 2: Auth, projects, API keys.** Register/login (JWT), owner-scoped projects, hashed API keys with revocation
- [x] **Phase 3: Ingestion API.** Validation, limits, rate limiting, queue, batch writer
- [x] **Phase 4: Query API.** Filters, text search, property filter, keyset pagination
- [ ] **Phase 5: Logback appender and demo app**
- [ ] **Phase 6: Angular UI.** Login, projects and keys, log explorer
- [ ] **Phase 9: Hardening and ship.** Retention job, deployment, screenshots → **`v0.1.0`**
- [ ] **Phase 7: Error grouping** → `v0.2.0`
- [ ] **Phase 8: Live tail** → `v0.3.0`

## Future work

Deliberately out of scope for now: distributed tracing, metrics, alerting, dashboards, teams/organizations, roles beyond project owner, OpenTelemetry/OTLP ingestion, table partitioning, and a durable message broker (Kafka, Redis Streams) in front of the database.

## License

[MIT](LICENSE) © 2026 Adi Ćefo
