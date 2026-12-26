# Managable — Multi-Tenant Projects & Tasks Platform

A full-stack Spring Boot + React workspace built around the parts that usually get hand-waved: **refresh-token theft detection that can tell an attacker from a second browser tab**, **SMTP OTP email verification & hardened password policy**, **multi-tenant project isolation (`404` across tenants, `403` within a project by role)**, **real-time SSE inbox & task comments with `@mentions`**, a **PostgreSQL transactional email outbox (`FOR UPDATE SKIP LOCKED`)**, **cursor pagination + `pg_trgm` search**, optimistic locking that rejects stale writes instead of silently losing them, a database schema owned by SQL migrations (`V1`–`V21`) that every test run re-applies against real PostgreSQL, a nightly advisory-locked retention sweep, and **ADMIN-only Micrometer/Prometheus metrics**.

**Java 25 · Spring Boot 4.0.6 · Spring Security 7 · PostgreSQL 18 · Flyway · JPA · Micrometer/Prometheus · Testcontainers · React 18 · Vite · Nginx · Docker**
— 127 integration & unit tests, all green.

See [`docs/ARCHITECTURE_TRADEOFFS.md`](docs/ARCHITECTURE_TRADEOFFS.md) for implemented hardening work, configuration knobs, and the roadmap for future distributed upgrades (Redis Pub/Sub, CDC/SQS/SES, object storage, Grafana dashboards).

---

## Skills & Engineering Gains

This project was built to practice and demonstrate production-grade backend and full-stack engineering patterns rather than CRUD boilerplate:

- **Authentication & Token Security:** Stateless JWT access tokens (`HS256`) paired with rotating `HttpOnly; SameSite=Strict` refresh cookies, atomic SQL row-locking for concurrent-tab vs. token-theft detection, `REQUIRES_NEW` audit/revocation transactions, SMTP 6-digit OTP email verification, and hardened password rules.
- **Multi-Tenant Isolation & RBAC:** Method-level security beans (`@PreAuthorize` + `ProjectSecurity` / `TaskSecurity`) enforcing strict tenant boundaries (`404 Not Found` to prevent UUID enumeration across tenants, `403 Forbidden` for in-project `MEMBER` vs. `MANAGER` privilege checks) and a sole-manager invariant (`409 Conflict`).
- **Transactional Outbox & Real-Time SSE:** Notification emails (task assignments, manager creations/promotions) are persisted inside the domain transaction in PostgreSQL `outbox_events` and claimed by `OutboxRelayService` (`FOR UPDATE SKIP LOCKED`, 5-minute lease, 5-step backoff) on a bounded `emailTaskExecutor` (core 2, max 4, queue 100, MDC `requestId` propagation). Live in-app notifications and task comments stream over SSE (`NotificationSseBroker`, strictly `AFTER_COMMIT`) with a 3-connection-per-user cap (evicting the oldest tab with `event: replaced`), `Last-Event-ID` reconnect replay (up to 50 missed events, else `event: resync`), 25s heartbeats, and a dedicated unbuffered Nginx SSE proxy block (30m timeout, 20 streams/IP).
- **Database Engineering & Concurrency:** Schema-first PostgreSQL 18 migrations owned by Flyway (`V1`–`V21`) with `ddl-auto=validate`, UUIDv7 primary keys, ICU case-insensitive email collations, `JSONB` audit payloads with an indexed `project_id` column, opaque Base64URL `(createdAt, id)` cursor pagination (`CursorCodec`) across notifications/comments/activity, `pg_trgm` GIN partial name search for projects, JPA `@Version` optimistic locking, and a PostgreSQL advisory-locked (`pg_try_advisory_xact_lock`) nightly sweep (expired tokens, OTPs, `SENT` outbox >24h, `FAILED` outbox >7d, archived notifications >90d, `audit_logs` >180d).
- **Observability & Error Contracts:** RFC 7807 `application/problem+json` error envelopes across both controllers and Spring Security filter-chain handlers, `X-Request-Id` + `userId` MDC correlation, ECS structured JSON logging, and pre-registered in-memory Micrometer gauges/counters exposed via `ROLE_ADMIN`-restricted `/actuator/metrics` and `/actuator/prometheus`.
- **Full-Stack Containerization & Testing:** Multi-stage Dockerfiles with BuildKit cache mounts (`/root/.m2`, `/root/.npm`), Nginx same-origin reverse-proxying with rate-limiting zones, lazy member loading, view-scoped tasks with debounced server-backed `Ctrl+K` palette search, optimistic 5-second undo deletes, and 127 automated tests backed by real PostgreSQL via Testcontainers.

