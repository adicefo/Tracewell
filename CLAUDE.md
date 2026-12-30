# Tracewell

> Working name. Rename in one pass if the final name changes (README, package names, artifact IDs).

Lightweight, self-hosted log collection and monitoring for apps, inspired by Azure Application Insights.
A user creates a project, gets an API key, connects an app (HTTP or Logback appender), then searches and filters the logs in a web UI.

This is a portfolio project built part-time by one developer with Claude Code. Priorities: a finished, working, well-explained project over a feature-rich unfinished one.

## Scope

In scope (MVP):
- Projects and API keys (key shown once, stored hashed)
- Batch log ingestion over HTTP (`POST /api/ingest`)
- Logback appender (Java SDK) and a demo Spring Boot app that uses it
- Log explorer with filters: time range, level, service, text search, one custom property (`key=value`)
- Simple email/password login (JWT)

In scope (features, added after MVP is released):
- Feature 1: error grouping (fingerprint exceptions, group table, drill-down)
- Feature 2: live tail (SSE stream with pause/resume)

Out of scope (do NOT build, mention only as "future work" in README):
tracing, metrics, alerts, dashboards, teams/organizations, OpenTelemetry/OTLP, table partitioning, a second database, Kafka or other message brokers, user roles beyond "owner of a project".

If a task seems to need something out of scope, stop and ask.

## Tech stack

- Backend: Java 21 (LTS; `java.version` in the parent pom), Spring Boot 4.2.0, Maven 3.9 via wrapper (`./mvnw`)
- Database: PostgreSQL 18 (`postgres:18-alpine` in Compose and Testcontainers), migrations with Flyway, plain Spring Data JPA / JdbcTemplate (use JdbcTemplate or jOOQ-free SQL for the log query and batch insert if JPA gets awkward)
- Frontend: Angular 22, standalone components, signals, Angular Material 22 for UI. Node 24 (`frontend/.nvmrc`)
- Auth: Spring Security, stateless JWT for the web UI, API key header for ingestion
- Tests: JUnit 5, Testcontainers (PostgreSQL), Spring Boot test slices; Vitest for Angular (what `ng new` provides)
- Infra: Docker Compose for local dev, GitHub Actions for CI
- Rate limiting: Bucket4j (in-memory, per API key)

Do not add other dependencies without asking first. State why the dependency is needed.

## Repository layout

```
/backend              Spring Boot app (API, ingestion, query)
/sdk/logback-appender Small Logback appender library (no Spring dependency)
/demo-app             Demo Spring Boot app that sends logs through the appender
/frontend             Angular app
/docs                 Architecture notes, screenshots, demo GIF
docker-compose.yml    Local Postgres (and optionally the whole stack)
pom.xml               Maven parent (modules: backend, sdk/logback-appender, demo-app)
CLAUDE.md
README.md
```

Backend base package: `io.github.adicefo.tracewell`. Maven groupId `io.github.adicefo`, artifactIds `tracewell-parent`, `tracewell-backend`, `tracewell-logback-appender`, `tracewell-demo-app`.
Backend package layout (by feature, not by layer):
`auth`, `project`, `apikey`, `ingest`, `query`, `retention`, `errorgroup`, `livetail`, `common` (config, errors, util).

## Commands

Keep these accurate.

```
docker compose up -d db                     # start local PostgreSQL (host port 15432)
./mvnw -pl backend -am spring-boot:run      # run the backend on :8080 (-am: builds the SDK, a backend test dependency)
./mvnw -pl backend -am spring-boot:test-run # run the backend against a Testcontainers Postgres instead
./mvnw -pl demo-app -am spring-boot:run     # run the demo app (needs TRACEWELL_API_KEY, env or .env)
./mvnw verify                               # build + all backend/sdk/demo tests (needs Docker)
cd frontend && npm ci && npm start          # Angular dev server on :4200, proxies /api to :8080
cd frontend && npm test                     # frontend tests (Vitest, single run)
cd frontend && npm run build                # frontend production build
```

Node: the frontend needs Node 24 (the Angular 22 CLI rejects Node < 22.22.3 and 24.x < 24.15). If the local Node is older, prefix with `npx -y -p node@24`, e.g. `npx -y -p node@24 npm test`.

## Architecture

Ingestion flow:
1. Client sends `POST /api/ingest` with header `X-API-Key` and a JSON batch.
2. Backend validates the key (lookup by prefix, compare hash), the payload and the rate limit.
3. Valid entries go onto a bounded in-memory queue and the request returns `202 Accepted`.
4. A background batch writer flushes to PostgreSQL every N entries or T milliseconds (both configurable).
5. If the queue is full, return `429 Too Many Requests` with `Retry-After`. Never block the request thread.

