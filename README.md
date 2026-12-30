# Tracewell

[![CI](https://github.com/adicefo/Tracewell/actions/workflows/ci.yml/badge.svg)](https://github.com/adicefo/Tracewell/actions/workflows/ci.yml)
![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)

Lightweight, self-hosted log collection and monitoring for your apps, inspired by Azure Application Insights.

Create a project, get an API key, point your app at Tracewell (over plain HTTP or with the Logback appender), then search and filter your logs in a web UI.

> **Status: `v0.2.0`.** Accounts, projects, API keys, ingestion over HTTP or the Logback appender, the log explorer, log retention and error grouping all work. Live tail (`v0.3.0`) is next. See [Roadmap](#roadmap).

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
- [Error groups](#error-groups)
- [Live tail](#live-tail)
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

- **Error grouping** (`v0.2.0`). ERROR and FATAL entries are grouped by a fingerprint of the exception and where it was thrown (or of the message when there is no exception). The **Errors** tab lists the groups with their counts and when they were first and last seen, and opens each group's occurrences.
- **Live tail** (`v0.3.0`). The **Live tail** tab shows a project's new entries a moment after they are stored (Server-Sent Events), with pause/resume and a level filter.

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
        R[Query API<br/>logs and error groups]
        AU[Auth, projects, keys<br/>JWT]
        RT[Retention job<br/>hourly]
        LT[Live tail<br/>SSE streams]
    end

    DB[(PostgreSQL)]
    UI[Angular web UI]

    A -- X-API-Key --> I
    B -- X-API-Key --> I
    I -- 202 Accepted --> Q
    Q --> W
    W -- batched INSERT<br/>+ error group upsert --> DB
    W -- after commit --> LT
    LT -- text/event-stream --> UI
    UI -- Bearer JWT --> R
    UI -- Bearer JWT --> AU
    R --> DB
    AU --> DB
    RT -- batched DELETE --> DB
```

**Ingestion.** A client sends a batch with an `X-API-Key` header. The backend looks the key up by its prefix, compares the SHA-256 hash, validates the payload and checks a per-key rate limit. Valid entries go onto a bounded in-memory queue, and the request returns `202 Accepted` without waiting for the database. A background writer flushes the queue to PostgreSQL every *N* entries or *T* milliseconds. If the queue is full, the API returns `429 Too Many Requests` with `Retry-After` rather than blocking.

**Error grouping.** While validating a batch, the backend computes a fingerprint for every ERROR and FATAL entry (see [Error groups](#error-groups)). The batch writer stores it with the entry and, in the same transaction, creates or updates one `error_groups` row per fingerprint and project: occurrence count, first seen, last seen. Counts therefore never include entries that were not written.

**Querying.** The web UI calls `GET /api/projects/{id}/logs` with filters. Results come back newest first and use keyset (cursor) pagination, so deep pages stay fast and no rows are duplicated or skipped while new logs arrive.

**Live tail.** After each batch is committed, the writer hands its entries to the live tail, which copies each one into the buffer of every open stream for that project (and level filter). Each stream has its own small buffer and its own virtual thread that writes to the browser, so a slow or stalled browser can never hold up the writer: when its buffer is full, entries are skipped for that stream and the browser is told how many. Since entries are published only after the commit, the stream shows exactly what the explorer can find.

**Retention.** Once an hour a background job deletes entries received more than `TRACEWELL_RETENTION_DAYS` days ago (30 by default), in small batches so it never competes with ingestion for long. Then it removes the error groups that have no entries left.

**Isolation.** Every query on logs, keys and error groups, and every live tail stream, is scoped to a project, and the backend checks that the project belongs to the signed-in user.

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
./mvnw -pl backend -am spring-boot:run

# 4. In another terminal, start the web UI on http://localhost:4200
cd frontend
npm ci
npm start
```

The Angular dev server proxies `/api/*` to the backend (`frontend/proxy.conf.json`), so the browser talks to one origin.

`-am` builds the modules the backend depends on (the Logback appender, used by one of its tests) in the same run, so nothing has to be installed into `~/.m2` first.

**No Docker Compose?** `./mvnw -pl backend -am spring-boot:test-run` starts the backend against a throwaway PostgreSQL container from Testcontainers (Docker is still needed).

**Node older than 24.15?** Run the frontend commands through a temporary Node 24 instead of upgrading: `npx -y -p node@24 npm start` (same for `npm test` and `npm run build`).

### Using the web UI

1. Open http://localhost:4200 and create an account (you are logged in right away).
2. Create a project. You land on its **API keys** tab: create a key and copy it. It is shown only once, together with a ready-to-run `curl` command that sends a test log.
3. Send logs: run that `curl`, or start the demo app with the key: `TRACEWELL_API_KEY=tw_... ./mvnw -pl demo-app -am spring-boot:run` in bash, or `$env:TRACEWELL_API_KEY="tw_..."; .\mvnw.cmd -pl demo-app -am spring-boot:run` in PowerShell. You can also put `TRACEWELL_API_KEY=tw_...` in `.env` once.
4. Open the **Logs** tab. Pick a time range (presets apply at once), toggle levels, search messages, filter by service or by one property (`key=value`), then click **Search**. Click a row to see the full entry (stack trace, properties). In the detail panel, the filter icons next to the service and each property narrow the search to that value. **Load more** fetches older entries.
5. Open the **Errors** tab to see the ERROR and FATAL entries grouped, most recently seen first. Click a group to see its occurrences, newest first, and click one for its stack trace. In this view, the filter icons in the detail panel open the log explorer with that filter over all time, for example everything logged for the same `orderId`.
6. Open the **Live tail** tab to watch new entries arrive, newest first (the last 500 stay on screen). Toggle levels to see only some of them. **Pause** keeps the connection open and holds new entries back until **Resume**; **Clear** empties the list. Click a row for the details. If the connection drops, the page reconnects on its own; entries written in the meantime are not replayed there, but the **Logs** tab has them.

The filters are kept in the URL (for example `/projects/<id>/logs?range=1h&level=ERROR&q=timeout`), so reloading, the back button and shared links show the same view. Logins last as long as the token (`TRACEWELL_JWT_TTL`, 1 hour by default); after that the UI asks you to log in again and returns you to the page you were on.

## Configuration

Settings come from environment variables. Docker Compose, the backend and the demo app also read the repo-root `.env` file if it exists, so one file configures the whole local stack, and real environment variables take precedence over it. Without either, the local-development defaults in `backend/src/main/resources/application.yml` apply. App-specific settings live under the `tracewell.*` prefix. The full list is in [`.env.example`](.env.example).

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
| `TRACEWELL_RETENTION_DAYS` | `30` | Log entries received more than this many days ago are deleted. `0` keeps everything. |
| `TRACEWELL_RETENTION_INTERVAL` | `1h` | How often the retention job runs (the first run is one minute after startup) |
| `TRACEWELL_RETENTION_BATCH_SIZE` | `10000` | Rows the retention job deletes per statement |
| `TRACEWELL_LIVETAIL_BUFFER_SIZE` | `500` | Entries waiting to be sent to one live tail stream. When a browser falls behind, further entries are skipped for it (and counted) instead of slowing down ingestion. |
| `TRACEWELL_LIVETAIL_HEARTBEAT` | `15s` | A keepalive is sent after this long without entries, so proxies keep the stream open and closed connections are noticed |
| `TRACEWELL_LIVETAIL_MAX_STREAMS_PER_USER` / `..._MAX_STREAMS` | `5` / `100` | Open live tail streams per user (browser tabs) and in total; more get `429` |
| `TRACEWELL_URL` / `TRACEWELL_API_KEY` / `TRACEWELL_DEMO_INTERVAL` | `http://localhost:8080` / *(empty)* / `2s` | Demo app only: where to send logs, the project's API key, how often an order is simulated |
| `POSTGRES_DB` / `POSTGRES_USER` / `POSTGRES_PASSWORD` / `POSTGRES_PORT` | `tracewell` / `tracewell` / `tracewell` / `15432` | Used by `docker-compose.yml` only |

Error grouping needs no settings. The live tail page in the UI keeps the newest 500 entries on screen (`MAX_ROWS` in `live-tail-page.ts`).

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
| `GET /api/projects/{id}/error-groups` | JWT | The project's error groups, most recently seen first (see [Error groups](#error-groups)) |
| `GET /api/projects/{id}/error-groups/{groupId}/logs` | JWT | One group and its entries, newest first |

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

### Logback appender

`tracewell-logback-appender` is a small library for Java apps that log through SLF4J and Logback (Spring Boot does by default). It needs nothing besides Logback itself, which your app already has. It is not on Maven Central yet; `./mvnw -pl sdk/logback-appender -am install` puts it in your local Maven repository:

```xml
<dependency>
    <groupId>io.github.adicefo</groupId>
    <artifactId>tracewell-logback-appender</artifactId>
    <version>0.2.0</version>
</dependency>
```

Then register it in `logback.xml` (or `logback-spring.xml` in Spring Boot), next to your console appender:

```xml
<configuration>
    <!-- Plain Logback only: stop (and flush) the appender when the JVM exits. Spring Boot does this itself. -->
    <shutdownHook/>

    <appender name="TRACEWELL" class="io.github.adicefo.tracewell.logback.TracewellAppender">
        <url>http://localhost:8080</url>
        <apiKey>${TRACEWELL_API_KEY}</apiKey>
        <service>checkout</service>
    </appender>

    <root level="INFO">
        <appender-ref ref="CONSOLE"/>
        <appender-ref ref="TRACEWELL"/>
    </root>
</configuration>
```

Each event becomes one entry: its time, level, formatted message and logger name, the exception class and full stack trace (with causes) if there is one, and the MDC as `properties`. So after `MDC.put("orderId", "1234")`, that order's lines can be found with `prop=orderId=1234`.

| Setting | Default | Meaning |
|---|---|---|
| `url` | *(required)* | Base URL of the Tracewell backend; the appender posts to `<url>/api/ingest` |
| `apiKey` | *(required)* | The project's API key (`tw_...`). Keep it out of the file, e.g. `${TRACEWELL_API_KEY}` |
| `service` | *(none)* | Sent as every entry's `service` |
| `queueSize` | `10000` | Events buffered while waiting to be sent. When full, new events are dropped. |
| `batchSize` / `maxBatchBytes` | `500` / `1000000` | Most events and bytes per request (the server accepts 500 entries and 1 MB) |
| `flushIntervalMillis` | `1000` | How long a partly filled batch waits for more events |
| `maxRetries` / `retryDelayMillis` | `3` / `1000` | Retries after a network error, `429` or `5xx`. The delay doubles each time; the server's `Retry-After` wins. |
| `timeoutMillis` | `10000` | Connect and request timeout |
| `shutdownTimeoutMillis` | `5000` | How long stopping may take to send what is still buffered |
| `includeMdc` | `true` | Send the MDC as properties (at most 20 per entry) |

How it behaves:

- **Your app comes first.** Logging only puts the event into a bounded in-memory buffer; a background thread makes the HTTP calls. If Tracewell is slow or down, the buffer fills up and further events are **dropped**, rather than slowing your app down or using more memory.
- **Failures never reach your code.** A batch that still fails after the retries is dropped. A batch the server refuses (`400`, `401`, `413`) is dropped at once, because sending it again can't help. A missing `url` or `apiKey` turns the appender off with a warning instead of failing your app's startup.
- **Fields are cut to the server's limits before sending** (message 32,768 characters, stack trace 65,536, logger 500, 20 properties), so one unusual event can't get its whole batch rejected.
- **On shutdown** the appender sends what is still buffered, for up to `shutdownTimeoutMillis`. Events still buffered when the process crashes or is killed are lost.
- **Problems are reported as Logback status warnings**, e.g. `Tracewell appender [TRACEWELL] dropped 12 log events: HTTP 401 (unknown or revoked API key)`, never with log content or the key. Logback doesn't print these unless a status listener is registered. The demo app has a small one that prints warnings to the console ([`WarningStatusListener`](demo-app/src/main/java/io/github/adicefo/tracewell/demo/WarningStatusListener.java)).

### Demo app

`demo-app` is a pretend web shop. Every 2 seconds it places a random order and logs it the way a real service would: DEBUG details, INFO for placed orders, WARN for low stock and slow payments, and ERROR with exceptions for payment timeouts, declined cards and a deliberate `NullPointerException`. Each order's lines carry `orderId`, `customerId` and `region` in the MDC. The whole Tracewell setup is [`logback-spring.xml`](demo-app/src/main/resources/logback-spring.xml) plus two properties in [`application.yml`](demo-app/src/main/resources/application.yml).

```bash
# 1. With the backend running, create an account, a project and a key (see "Using the API")
# 2. Put the key in .env (the demo reads the repo-root .env, like the backend) or export it
echo "TRACEWELL_API_KEY=tw_..." >> .env

# 3. Run the demo; stop it with Ctrl+C
./mvnw -pl demo-app -am spring-boot:run

# 4. See what arrived, e.g. only the errors
curl -G http://localhost:8080/api/projects/<projectId>/logs -H "Authorization: Bearer $TOKEN" -d level=ERROR
```

Without an API key the demo still runs, but only logs to the console.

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

## Error groups

Every ERROR and FATAL entry gets a fingerprint when it is ingested. Entries with the same fingerprint in a project form one error group. Other levels are not grouped.

| The entry has | Fingerprint from | Group title, for example |
|---|---|---|
| an `exceptionClass` and a Java-style `stackTrace` | the exception class and the top 5 `at ...` frames of the outermost exception (before any `Caused by:`), without file names or line numbers | `NullPointerException in DiscountService.apply` |
| an `exceptionClass`, but no frames | the exception class and the normalized message | `OrderException: Order <num> failed` |
| no exception | the normalized message | `Could not save order ord-<num>` |

*Normalized* means that numbers, UUIDs and long hex ids in the message are replaced by placeholders (`<num>`, `<uuid>`, `<hex>`) and runs of whitespace are folded. So `Order 1234 failed` and `Order 98 failed` are one group. In frames, generated names that change between builds or runs (lambda classes, `$1`, `GeneratedMethodAccessor12`, `$$SpringCGLIB$$0`, module prefixes like `java.base/`) are normalized too. The Logback appender sends stack traces in this format; other clients can send the same `printStackTrace` text.

```bash
# Groups, most recently seen first (keyset pagination with limit and cursor, like the logs)
curl http://localhost:8080/api/projects/<projectId>/error-groups -H "Authorization: Bearer $TOKEN"
```

```json
{
  "items": [
    {
      "id": "01a2b92b-f19a-767d-844c-2a95ac37eee3",
      "title": "NullPointerException in DiscountService.apply",
      "firstSeen": "2026-12-27T20:23:12.673Z",
      "lastSeen": "2026-12-27T20:23:36.294Z",
      "occurrenceCount": 13
    }
  ],
  "nextCursor": null
}
```

```bash
# One group's entries, newest first: {"group": {...}, "items": [<log entries>], "nextCursor": ...}
curl http://localhost:8080/api/projects/<projectId>/error-groups/<groupId>/logs -H "Authorization: Bearer $TOKEN"
```

The entries have the same fields as in `GET /logs`. Both endpoints take `limit` (1 to 200, default 50) and `cursor`. `firstSeen` and `lastSeen` are event times (the entries' `timestamp`). `occurrenceCount` counts every occurrence since the group appeared, so it can be higher than the number of entries retention has kept. A group whose entries have all been deleted by retention is removed too. Entries ingested before error grouping existed (before `v0.2.0`) have no fingerprint and are not grouped.

## Live tail

`GET /api/projects/{id}/logs/stream` is a [Server-Sent Events](https://html.spec.whatwg.org/multipage/server-sent-events.html) stream of the project's new entries, sent a moment after they are stored. `level` (optional, like in `GET /logs`) keeps only some levels. It needs the same `Authorization: Bearer` header as the other endpoints.

```bash
# -N: print events as they arrive. Send some logs from another terminal to see them.
curl -N "http://localhost:8080/api/projects/<projectId>/logs/stream?level=WARN,ERROR" -H "Authorization: Bearer $TOKEN"
```

```text
:connected

event:log
id:10257
data:{"id":10257,"timestamp":"2026-12-30T17:46:56.840432Z","level":"WARN","message":"Low stock","service":"shop",...}

event:dropped
data:{"count":12}

:keepalive
```

- `log` events carry an entry with the same fields as in `GET /logs`; the event id is the entry id.
- `dropped` says how many entries were skipped since the last notice because the client did not read fast enough. They are stored; only the stream missed them.
- Lines starting with `:` are comments (sent when the stream opens and as a keepalive) and can be ignored.

The stream only shows entries written while it is open; there is no replay of earlier ones (use `GET /logs`). It ends when the login token expires, so a client reconnects with its current token. Another user's project is `404`, an invalid `level` is `400`, and too many open streams are `429`.

## Project structure

```
backend/               Spring Boot app: API, ingestion, query (package io.github.adicefo.tracewell)
sdk/logback-appender/  Logback appender library (no dependencies besides Logback)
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
./mvnw -pl backend -am spring-boot:run   # run the backend
./mvnw -pl demo-app -am spring-boot:run  # run the demo app (needs TRACEWELL_API_KEY)
cd frontend && npm test               # frontend unit tests (Vitest, single run)
cd frontend && npm run build          # production build of the UI
```

Tests run against a real PostgreSQL in Testcontainers. The database is never mocked. The appender's own tests use a small fake ingest server (the JDK's built-in `HttpServer`). One backend test sends logs through the real appender to the real backend, so a change to the ingestion format that breaks the appender fails the build.

CI (GitHub Actions) runs `./mvnw verify` and the frontend build and tests on every push to `main` and on every pull request.

## Design decisions and trade-offs

- **In-memory queue between the API and the database.** Ingestion stays fast and the request thread never waits on PostgreSQL. **Trade-off:** entries still in the queue are lost if the server crashes. The upgrade path is a durable buffer such as Redis Streams or Kafka. For a lightweight self-hosted tool, one service and one database matter more.
- **Write failures.** A batch the database refuses because of bad data is retried row by row, so one bad entry doesn't drop the others. A batch that fails because the database is down is dropped and logged (without the log content), like a crash. Nothing is logged that could contain user data.
- **The appender drops events rather than block or buffer without limit.** A monitoring library must never be the reason an app is slow or runs out of memory. So when Tracewell is unreachable for a long time, the newest events are lost (and counted). **Trade-off:** an outage of Tracewell leaves a gap in its logs; your app's console or file logs still have everything.
- **The appender has no dependencies of its own.** It uses the JDK's HTTP client and writes its JSON by hand (a few lines of escaping), so adding it can never cause a version conflict with your app's Jackson or HTTP client.
- **Backpressure instead of blocking.** A full queue returns `429` with `Retry-After`, so clients (including the appender) can back off and slow traffic can't take the server down.
- **One PostgreSQL database for everything.** Full-text search uses a GIN index on `to_tsvector('simple', message)`, and custom properties are `jsonb` with a `jsonb_path_ops` GIN index. No separate search engine to run. **Trade-off:** search matches whole words, so `timeout` does not find `TimeoutException`.
- **Keyset pagination.** An `(project_id, timestamp DESC, id DESC)` index serves both the default view and the "load more" cursor. Offset pagination slows down on large tables and skips or repeats rows while new logs arrive. The cursor is only a position (timestamp and id); every page checks project ownership again, so a cursor grants no access.
- **Log pages include stack traces.** The UI can show an entry's details without a second request. **Trade-off:** a page of very large entries is a large response; a smaller `limit` helps.
- **API keys stored as a hash plus a prefix.** The short prefix allows a fast lookup, and the SHA-256 hash means a database leak doesn't expose usable keys. A fast hash is fine here (unlike for passwords) because a key is 32 random bytes: there is nothing to guess.
- **Stateless JWT login, signed with HS256.** The backend both issues and checks the tokens, so one shared secret is enough; RSA key pairs only pay off when other services must verify tokens. Tokens are short-lived and there is no refresh token or server-side session. **Trade-off:** a token can't be revoked before it expires, so a short TTL keeps that window small.
- **Retention by receive time, in batches.** Entries are deleted by `received_at` (the server's clock), not the client-reported `timestamp`, so a client with a wrong clock can neither keep entries forever nor lose fresh ones at once. Deletes run in batches of 10,000 rows, each its own transaction, found through a BRIN index on `received_at` (tiny, because rows arrive in time order). **Trade-off:** an entry with an old event time stays visible until it is `TRACEWELL_RETENTION_DAYS` days past its *arrival*. Table partitioning by day would make deletes instant, but it is not needed at this scale.
- **Error fingerprints ignore line numbers and the exception message.** The exception class plus the method names of the top 5 frames say what failed and where, and they stay the same when a redeploy only moves code. Messages usually hold ids and values that would split one bug into thousands of groups. **Trade-off:** two different failures thrown as the same exception class in the same method (say "card declined" and "provider timeout", both a `PaymentFailedException` from `PaymentService.charge`) are one group. Their messages are still visible in the drill-down. A JDK or framework upgrade that changes the top frames starts new groups.
- **Fingerprints are computed at ingestion and counted by the batch writer.** The CPU work happens on the request threads, in parallel. The single writer thread only adds one upsert per distinct group to the transaction that inserts the batch, so groups and entries always agree. Grouping happens once per entry, so a later change to the rules applies only to new entries.
- **Live tail publishes after the commit, in memory.** The batch writer hands written entries to the open streams of their project, so a stream never shows an entry the database rejected, and there is no polling. **Trade-off:** streams only see entries written by the same backend instance (one instance is the design), and a stream that was disconnected does not get the entries it missed: the explorer has them. Replay via `Last-Event-ID` would need a query per reconnect and was left out.
- **Slow live tail clients lose entries, ingestion never waits.** Each stream has a bounded buffer (500 entries) and its own virtual thread; the writer only offers entries to it. A browser that cannot keep up skips entries and is told how many. Streams end when their login token expires, so an open tab can't keep reading after the token is no longer valid.
- **The live tail page uses `fetch`, not `EventSource`.** The browser's `EventSource` cannot send an `Authorization` header, and a token in the URL would end up in server and proxy access logs. Reading the stream with `fetch` keeps the token in the header, at the cost of a small hand-written SSE parser.
- **Someone else's project returns 404, not 403.** The API never confirms that a project id exists unless it is yours.
- **Explorer filters live in the URL.** The query string is the single source of truth, so a view can be bookmarked or shared. Relative ranges ("last hour") are resolved to absolute times once per search, so **Load more** keeps paging through the same window while new logs arrive.
- **The UI keeps the login token in `localStorage`.** It survives reloads and new tabs, which a short-lived token without refresh needs to stay usable. **Trade-off:** any script running on the page could read it. The UI therefore never renders log content (or anything else from the API) as HTML, and the token expires after an hour.

## Privacy and security

> **Logs often contain personal data** (emails, IP addresses, user IDs, tokens accidentally logged). Redact or mask sensitive fields **before** sending them to Tracewell, and make sure your use complies with applicable data protection rules (for example GDPR).

- Never commit real secrets. Copy `.env.example` to `.env` (git-ignored) and set strong values outside local development.
- API keys are shown once at creation, stored hashed, and can be revoked; a revoked key is refused on its next request.
- Each API key can write only to its own project, and is rate-limited separately.
- The Logback appender sends the MDC with every event. Keep secrets and personal data out of the MDC, or set `includeMdc` to `false`. The appender's own warnings never contain the API key or log content.
- Passwords are hashed with BCrypt. Failed logins give the same answer, and take about the same time, whether or not the email has an account.
- Set `TRACEWELL_JWT_SECRET` in every real deployment and keep it secret: anyone who has it can sign valid login tokens.
- CORS is off unless you list origins in `TRACEWELL_CORS_ALLOWED_ORIGINS`; wildcards are refused.
- Log content is treated as untrusted and is never rendered as HTML in the UI, in the explorer as well as in live tail.
- The live tail stream sends the login token in a header, never in the URL, so it does not end up in access logs.
- Error group titles come from the exception class and the place it was thrown, or from the normalized message of the first occurrence. If an error message contains personal data that is not a number (an email address, a name), the title contains it too. A group is removed when retention has deleted all of its entries.
- Logs are deleted after `TRACEWELL_RETENTION_DAYS` days (30 by default). Keep this as short as you can: personal data in logs should not be kept longer than needed.

## Roadmap

- [x] **Phase 0: Setup.** Maven multi-module skeleton, Angular app, Docker Compose, CI
- [x] **Phase 1: Data layer.** Flyway migrations and indexes, repository tests
- [x] **Phase 2: Auth, projects, API keys.** Register/login (JWT), owner-scoped projects, hashed API keys with revocation
- [x] **Phase 3: Ingestion API.** Validation, limits, rate limiting, queue, batch writer
- [x] **Phase 4: Query API.** Filters, text search, property filter, keyset pagination
- [x] **Phase 5: Logback appender and demo app.** Async batching appender with retries and drop-on-overload, demo shop app
- [x] **Phase 6: Angular UI.** Login, projects and keys, log explorer
- [x] **Phase 9: Hardening and ship.** Retention job, required test coverage, docs → **`v0.1.0`** (a deployment guide follows later)
- [x] **Phase 7: Error grouping.** Fingerprints at ingestion, error groups with counts, group list and drill-down → **`v0.2.0`**
- [x] **Phase 8: Live tail.** SSE stream per project with level filter, pause/resume in the UI → `v0.3.0`

## Future work

Deliberately out of scope for now: distributed tracing, metrics, alerting, dashboards, teams/organizations, roles beyond project owner, OpenTelemetry/OTLP ingestion, table partitioning, and a durable message broker (Kafka, Redis Streams) in front of the database.

## License

[MIT](LICENSE) © 2026 Adi Ćefo