---

## Four things worth two minutes

**1. A stolen refresh token and a second browser tab look identical. This tells them apart.**
Every refresh rotates. So a token presented twice is either a replay or two tabs racing — and revoking the wrong one logs a real user out of every device. One `UPDATE` decides the winner ([`RefreshTokenRepository.markRotated`](src/main/java/com/example/demo/auth/repository/RefreshTokenRepository.java)):

```sql
UPDATE refresh_tokens SET status = 'ROTATED', rotated_at = :now
 WHERE token_hash = :hash AND status = 'ACTIVE'
   AND expires_at > :now AND absolute_expires_at > :now
```

Under `READ COMMITTED` the losing transaction blocks on the row lock, re-evaluates the `WHERE` against the committed new row, and gets `0` back. A `rotated_at` timestamp then separates the two causes: rotated 8 ms ago is a sibling tab (reject, revoke nothing); rotated three days ago is theft (revoke the whole token family). Every branch returns an **identical 401** — telling a caller "that token was already used" confirms to an attacker that they hold a real credential.

**2. A security event that survives the request that detected it.**
Reuse detection ends by throwing, which rolls the transaction back — so a same-transaction revoke would be undone and the attacker would keep a working session. `revokeFamily` runs `REQUIRES_NEW`, on the **repository** interface rather than the service, because `@Transactional` lives on a proxy outside the bean and a `this.method()` call silently skips it. [`SelfInvocationTransactionDemoTest`](src/test/java/com/example/demo/auth/SelfInvocationTransactionDemoTest.java) pins that with two byte-identical methods leaving `0` rows and `1`.

**3. Tests run against real PostgreSQL, built by the real migration chain.**
Testcontainers starts an empty Postgres 18; Flyway applies `V1`–`V21` exactly as it does in production, and `ddl-auto=validate` then checks every entity against the result. A column an entity expects and a migration forgets fails the build, not a deployment. No embedded stand-in reproduces `uuidv7()`, ICU collations, `pg_trgm` GIN indexes, `FOR UPDATE SKIP LOCKED`, `JSONB` activity payloads, or `UPDATE ... WHERE version = ?` faithfully enough to be worth it.

**4. Someone else's project or task is a `404`, not a `403`.**
Cross-tenant access checks run in [`ProjectSecurity`](src/main/java/com/example/demo/project/ProjectSecurity.java) and [`TaskSecurity`](src/main/java/com/example/demo/tasks/service/TaskSecurity.java) before the controller executes: if the caller is not a member of the project, the security bean throws `ResourceNotFoundException` (`404 Not Found`), never `403 Forbidden`, preventing UUID enumeration across tenants. Once membership is established, role-based rules (`MANAGER` vs `MEMBER`) return `403 Forbidden` for in-project privilege boundaries.

Every log line carries a `requestId` from an `X-Request-Id`-aware filter and a `userId` from the MDC, and under `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs` a token-theft event emits as:

```json
{"message":"reuse detected","log":{"level":"WARN"},"userId":"01a05c34-…",
 "requestId":"d359b55f-…","familyId":"019ca945-…","rotatedAgoSeconds":31}
```

---

## Run it