Known trade-off (document in README): entries still in the queue can be lost if the server crashes. Upgrade path: Redis Streams or Kafka.

Query flow: authenticated user -> `GET /api/projects/{projectId}/logs?...` -> filters + keyset pagination -> JSON.

## Data model

All tables use `uuid` primary keys except `log_entries` (`bigserial`, for insert performance).

- `users`: id, email (unique), password_hash, created_at
- `projects`: id, owner_id, name, created_at
- `api_keys`: id, project_id, name, key_prefix, key_hash, created_at, last_used_at, revoked_at
- `log_entries`: id, project_id, timestamp (timestamptz, event time), received_at, level, service, logger, message (text), exception_class, stack_trace (text), properties (jsonb), fingerprint (hex SHA-256 for ERROR/FATAL entries, NULL otherwise)
- `error_groups` (phase 7, `V4`): id, project_id, fingerprint, title, first_seen, last_seen, occurrence_count; UNIQUE (project_id, fingerprint)

Indexes on `log_entries` (create in phase 1, justify each in a comment):
- `(project_id, timestamp DESC, id DESC)` for the default explorer view and keyset pagination
- `(project_id, level, timestamp DESC)` for level filtering
- GIN on `to_tsvector('simple', message)` for text search
- GIN (`jsonb_path_ops`) on `properties` for the custom property filter

Levels: TRACE, DEBUG, INFO, WARN, ERROR, FATAL, stored as `text` with a CHECK constraint (decided in phase 1: readable in SQL and psql; the size cost is negligible next to message/stack trace).

Schema notes (phase 1):
- uuid ids default to `uuidv7()` (PostgreSQL 18) in SQL and `@UuidGenerator(style = VERSION_7)` in JPA: time-ordered, index-friendly.
- `users.email` is stored lowercased (`User.normalizeEmail`), enforced by a CHECK.
- `api_keys.key_prefix` is UNIQUE; `key_hash` is hex SHA-256 (CHECK `^[0-9a-f]{64}$`).
- FKs cascade on delete: user -> projects -> api_keys, log_entries.
- `log_entries.properties` is `jsonb NOT NULL DEFAULT '{}'` and must be a JSON object. The column `timestamp` must be quoted in SQL (`"timestamp"`).
- `log_entries` has no JPA entity: it is written and queried with JdbcTemplate (phases 3 and 4). Text search must use `to_tsvector('simple', message)` and the property filter `properties @> ...` to hit the indexes.

## API conventions

- Base path `/api`. JSON only. ISO-8601 UTC timestamps.
- Errors use RFC 7807 problem details (`application/problem+json`).
- Web UI endpoints require `Authorization: Bearer <jwt>`. Ingestion requires `X-API-Key`.
- Pagination is keyset-based: response has `items` and `nextCursor`; request takes `cursor` and `limit` (default 50, max 200). No offset pagination for logs.
- Endpoints:
  - `POST /api/auth/register`, `POST /api/auth/login`
  - `GET|POST /api/projects`, `GET|DELETE /api/projects/{id}`
  - `GET|POST /api/projects/{id}/keys`, `DELETE /api/projects/{id}/keys/{keyId}` (revoke)
  - `POST /api/ingest`
  - `GET /api/projects/{id}/logs` (filters: `from`, `to`, `level`, `service`, `q`, `prop`)
  - `GET /api/projects/{id}/error-groups`, `GET /api/projects/{id}/error-groups/{groupId}/logs` (phase 7)
  - `GET /api/projects/{id}/logs/stream` (SSE, phase 8)

Ingestion limits (configurable): max request body 1 MB, max 500 entries per batch, message truncated at 32 KB, stack trace truncated at 64 KB, max 20 properties per entry.

## Security rules (non-negotiable)

- Every query on `log_entries`, `api_keys`, `error_groups` must be scoped by `project_id`, and the project must belong to the authenticated user. Never trust a `projectId` from the client without checking ownership.
- API keys: generate with a secure random source (at least 32 bytes), store only a SHA-256 hash plus a short prefix, show the full key exactly once at creation. Never log keys or tokens.
- Passwords: BCrypt or Argon2 via Spring Security. Never log passwords.
- No secrets in the repository. Use environment variables; commit only `.env.example`.
- JWTs are short-lived. Configure CORS explicitly (no wildcard in production).
- Treat all log content as untrusted: never render it as HTML in the UI (Angular's default escaping stays on; do not use `innerHTML` or `bypassSecurityTrust*`).
- README must warn users that logs may contain personal data and should not be sent unredacted.

## Testing rules

- Use Testcontainers with a real PostgreSQL. Do not mock the database for repository or query tests.
- Required tests before the MVP release:
  - Project isolation: user A can never read, list or stream logs of user B's project (API level).
  - API key: revoked or unknown key returns 401; a valid key can only write to its own project.
  - Ingestion: oversized payload -> 413, invalid entry -> 400, full queue -> 429, valid batch -> 202 and rows appear after flush.
  - Query: each filter, combined filters, and keyset pagination (no duplicates or gaps across pages).
- Every new endpoint or service gets at least one happy-path test and one failure-path test.
- Frontend: test services and the log explorer filter logic; do not chase 100% coverage.

## Code conventions

- Keep it simple. No speculative abstractions, no generic frameworks, no extra layers "for later".
- Constructor injection only. Use Java records for DTOs. Validate input with Bean Validation.
- Controllers are thin; logic lives in services. No business logic in SQL beyond filtering and ordering.
- Configuration goes in `application.yml` under a `tracewell.*` prefix, with sensible defaults.
- Flyway: never edit an applied migration; add a new one. Names `V<number>__<description>.sql`.
- Angular: standalone components, signals for local state, one service per backend feature, typed API models, lazy-loaded routes.
- Commit messages: imperative mood, one logical change per commit (e.g. `Add keyset pagination to log query`).
- Comments explain why, not what.

## How Claude should work in this repo

- Work on one phase at a time (see below). Do not start a later phase unless asked.
- For anything non-trivial, first propose a short plan (files to add or change, tests to write) and wait for approval.
- Build in small vertical slices that compile and pass tests. Run `./mvnw verify` (and frontend tests when relevant) before saying a task is done.
- Do not add features, endpoints or dependencies that are not in this file. Ask first.
- When a decision is made (versions, level storage, etc.), update this file so later sessions stay consistent.
- At the end of every session, update "Current status" below: what is done, what is next, and any open problems.

## Phases

Estimates are focused working days. The developer works part-time, so keep each task small enough to finish in one session.

- [x] Phase 0: Setup (1 day). Maven multi-module skeleton, Angular app, Docker Compose with Postgres, `.env.example`, GitHub Actions workflow that runs `./mvnw verify` and the frontend build, `.gitignore`, README stub.
- [x] Phase 1: Data layer (1-1.5 days). Flyway migrations for users, projects, api_keys, log_entries with the indexes above. Repository tests with Testcontainers.
- [x] Phase 2: Auth, projects, keys (2 days). Register/login with JWT, project CRUD scoped to owner, API key creation (hashed, shown once) and revocation.
- [x] Phase 3: Ingestion API (2 days). `POST /api/ingest`, key auth, validation, limits, Bucket4j rate limit per key, bounded queue, batch writer, `last_used_at` update.
- [x] Phase 4: Query API (2 days). Filters, text search, custom property filter, keyset pagination, project isolation tests. MILESTONE: logs can be sent and queried with curl.
- [x] Phase 5: Logback appender and demo app (1-2 days). Appender batches asynchronously, never blocks or crashes the host app, drops entries when its buffer is full. Demo app generates INFO/WARN/ERROR logs with exceptions.
- [x] Phase 6: Angular UI (4-5 days). Login, projects and keys screens, log explorer (filters, time range, table, detail panel, load more), error and empty states.
- [x] Phase 9: Hardening and ship (2-3 days). Retention job (delete logs older than configurable days), the required tests, deployment, README with architecture diagram and screenshots, demo GIF. Tag `v0.1.0`.
- [x] Phase 7: Feature 1, error grouping (2 days). Fingerprint from exception class plus normalized top stack frames (or normalized message when no exception), compute at ingestion, `error_groups` table, group list and drill-down in UI. Tag `v0.2.0`.
- [x] Phase 8: Feature 2, live tail (1-2 days). SSE endpoint scoped to a project, UI stream with pause/resume and level filter. Tag `v0.3.0`.

Release order is intentional: ship the MVP (phases 0-6 and 9) first, then add features 1 and 2 as separate releases.
If time runs short, drop live tail first, then error grouping.

## Definition of done (per phase)

- Code compiles, `./mvnw verify` passes, frontend builds and tests pass.
- New behavior has tests as described above.
- No secrets committed; new config documented in `.env.example` and README.
- This file's commands, decisions and "Current status" are up to date.
- Changes are committed with clear messages.

## Current status

Phase 8 done (2026-12-30) on branch `phase-8` (versions `0.3.0-SNAPSHOT`), not merged yet. Next: PR for `phase-8`, then the release PR that sets `0.3.0` (poms, `frontend/package.json` and `package-lock.json`, the README dependency snippet and status line) and tag `v0.3.0` on its merge commit on `main`. All phases are then done. Open follow-up from the phase-7 review (unchanged): retention of empty error groups compares `last_seen` (client event time) with the cutoff, so a group with a far-future timestamp is never deleted, and a rare race can delete a group while an old-timestamped entry for it is being written. Planned fix: a server-time `last_received_at` column on `error_groups` (new migration) used by retention.

Phase 8 delivered: `GET /api/projects/{id}/logs/stream?level=...` (SSE). `livetail` package: `LiveTailController` (`Cache-Control: no-store`, `X-Accel-Buffering: no`, no `produces` so errors stay problem JSON), `LiveTailService` (ownership, `LogLevels.parse`, limits -> 429 with `Retry-After`, 503 while shutting down), `LiveTailBroker` (public `publish(projectId, LogEntry)`, register/unregister with per-user and total limits, `SmartLifecycle` that closes all streams before the web server's graceful shutdown), `LiveTailStream` (bounded buffer, drop counter, one virtual thread per stream writing to an `SseEmitter`, heartbeat comment, emitter timeout = token expiry), `LiveTailProperties` (`tracewell.livetail.*`). `query.LogLevels` is the shared level parser (moved out of `LogQueryService`). `LogBatchWriter` now inserts with `RETURNING id, "timestamp", received_at` (generated keys, also in the batch path) and publishes to the broker after the commit (row-by-row fallback: after each row's commit); publishing failures are caught and only logged. Frontend `livetail/`: `SseParser` (incremental, CR/LF/CRLF, comments), `LiveTailService` (`fetch` + `ReadableStream`, Bearer header, 401 -> `endExpiredSession`, now exported from `auth.interceptor.ts`), `LiveTailPage` (route `live`, "Live tail" tab). Tests: `LiveTailBrokerTest`, `LiveTailApiTest` (real HTTP on a random port via `SseTestClient`: streaming, level filter, project isolation, 404/401/400/429, stream ends at token expiry), `LogBatchWriterTest` (published ids and rounded timestamps, fallback, failing broker). Checked against a running backend through the Angular dev proxy (no buffering; INFO filtered out; closed clients freed after one heartbeat). 226 backend, 20 SDK, 4 demo, 116 frontend tests. Not checked visually in a browser by Claude (no browser tool in this session).

Phase 7 done (2026-12-27), merged as #12, released as `v0.2.0` (#13).

Phase 7 delivered: Flyway `V4__create_error_groups.sql` (`error_groups`, index `(project_id, last_seen DESC, id DESC)`, partial index `log_entries (project_id, fingerprint, timestamp DESC, id DESC) WHERE fingerprint IS NOT NULL`). `errorgroup` package: `ErrorFingerprint` (pure rules, see decisions), `ErrorGroupRepository` (JdbcTemplate; `record(occurrences)` upsert with `ON CONFLICT`, `findPage`, `find` scoped by project), `ErrorGroupService`, `ErrorGroupController`, `ErrorGroupCursor` (base64url of last_seen + uuid). `IngestService` computes the fingerprint per entry (`PendingLogEntry.fingerprint`), `LogBatchWriter` writes it and calls `record` in the batch transaction (row-by-row fallback: one transaction per row). `LogQueryService.findByFingerprint` (public, checks ownership) reuses the explorer query via `LogFilter.fingerprint`; `LogEntry`/`LogPage` are public now. `RetentionJob` also deletes groups with `last_seen < cutoff` and no entries left. Frontend `errors/`: `ErrorGroupService`, `ErrorGroupsPage` (route `errors`), `ErrorGroupDetail` (route `errors/:groupId`, reuses `LogDetail`; its filter buttons open the explorer with `range=all`), "Errors" tab in `ProjectShell`. Checked against a running backend with the demo app: 49 ERROR rows became 2 groups whose counts add up to 49; drill-downs page through every entry. 205 backend, 20 SDK, 4 demo, 90 frontend tests. Not checked visually in a browser by Claude (no browser tool in this session).

Phase 9 done (2026-12-25), deployment deferred at the developer's request.

Phase 9 delivered: `retention.RetentionJob` (`@Scheduled`, enabled by `common.config.SchedulingConfig`) deletes `log_entries` with `received_at` older than `tracewell.retention.days` in batches (`DELETE ... WHERE id IN (SELECT id ... LIMIT n)`, each statement its own transaction) until a batch comes back short; `RetentionProperties` (`days` default 30, `0` = off; `interval` 1h; `batch-size` 10000; `initial-delay` 1m, only as a placeholder in the `@Scheduled` annotation). Flyway `V3__add_log_entries_received_at_index.sql`: BRIN on `received_at`. `RetentionJobTest` (cutoff, receive time vs event time, multiple batches, disabled, EXPLAIN uses the BRIN index, invalid settings). Checked against a running app: the scheduled run deleted only the expired rows. Required MVP tests audited, all present: isolation (`ProjectApiTest`, `ApiKeyApiTest`, `LogQueryApiTest`), keys (`IngestApiTest`: missing/unknown/wrong-secret/revoked 401, own project only), ingestion (413, 400 variants, `IngestQueueFullApiTest` 429, 202 + rows after flush), query (each filter, combined, keyset pagination). Stream isolation comes with Phase 8. Versions set to `0.1.0`. 133 backend, 20 SDK, 4 demo, 71 frontend tests. Still missing for the README: screenshots and the demo GIF (to be captured by the developer into `docs/`).

Phase 6 done (2026-12-24).

Phase 6 delivered (frontend only, no backend changes): `frontend/src/app/` with `core/` (`api-error.ts` problem-details parsing, `auth/auth.service.ts` session in localStorage, `auth.interceptor.ts` Bearer header + logout/redirect on 401, `auth.guards.ts` `authGuard`/`guestGuard`/`safeReturnUrl`, `confirm-dialog.ts`), `auth/auth-page` (login and register, mode from route data), `projects/` (`ProjectService`, `ProjectList`, `ProjectShell` with Logs / API keys tab nav), `keys/` (`ApiKeyService`, `ApiKeysPage`, `KeyCreatedDialog` shows the key once with copy and a curl snippet), `logs/` (`LogService`, `log-filters.ts` pure filter logic, `LogExplorer`, `LogDetail`). All routes lazy-loaded. Shared styles (`.page-header`, `.state`, level badges) in `src/styles.scss`. Smoke-tested via the dev proxy against a running backend (register -> project -> key -> ingest -> query). 68 frontend tests (9 files); `./mvnw verify` passes. Not yet checked visually in a browser by Claude (no browser tool in that session).

Phase 5 delivered: `sdk/logback-appender` package `io.github.adicefo.tracewell.logback`: `TracewellAppender` (public; config setters, bounded `ArrayBlockingQueue`, one daemon sender thread, batching by count/bytes/interval, retries with backoff and `Retry-After`, drop counting via `getDroppedEvents()`, flush on `stop()`), `EntryJson` (event -> entry JSON, truncation to server limits, MDC -> properties), `IngestClient` (JDK `HttpClient`, classifies SENT/RETRY/REJECTED). SDK tests use `FakeTracewell` (JDK `HttpServer`). Backend `ingest.LogbackAppenderIngestTest` sends through the real appender to the real server (random port) and reads back via the query API. `demo-app`: pretend shop (`OrderSimulator` scheduled, `InventoryService`, `PaymentService`, `DiscountService` with a deliberate NPE), MDC `orderId`/`customerId`/`region`, `logback-spring.xml` with `springProperty`, `WarningStatusListener` prints Logback WARN+ statuses. Manually checked: demo -> backend -> curl query. 127 backend, 20 SDK, 4 demo tests.

Phase 4 delivered: `GET /api/projects/{id}/logs` -> `{"items": [...], "nextCursor": "..."|null}`, newest first. `query` package: `LogController`, `LogQueryRequest` (raw parameters, Bean Validation), `LogQueryService` (`requireOwned`, parsing into `LogFilter`, paging with `limit + 1` rows), `LogQueryRepository` (JdbcTemplate, only the set filters end up in the SQL; `buildStatement` is separate so `LogQueryIndexTest` can EXPLAIN it), `LogCursor`. `common.error.InvalidRequestException` (400 with an `errors` map, also used by ingestion). Type mismatches in parameters report "has an invalid format" instead of Spring's message. Milestone checked with curl against a running server. 125 backend tests.

Phase 3 delivered: `POST /api/ingest` with body `{"entries": [...]}` -> `202 {"accepted": n}`. Second `SecurityFilterChain` (`@Order(1)`, matcher `/api/ingest`) with `apikey.ApiKeyAuthenticationFilter` + `ApiKeyAuthenticator` (prefix lookup, constant-time hash compare, revoked check, `last_used_at` touched at most once a minute); principal is `apikey.AuthenticatedApiKey(keyId, projectId)`; JWTs are not accepted there. `ingest` package: `IngestBodyLimitFilter` (413, also for chunked bodies), `IngestRateLimiter` (Bucket4j per key), `IngestService` (limits, normalization), `LogEntryQueue` (semaphore-bounded, whole batch or nothing, space released only after the write), `LogBatchWriter` (one thread, SmartLifecycle, JdbcTemplate batch insert in a transaction, row-by-row fallback on data errors, drains the queue on shutdown). `common.error.ProblemWriter` (problem JSON from filters) and `TooManyRequestsException` (429 + `Retry-After`). 85 backend tests.

Phase 2 delivered: `POST /api/auth/register|login` (BCrypt, HS256 JWT), project CRUD (`GET|POST /api/projects`, `GET|DELETE /api/projects/{id}`), API keys (`GET|POST /api/projects/{id}/keys`, `DELETE .../keys/{keyId}` revokes). `common.config.SecurityConfig` (stateless, CORS from `tracewell.cors.allowed-origins`), `common.error.ApiExceptionHandler` (problem details with an `errors` field map) and `ProblemAuthenticationEntryPoint` (401 problem JSON). API tests in `ApiTestSupport` subclasses (MockMvc, real JWTs, Testcontainers): auth, project isolation, key isolation, hashing, revocation. 61 backend tests.

Phase 1 delivered: Flyway `V1__create_users_projects_api_keys.sql` and `V2__create_log_entries.sql` with the four `log_entries` indexes; JPA entities and repositories `auth.User/UserRepository`, `project.Project/ProjectRepository` (owner-scoped finders), `apikey.ApiKey/ApiKeyRepository` (prefix lookup, project-scoped finders, `touchLastUsed`); `@DataJpaTest` repository tests on Testcontainers plus `LogEntriesSchemaTest` (constraints, cascades, and EXPLAIN checks that explorer query shapes use the indexes). 21 backend tests.

Phase 0 delivered: Maven multi-module skeleton (backend boots and connects to Postgres via Flyway, context-load test on Testcontainers), empty SDK and demo-app modules, Angular 22 app with Material and a toolbar shell, `/api` dev proxy, Docker Compose Postgres, `.env.example`, GitHub Actions CI (backend verify + frontend build/test), full README.

Decisions made so far:
- Live tail (phase 8): entries are published by the batch writer after the commit (in memory, per instance), so streams show only stored entries and need no polling. No replay: entries written while a client is disconnected are not resent (no `Last-Event-ID` support); the UI says so and the explorer has them. Events: `log` (same JSON as an explorer item, SSE id = entry id), `dropped` (`{"count": n}`), comments `:connected` (sent first, commits the headers) and `:keepalive`. Per stream: buffer 500 (`buffer-size`), full buffer drops and counts, heartbeat 15s (closed clients are noticed on the next write, so a slot stays taken until then). Limits: 5 streams per user, 100 in total, then 429. A stream's timeout is its JWT's remaining lifetime. Only `level` is a stream filter (server-side, same parsing as the query).
- Live tail UI: `fetch` instead of `EventSource` (no auth header possible; a token in the URL would leak into access logs) and instead of HttpClient (progress events keep the whole response text). Levels live in the URL (`?level=`); changing them reconnects and drops on-screen rows that no longer match. Newest first, `MAX_ROWS` 500 kept. Pause keeps the connection and holds up to 500 entries back (counts all). Reconnect on stream end, network error or 5xx with delays 1s, 2s, 5s, 10s, 30s (reset once open); 4xx (except 401, which logs out) shows the error with "Try again" and is not retried. Detail panel filter buttons open the explorer over all time, like the error drill-down.
- Error grouping (phase 7): only ERROR and FATAL entries get a fingerprint. Rules (`errorgroup.ErrorFingerprint`): with `exceptionClass` and Java `at ...` frames -> SHA-256 of class + top 5 frames of the outermost exception (stop at `Caused by:`/`Suppressed:`), each frame as `package.Class.method` without `(File.java:n)`, with `/0x...` hidden-class addresses, module/class-loader prefixes and generated counters (`$1`, `$$Lambda$14`, `Accessor12`) removed; with `exceptionClass` but no frames -> class + normalized message; no exception -> normalized message. Message normalization: UUID -> `<uuid>`, 8+ hex chars with a digit -> `<hex>`, numbers (incl. `1.2.3`, IPs, `a:b`) -> `<num>`, whitespace folded per line, first 1000 chars. Line numbers and the exception message are left out on purpose (stable across redeploys; ids in messages would split groups). Title: `SimpleClass in Class.method`, `SimpleClass: <normalized first line>` or the normalized first line, max 300 chars, kept from the first occurrence.
- Error groups: `first_seen`/`last_seen` are event time (`timestamp`), like the explorer. `occurrence_count` is lifetime and is not lowered by retention. No backfill: entries from before V4 stay ungrouped. No JPA entity for `error_groups` (upsert needs `ON CONFLICT`). The list is keyset-paged by `(last_seen DESC, id DESC)`; a group updated between pages can move up (the UI drops duplicates). `GET .../error-groups/{groupId}/logs` returns `{group, items, nextCursor}` so the drill-down needs no separate "get one group" endpoint. Another project's group (or user's) is 404. `fingerprint` is still not returned in log entries.
- Retention deletes by `received_at` (server time), not the client `timestamp`, so wrong client clocks can't keep entries forever or delete fresh ones. Batched deletes instead of partitioning (out of scope). The scheduler uses Spring's default single `scheduling-1` thread.
- Releases: versions are `x.y.z-SNAPSHOT` during a phase and `x.y.z` in the release PR; the tag `vx.y.z` goes on the merge commit on `main` (PRs are squash-merged, so branch commits never reach `main`).
- UI session: JWT plus expiry and email (read from the token's `email` claim) in localStorage key `tracewell.session`, so reloads and new tabs stay logged in. An expired token counts as logged out; any 401 from a non-auth `/api` call logs out and redirects to `/login?returnUrl=...&reason=expired`. `returnUrl` is followed only for in-app paths (`safeReturnUrl`). Register logs in right after.
- Router: `withComponentInputBinding()` (route params, query params and data become inputs) and `paramsInheritanceStrategy: 'always'` (child pages get `projectId`). Routes: `/login`, `/register`, `/projects`, `/projects/:projectId/{logs,keys}`; unknown paths go to `/projects`.
- Explorer filters live in the URL query string (`range`, `from`, `to`, `level` comma-separated, `service`, `q`, `prop`; defaults are left out). Ranges: `15m`, `1h`, `24h` (default), `7d`, `30d`, `all`, `custom` (`from`/`to` ISO; edited as `datetime-local` in browser time). A relative range is resolved to an absolute `from` once per search, so "load more" pages through the same window; Search with an unchanged URL re-runs the search (refresh). Presets and level toggles apply at once, text fields on Search/Enter. Invalid `prop` (no `=` or blank key) and `to <= from` are caught client-side, with the backend's rules.
- `LogService` encodes query parameters with `encodeURIComponent` (custom `HttpParameterCodec`): Angular's default leaves `+` unencoded, which the backend would decode as a space.
- Page size 50 (`PAGE_SIZE`). There is no "list services" endpoint, so the service filter is a free-text exact match.
- Material: M3 theme from Phase 0, reactive forms (typed, `NonNullableFormBuilder`), not experimental signal forms.
- Appender runtime dependencies: Logback (provided) and the JDK only. HTTP via `java.net.http.HttpClient` (HTTP/1.1), JSON written by hand in `EntryJson`, so the SDK never conflicts with the host app's libraries. Test-only: JUnit, AssertJ, Awaitility, Jackson (to parse what is sent), all Boot-managed.
- Appender config: `url` (base URL, posts to `/api/ingest`) and `apiKey` required; missing/invalid config => `addWarn` and not started (never `addError`: Spring Boot fails startup on Logback errors). Defaults: queueSize 10000, batchSize 500 (max 500), maxBatchBytes 1,000,000, flushIntervalMillis 1000, maxRetries 3, retryDelayMillis 1000 (doubling, Retry-After wins, capped at 1 min), timeoutMillis 10000, shutdownTimeoutMillis 5000, includeMdc true.
- Appender behaviour: `append` calls `prepareForDeferredProcessing()` and `offer`s (never blocks); full buffer => drop + count, summarized in a warning at most once a minute. Retry on IOException/408/429/5xx; drop at once on other 4xx. While stopping, no retries or waiting. Events logged on the sender thread are ignored (no feedback loop). Warnings never contain log content or the key.
- Appender truncates to the server's default limits (message 32768, stack trace 65536, service 200, logger 500, exceptionClass 500, 20 properties sorted by key, key > 100 chars skipped, value 1024), because one invalid entry makes the server reject the whole batch.
- `spring-boot.run.skip` is true in the parent pom and false in backend and demo-app, so `-pl <module> -am spring-boot:run` works (the backend has a test dependency on the SDK; without `-am` Maven resolves it from `~/.m2`, possibly stale).
- Demo app config: `tracewell.url` (`TRACEWELL_URL`), `tracewell.api-key` (`TRACEWELL_API_KEY`), `tracewell.demo.interval` (`TRACEWELL_DEMO_INTERVAL`, default 2s); it imports the repo-root `.env` like the backend. Service name = `spring.application.name` (`demo-shop`).
- Log query parameters: `from` inclusive, `to` exclusive; `level` takes several levels (comma-separated or repeated, any case); `service` exact; `q` uses `websearch_to_tsquery('simple', ...)` (whole words, `"phrases"`, `-exclusions`, never a syntax error); `prop` is one `key=value` split at the first `=`. Blank parameters count as absent. Invalid values are 400, including `limit` outside 1-200 (not clamped).
- Log list items include the full `stackTrace` and `properties`, so there is no single-entry endpoint. `fingerprint` is not returned.
- The log cursor is base64url of (epoch second, nano, id), opaque but unsigned: the project scope applies to every query, so it grants no access.
- Ingestion payload is an envelope `{"entries": [...]}` (not a bare array). Entry fields: `timestamp` (optional, defaults to receive time), `level` (required, case-insensitive), `service` (<=200), `logger` (<=500), `message` (required), `exceptionClass` (<=500), `stackTrace`, `properties` (string->string, key <=100, value <=1024 chars). Unknown fields (e.g. `projectId`) are ignored: the key decides the project.
- Ingestion order: API key (401) -> body size (413) -> Bean Validation (400) -> rate limit (429) -> batch size / property count (400) -> queue (429). Batches are all-or-nothing. Message/stack trace truncation counts characters; NUL characters are stripped (PostgreSQL rejects them).
- Ingestion config under `tracewell.ingest.*` (`IngestProperties`); rate limit counts requests, default burst 100, refill 20/s per key. Bucket4j `com.bucket4j:bucket4j_jdk17-core` (version pinned in backend pom).
- The batch writer never logs log content or exception messages (PostgreSQL batch errors echo inserted values): only counts, exception type and SQLState. A batch failing because the DB is unavailable is dropped (documented trade-off).
- JWT via `spring-boot-starter-security-oauth2-resource-server` (Spring Security's Nimbus-based `JwtEncoder`/`JwtDecoder`), HS256, issuer `tracewell`, subject = user id, claim `email`. Config `tracewell.auth.jwt-secret` (base64, >= 32 bytes; blank = random key per start, with a WARN) and `tracewell.auth.jwt-ttl` (default 1h). No refresh tokens.
- Passwords: `PasswordEncoderFactories.createDelegatingPasswordEncoder()` (stored as `{bcrypt}...`). Max 72 bytes (BCrypt limit), min 8 chars. Login runs BCrypt against a dummy hash for unknown emails (no timing-based user enumeration) and gives one message for both failure cases.
- API key format: `tw_` + base64url(32 SecureRandom bytes) = 46 chars; `key_prefix` = first 12 chars; `key_hash` = hex SHA-256 of the whole key (see `apikey.ApiKeys`).
- Ownership: `ProjectService.requireOwned(ownerId, projectId)` is the check every project-scoped feature runs first. Another user's project returns 404 (never 403). Controllers get the user id with `@AuthenticationPrincipal Jwt` + `CurrentUser.id(jwt)`.
- Expected failures are thrown as `ResponseStatusException` from services and rendered as problem details by `ApiExceptionHandler`; unexpected ones become a generic 500 problem (logged, no internals leaked).
- CORS: off unless `tracewell.cors.allowed-origins` lists origins; `*` fails startup.
- Java 21 LTS rather than 25: the local JDK is 23, which cannot compile for 25. Moving to 25 later only means changing `java.version` and the CI `java-version`.
- Spring Boot 4.2.0 (uses the Boot 4 modular starters, e.g. `spring-boot-starter-webmvc`, `spring-boot-starter-flyway`, `*-test` starters).
- Compose Postgres is published on host port 15432 (5432 and 5433 are taken on the dev machine). Defaults in `application.yml` and `.env.example` match.
- Local dev DB credentials `tracewell/tracewell` are defaults in `application.yml`; override with `TRACEWELL_DB_*` env vars outside local dev.
- Frontend `npm test` runs `ng test --watch=false` so it works the same locally and in CI.

Open questions: final project name. Local Node is 24.10, below the CLI's 24.15 minimum: upgrade it, or keep using `npx -y -p node@24 ...`.