```bash
docker compose up --build
```

Compose starts three containers:
1. **`postgres` (`:5433 -> :5432`)** — PostgreSQL 18 with a TCP `pg_isready` healthcheck and persistent `pgdata` volume.
2. **`app` (`:8080`)** — Spring Boot API (defaults to `SPRING_PROFILES_ACTIVE=dev` in Compose so Flyway applies `V1`–`V21` plus the demo seed [`R__seed.sql`](src/main/resources/db/dev-migration/R__seed.sql), and mounts `./secrets.env` for SMTP credentials).
3. **`frontend` (`:5173 -> :80`)** — React SPA built with Node 22 and served by Nginx 1.27, which reverse-proxies `/api/` (plus a dedicated unbuffered `/api/notifications/stream` SSE block) and `/auth/` to `http://app:8080` so the browser stays on one origin and sends the `SameSite=Strict` refresh cookie.

| Service | URL | Notes |
|---|---|---|
| Web UI (Managable) | <http://localhost:5173> | Demo logins: `abdullahsaad@gmail.com` / `alice@example.com` (password: `Password123!`) |
| REST API | <http://localhost:8080/api/projects> | Bearer JWT required |
| Swagger UI | <http://localhost:8080/docs> | Interactive OpenAPI explorer |
| Health & Info | <http://localhost:8080/actuator/health> | Public probes (`/actuator/info` also public) |
| Metrics & Prometheus | <http://localhost:8080/actuator/metrics> | `ROLE_ADMIN` required (`/actuator/prometheus` too; not proxied by Nginx) |

<details>
<summary><b>Running locally without Docker Compose</b> (JDK 25, Node 22+, PostgreSQL 18)</summary>

```bash
createdb task_api
cp .env.example secrets.env    # fill in datasource credentials, app.jwt.secret, and SMTP settings
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

In a second terminal, start the Vite dev server (which proxies `/api` and `/auth` to `:8080`):

```bash
cd frontend
npm install
npm run dev                     # http://localhost:5173
```

**Do not run the migration files by hand.** Flyway owns the schema and records what it applied in `flyway_schema_history`.

</details>

```bash
./mvnw clean test  # 127 tests; needs only a Docker daemon, no local database or credentials
```

---

## API

### Auth & Profile

| Method | Path | Presents | Success | Errors |
|---|---|---|---|---|
| `POST` | `/auth/otp/send` | `email` | 200 — generates & sends 6-digit OTP via SMTP (`5m` TTL) | 400 · 409 duplicate email |
| `POST` | `/auth/otp/verify` | `email`, `otp` (6 digits) | 200 — marks OTP verified | 400 invalid/expired OTP |
| `POST` | `/auth/signup` | `username`, `email`, `password` (`8–128` chars, $\ge 1$ digit, $\ge 1$ special char), `otp?` | 200, empty body | 400 · 409 duplicate email/username |
| `POST` | `/auth/login` | `email`, `password` | 200 + `Set-Cookie` | 400 · 401 |
| `POST` | `/auth/refresh` | `refreshToken` cookie | 200 + `Set-Cookie` | 400 no cookie · 401 |
| `POST` | `/auth/logout` | `refreshToken` cookie | 204 + clears cookie | — (idempotent) |
| `POST` | `/auth/logout-all` | Bearer token | 204 + clears cookie | 401 |
| `GET` | `/auth/me` | Bearer token | 200 (`id`, `username`, `email`, `role`, `avatarUrl`, `bio`, `createdAt`) | 401 |
| `PUT` | `/auth/me` | `username`, `bio?`, `avatarUrl?` | 200 — updates profile details & photo | 400 · 401 |

Both `login` and `refresh` return the short-lived access token in the JSON body and the refresh token in an `HttpOnly` cookie scoped to `Path=/auth`.

### Projects

All project routes require authentication. Non-members receive `404` on every verb; project `MEMBER`s receive `403` on manager-only mutations (`PUT`, `DELETE`, and member management).

| Method | Path | Role | Success | Errors |
|---|---|---|---|---|
| `GET` | `/api/projects?q=&page=0&size=20` | Member | 200 — paginated `Page<ProjectResponse>` with `pg_trgm` partial name search, caller's `role`, `memberCount`, and batch task counts (`total`, `open`, `started`, `done`) | 401 |
| `POST` | `/api/projects` | Authenticated | 201 + `Location` (creator becomes `MANAGER`) | 400 |
| `GET` | `/api/projects/{projectId}` | Member | 200 | 404 |
| `PUT` | `/api/projects/{id}` | Manager | 200 — checks `version` and `dueDate >= startDate` | 400 · 403 · 404 · 409 |
| `DELETE` | `/api/projects/{id}?version=n` | Manager | 204 | 403 · 404 · 409 |
| `GET` | `/api/projects/{id}/members` | Member | 200 — list of project members and roles | 404 |
| `POST` | `/api/projects/{id}/members` | Manager | 200 — add member by `email` and `role` | 400 · 403 · 404 |
| `PUT` | `/api/projects/{id}/members/{userId}/role` | Manager | 200 — change member role | 400 · 403 · 404 · 409 sole manager |
| `DELETE` | `/api/projects/{id}/members/{userId}` | Manager | 204 — remove member | 403 · 404 · 409 sole manager |
| `GET` | `/api/projects/{id}/activity?cursor=&size=20` | Member | 200 — cursor-paginated `ActivityPageResponse` backed by indexed `audit_logs.project_id` | 400 · 404 |

### Tasks

Every task belongs to a project (`projectId`) and has an optional `assigneeId` (who must be a member of that project). In a solo project (1 member), tasks auto-assign to the creator.

| Method | Path | Role | Success | Errors |
|---|---|---|---|---|
| `GET` | `/api/tasks?projectId=&status=&priority=&assigneeId=&q=&title=&done=&page=0&size=20` | Member | 200 — paginated `PagedModel` (`{ content, page }`) with `assigneeUsername` and `taskKey` across projects the caller belongs to | 400 |
| `GET` | `/api/tasks/summary` | Member | 200 — lightweight badge counts (`openMine`, `doneMine`, `openAll`) | 401 |
| `GET` | `/api/tasks/{id}` | Member | 200 | 404 |
| `POST` | `/api/tasks` | Member | 201 + `Location` | 400 · 404 |
| `PUT` | `/api/tasks/{id}` | Manager or Assignee | 200 — full update with optimistic locking | 400 · 403 · 404 · 409 |
| `PATCH` | `/api/tasks/{id}/done` | Manager or Assignee | 200 — toggles `done` with `version` check | 400 · 403 · 404 · 409 |
| `PATCH` | `/api/tasks/{id}/status` | Manager or Assignee | 200 — updates workflow status (`BACKLOG`, `TODO`, `IN_PROGRESS`, `IN_REVIEW`, `DONE`, `CANCELLED`) with `version` check | 400 · 403 · 404 · 409 |
| `DELETE` | `/api/tasks/{id}?version=n` | Manager | 204 | 400 · 403 · 404 · 409 |

### Task Comments

| Method | Path | Role | Success | Errors |
|---|---|---|---|---|
| `GET` | `/api/tasks/{taskId}/comments?cursor=&size=20` | Member | 200 — cursor-paginated `CommentPageResponse` (queried newest-first, returned chronological) | 400 · 404 |
| `POST` | `/api/tasks/{taskId}/comments` | Member | 201 — parses project-scoped `@mentions`, creates notifications, and broadcasts live SSE comment events | 400 · 404 |
| `PUT` | `/api/tasks/{taskId}/comments/{commentId}` | Author | 200 — updates comment body and pushes SSE event | 400 · 403 · 404 |
| `DELETE` | `/api/tasks/{taskId}/comments/{commentId}` | Author, Manager, or Admin | 204 — moderated deletes record an audit log entry | 403 · 404 |

### Notifications & Real-Time SSE

| Method | Path | Role | Success | Errors |
|---|---|---|---|---|
| `GET` | `/api/notifications?cursor=&size=20&unreadOnly=false` | Owner | 200 — cursor-paginated `InboxResponse` with `unreadCount` | 400 · 401 |
| `GET` | `/api/notifications/stream` | Owner | 200 `text/event-stream` — supports `Last-Event-ID` replay (up to 50 missed notifications, else `event: resync`), 3-stream cap/user (`event: replaced` evicts oldest), 25s heartbeats, 30m idle timeout | 401 · 429 (Nginx >20/IP) |
| `PATCH` | `/api/notifications/{id}/read` | Owner | 200 | 404 |
| `PATCH` | `/api/notifications/{id}/unread` | Owner | 200 | 404 |
| `POST` | `/api/notifications/read-all` | Owner | 204 | 401 |
| `DELETE` | `/api/notifications/{id}` | Owner | 204 — archives the notification | 404 |

### Observability

| Method | Path | Access | Notes |
|---|---|---|---|
| `GET` | `/actuator/health`, `/actuator/info` | Public | Container/orchestrator health and app metadata |
| `GET` | `/actuator/metrics`, `/actuator/metrics/{name}` | `ROLE_ADMIN` | JSON Micrometer metrics (not proxied through Nginx) |
| `GET` | `/actuator/prometheus` | `ROLE_ADMIN` | Prometheus/OpenMetrics scrape endpoint (not proxied through Nginx) |

### Workspace UX Highlights

- **Organized My Tasks & My Projects Views:** Dedicated **My Tasks** and **My Projects** sections in the navigation rail with view-scoped task loading, server-backed counts, and a clean, single-CTA header per context.
- **Real-Time Inbox & Comments:** Live SSE notifications and task comments with `@mention` highlighting, automatic `Last-Event-ID` reconnect replay/resync, oldest-tab replacement notice, and cursor pagination across inbox, comments, and activity.
- **5-Second Deletion Grace Period with Undo:** Deleting a task or project optimistically removes it from the workspace and shows a 5-second countdown toast (`5s` $\rightarrow$ `1s`) with an **Undo** button and progress bar. Clicking **Undo** cancels the timer and restores the item locally without touching the server; otherwise, `DELETE` fires with the item's `version` when the timer expires.
- **Sticky In-Place Task Completion & Accidental Click Recovery:** Rapid toggles/status/priority changes on the same task are serialized per task so consecutive requests always pass the freshly bumped `version`.
- **Profile Sheet & Photo Upload:** Users can open their profile from the account menu to inspect workspace statistics, edit their display name and bio, and upload/change/remove a profile photo (center-cropped and resized to `256×256` client-side).

---

## Design notes

- **The schema is the source of truth (`V1`–`V21`).** `ddl-auto=validate` ensures Hibernate never creates or alters tables; it verifies entities against the Flyway schema at startup.
  - `V1`–`V5`: `tasks`, `users` (UUIDv7 PK, ICU case-insensitive email), `refresh_tokens`, ownership backfill, and UUIDv7 task PKs.
  - `V6`–`V12`: `projects`, `projects_users` join table with per-project roles (`MANAGER`, `MEMBER`), task-to-project foreign keys, `username` on `users`, and `audit_logs` (`JSONB` change payloads).
  - `V13`–`V14`: `email_verification_otps` (`5m` TTL OTP codes) and user profile fields (`avatar_url`, `bio`).
  - `V15`–`V16`: task workflow statuses, priorities, per-project `task_number`/`key_prefix`, `task_comments`, and `notifications`.
  - `V17`: `outbox_events` table for durable transactional notification email delivery.
  - `V18`–`V21`: indexed `audit_logs.project_id` backfill, composite cursor-pagination indexes, `pg_trgm` GIN index on `lower(projects.name)`, and targeted retention cleanup indexes (`notifications.archived_at` partial index and `audit_logs.created_at`).
- **Transactional email outbox & bounded async worker pool.** [`NotificationEventListener`](src/main/java/com/example/demo/notifications/service/NotificationEventListener.java) writes notification emails (task assignments, manager creations/promotions) into `outbox_events` **inside the same database transaction** as the domain write (1 row per recipient). [`OutboxRelayService`](src/main/java/com/example/demo/outbox/OutboxRelayService.java) polls due rows with `FOR UPDATE SKIP LOCKED`, stamps a 5-minute `PROCESSING` lease, releases the DB connection before SMTP I/O, and dispatches onto the bounded `emailTaskExecutor` ([`AsyncConfig`](src/main/java/com/example/demo/config/AsyncConfig.java): core 2, max 4, queue 100, MDC `requestId` propagation, Jakarta Mail timeouts). Transient failures retry with 5-step backoff (`30s → 2m → 10m → 30m → 2h`); rejected jobs return to `PENDING` without consuming a retry attempt. Signup OTP emails stay synchronous so users see failures immediately.
- **SSE connection caps & reconnect replay.** [`NotificationSseBroker`](src/main/java/com/example/demo/notifications/service/NotificationSseBroker.java) delivers events strictly `AFTER_COMMIT`, enforces `3` open streams per user (evicting the oldest with `event: replaced`), replays up to `50` missed non-archived notifications on `Last-Event-ID` reconnect (emitting `event: resync` on overflow/invalid/unknown IDs), and runs behind a dedicated unbuffered Nginx SSE block (30m timeout, `20` streams/IP).
- **Cursor pagination & lightweight projections.** [`CursorCodec`](src/main/java/com/example/demo/common/CursorCodec.java) powers opaque Base64URL `(createdAt, id)` keyset pagination across notifications, comments, and project activity with `size + 1` lookahead. Comment `@mentions` and SSE broadcasts query lightweight `ProjectMemberSummary(id, username, email)` and `findMemberIds` projections instead of hydrating full `User` rows (with base64 avatars).
- **Hardened password constraints.** `SignupRequest` enforces `8–128` characters with at least one number (`\d`) and one special character (`[^A-Za-z0-9\s]`), mirrored by a live requirement checklist in the signup UI.
- **Distributed advisory lock on nightly maintenance sweep.** [`SweepingService`](src/main/java/com/example/demo/auth/service/SweepingService.java) acquires `SELECT pg_try_advisory_xact_lock(424242)` inside its `@Transactional` nightly job (`03:00` daily) so only one replica purges expired refresh tokens, unconsumed OTPs, `SENT` outbox rows (>24h), `FAILED` outbox rows (>7d), archived notifications (>90d; active inbox rows untouched), and `audit_logs` (>180d).
- **Built-in Micrometer & Prometheus metrics.** Pure in-memory gauges/counters track `sse.emitters.active`, `sse.emitters.users.active`, `sse.emitters.evicted`, `sse.emitters.send.errors`, `sse.replays`, `notifications.created`, `comments.created`, `notifications.email.sent`, `notifications.email.retries`, `notifications.email.failures`, `notifications.email.pool.rejected`, `outbox.events.recovered`, and `sweep.deleted`. Note: OpenMetrics/Prometheus strips the reserved `_created` suffix, so `notifications.created` and `comments.created` export as `notifications_total` and `comments_total` on `/actuator/prometheus`.
- **Sole-manager invariant.** A project must always have at least one `MANAGER`. Demoting or removing the last manager throws `ProjectConflictException` (`409 Conflict`).
- **Filter-chain `401` and `403` errors are RFC 7807 `application/problem+json`.** [`SecurityConfig`](src/main/java/com/example/demo/auth/config/SecurityConfig.java) delegates `AuthenticationEntryPoint` and `AccessDeniedHandler` to `HandlerExceptionResolver` so security errors share the exact same RFC 7807 envelope as controller exceptions.
- **Dev vs. Prod logging hygiene.** SQL parameter bind logging (`org.hibernate.orm.jdbc.bind=TRACE`) and `DEBUG` logging live exclusively in [`application-dev.properties`](src/main/resources/application-dev.properties) so sensitive parameters (such as token or password hashes) are never logged in production.

---

## Testing

| Suite | Tests | Scope |
|---|---|---|
| [`TaskApiTest`](src/test/java/com/example/demo/tasks/TaskApiTest.java) | 38 | HTTP contract via MockMvc — statuses, workflow transitions, filtering (`projectId`, `status`, `priority`, `assigneeId`, `q`), `/api/tasks/summary`, pagination, `problem+json`, optimistic locking, and multi-tenant/RBAC boundaries |
| [`AuthApiTest`](src/test/java/com/example/demo/auth/AuthApiTest.java) | 22 | SMTP OTP send/verify, signup, password complexity validation, login, `GET` & `PUT /auth/me` profile/photo updates, `/auth/logout`, `/auth/logout-all`, duplicate email `409`, nightly OTP sweep |
| [`TaskRepositoryTest`](src/test/java/com/example/demo/tasks/repository/TaskRepositoryTest.java) | 18 | Repository queries, pagination, and constraints through real committed transactions |
| [`ProjectApiTest`](src/test/java/com/example/demo/project/ProjectApiTest.java) | 12 | Project lifecycle, pagination & `pg_trgm` partial name search, batch task counts, date validation, `404` non-member isolation, `403` member RBAC, `409` version & sole-manager checks, cursor-paginated activity logs |
| [`RefreshApiTest`](src/test/java/com/example/demo/auth/RefreshApiTest.java) | 10 | Token rotation, two-tab grace window, theft detection, sliding vs. absolute expiry |
| [`NotificationApiTest`](src/test/java/com/example/demo/notifications/NotificationApiTest.java) | 7 | Cursor-paginated inbox, read/unread/mark-all/archive, `404` isolation, SSE `Last-Event-ID` replay/resync, 3-per-user eviction with `event: replaced` |
| [`OutboxRelayServiceTest`](src/test/java/com/example/demo/outbox/OutboxRelayServiceTest.java) | 7 | Transactional outbox claiming, backoff retries to `FAILED`, expired lease recovery, pool rejection release, MDC propagation, nightly outbox + retention sweep (90d archived notifications, 180d audit logs), sweep/email counters |
| [`TaskCommentApiTest`](src/test/java/com/example/demo/tasks/TaskCommentApiTest.java) | 5 | Comment CRUD, cursor pagination, project-scoped `@mentions`, author/manager/admin delete rules & moderation audit logs |
| [`NotificationEventListenerTest`](src/test/java/com/example/demo/notifications/NotificationEventListenerTest.java) | 4 | Outbox enqueueing for task assignments & manager creations/promotions with `requestId` capture and dedupe |
| [`ObservabilityApiTest`](src/test/java/com/example/demo/ObservabilityApiTest.java) | 2 | Public `/actuator/health` & `/actuator/info`, `401`/`403`/`200` ADMIN RBAC on `/actuator/metrics/**` & `/actuator/prometheus`, live SSE gauge, comment/notification counters, Prometheus scrape output |
| [`SelfInvocationTransactionDemoTest`](src/test/java/com/example/demo/auth/SelfInvocationTransactionDemoTest.java) | 1 | Proves `@Transactional(propagation = REQUIRES_NEW)` is bypassed on self-invocation |
| [`Demo1ApplicationTests`](src/test/java/com/example/demo/Demo1ApplicationTests.java) | 1 | Context startup + Hibernate schema validation against all 21 Flyway migrations |
